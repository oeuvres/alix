package com.github.oeuvres.alix.lucene.analysis;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.standard.StandardTokenizer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.FlagsAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.document.BinaryDocValuesField;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.FieldType;
import org.apache.lucene.index.BinaryDocValues;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexOptions;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.MultiDocValues;
import org.apache.lucene.index.MultiTerms;
import org.apache.lucene.index.PostingsEnum;
import org.apache.lucene.index.Terms;
import org.apache.lucene.index.TermsEnum;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.util.BytesRef;
import org.junit.jupiter.api.Test;

/**
 * Regression test for sparse secondary fields populated during a single Lucene
 * addDocument() call. No Alix analyzer, XML parser or token-state cache is used.
 * The fixture uses begin/end words in place of markup and deliberately retains
 * gaps for discarded tokens. FlagsAttribute carries a synthetic paragraph ordinal.
 */
public class ParagraphIndexingTest
{
    private static final String CONTENT = "content";
    private static final String BOUNDARIES = "content_boundary";
    private static final String RANGES = "content_paragraphs";
    private static final FieldType TEXT = fieldType(true);
    private static final FieldType STRUCTURE = fieldType(false);

    /**
     * Verifies that one analysis populates both sparse positional postings and
     * binary DocValues, without a second indexing operation. Also verifies gaps,
     * offsets, vocabulary, analyzer reuse, empty paragraphs and end-of-stream.
     * @throws IOException if indexing or reading fails
     */
    @Test
    public void testSparseCompanionFields() throws IOException
    {
        final String[] inputs = {
            "begin alpha skip beta end heading list begin gamma delta end",
            "begin solo end begin skip end",
            "heading begin skip end",
            "begin first end begin last"
        };
        final int[][] expected = {
            {1, 4, 8, 10}, {1, 2}, {}, {1, 2, 4, 5}
        };
        final String[][] words = {
            {"alpha", "beta", "heading", "list", "gamma", "delta"},
            {"solo"}, {"heading"}, {"first", "last"}
        };
        final int[][] positions = {
            {1, 3, 5, 6, 8, 9}, {1}, {0}, {1, 4}
        };
        try (FixtureAnalyzer analyzer = new FixtureAnalyzer();
             ByteBuffersDirectory directory = new ByteBuffersDirectory();
             IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig(analyzer))) {
            for (String input : inputs) {
                final CollectorData data = new CollectorData();
                final BinaryDocValuesField ranges = new BinaryDocValuesField(RANGES, new BytesRef());
                final Document doc = new Document();
                // Order is essential: Lucene must consume CONTENT before its companions.
                doc.add(new Field(CONTENT, input, TEXT) {
                    /** Wraps the normally reused analyzer stream with a per-document collector. */
                    @Override
                    public TokenStream tokenStream(Analyzer a, TokenStream reuse)
                    {
                        return new Collector(super.tokenStream(a, reuse), data, ranges);
                    }
                });
                doc.add(new Field(BOUNDARIES, new BoundaryStream(data), STRUCTURE));
                doc.add(ranges);
                writer.addDocument(doc);
                assertTrue(data.ready, "Primary field did not finish");
            }
            assertEquals(inputs.length, analyzer.resets, "Exactly one analysis per document");
            assertEquals(1, analyzer.components, "Analyzer components should be reused");

            try (DirectoryReader reader = DirectoryReader.open(writer)) {
                assertEquals(inputs.length, reader.numDocs());
                final BinaryDocValues values = MultiDocValues.getBinaryValues(reader, RANGES);
                assertNotNull(values);
                for (int doc = 0; doc < inputs.length; doc++) {
                    assertTrue(values.advanceExact(doc));
                    final BytesRef bytes = values.binaryValue();
                    assertEquals(expected[doc].length * Integer.BYTES, bytes.length);
                    final ByteBuffer buffer = ByteBuffer.wrap(bytes.bytes, bytes.offset, bytes.length);
                    for (int value : expected[doc]) assertEquals(value, buffer.getInt());
                    assertContent(reader, doc, inputs[doc], words[doc], positions[doc]);
                    assertBoundaries(reader, doc, inputs[doc], words[doc], positions[doc], expected[doc]);
                }
            }
        }
    }

    /**
     * Checks all lexical term-vector entries against the expected vocabulary,
     * positions and original character offsets.
     * @param reader index reader
     * @param doc global document ID
     * @param input original fixture text
     * @param words expected distinct lexical terms
     * @param positions corresponding positions
     * @throws IOException if reading fails
     */
    private static void assertContent(DirectoryReader reader, int doc, String input,
        String[] words, int[] positions) throws IOException
    {
        final Terms terms = reader.termVectors().get(doc, CONTENT);
        assertNotNull(terms);
        final TermsEnum te = terms.iterator();
        int count = 0;
        while (te.next() != null) {
            final String term = te.term().utf8ToString();
            int i = 0;
            while (i < words.length && !words[i].equals(term)) i++;
            assertTrue(i < words.length, "Unexpected lexical term: " + term);
            final PostingsEnum pe = te.postings(null, PostingsEnum.ALL);
            assertEquals(0, pe.nextDoc());
            assertEquals(1, pe.freq());
            assertEquals(positions[i], pe.nextPosition());
            assertEquals(input.indexOf(term), pe.startOffset());
            assertEquals(input.indexOf(term) + term.length(), pe.endOffset());
            count++;
        }
        assertEquals(words.length, count);
    }

    /**
     * Checks the two ordered marker postings against the expected half-open
     * paragraph ranges and lexical offsets. An end marker uses the position of
     * the final retained term and its exclusive character end offset.
     * @param reader index reader
     * @param doc global document ID
     * @param input original text
     * @param words expected lexical terms
     * @param positions corresponding positions
     * @param ranges expected start/end pairs
     * @throws IOException if reading fails
     */
    private static void assertBoundaries(DirectoryReader reader, int doc, String input,
        String[] words, int[] positions, int[] ranges) throws IOException
    {
        for (int kind = 0; kind < 2; kind++) {
            final String marker = kind == 0 ? "pstart" : "pend";
            final PostingsEnum pe = MultiTerms.getTermPostingsEnum(reader, BOUNDARIES,
                new BytesRef(marker), PostingsEnum.OFFSETS);
            assertNotNull(pe);
            final int found = pe.advance(doc);
            if (ranges.length == 0) {
                assertNotEquals(doc, found);
                continue;
            }
            assertEquals(doc, found);
            assertEquals(ranges.length / 2, pe.freq());
            for (int i = kind; i < ranges.length; i += 2) {
                final int expectedPosition = ranges[i] - kind;
                assertEquals(expectedPosition, pe.nextPosition());
                int j = 0;
                while (j < positions.length && positions[j] != expectedPosition) j++;
                assertTrue(j < positions.length);
                final int offset = input.indexOf(words[j]) + (kind == 0 ? 0 : words[j].length());
                assertEquals(offset, pe.startOffset());
                assertEquals(offset, pe.endOffset());
            }
        }
    }

    /**
     * Creates a positional field type, with term vectors only for lexical content.
     * @param vectors whether to store term vectors
     * @return frozen field type
     */
    private static FieldType fieldType(boolean vectors)
    {
        final FieldType type = new FieldType();
        type.setTokenized(true);
        type.setOmitNorms(!vectors);
        type.setIndexOptions(IndexOptions.DOCS_AND_FREQS_AND_POSITIONS_AND_OFFSETS);
        type.setStoreTermVectors(vectors);
        type.setStoreTermVectorPositions(vectors);
        type.setStoreTermVectorOffsets(vectors);
        type.freeze();
        return type;
    }

    /** Half-open positions and lexical character offsets for one paragraph. */
    private record Range(int start, int end, int startOffset, int endOffset) {}

    /** Per-document sparse state shared by the two companion fields. */
    private static final class CollectorData
    {
        final List<Range> ranges = new ArrayList<>();
        boolean ready;
        int finalOffset;
    }

    /** Reusable fixture analyzer; counts stream creation and reset operations. */
    private static final class FixtureAnalyzer extends Analyzer
    {
        int components;
        int resets;

        /** Creates one reusable tokenizer and fixture filter. */
        @Override
        protected TokenStreamComponents createComponents(String fieldName)
        {
            components++;
            final StandardTokenizer tokenizer = new StandardTokenizer();
            return new TokenStreamComponents(tokenizer, new TokenFilter(tokenizer) {
                private final CharTermAttribute term = addAttribute(CharTermAttribute.class);
                private final FlagsAttribute paragraph = addAttribute(FlagsAttribute.class);
                private final PositionIncrementAttribute increment = addAttribute(PositionIncrementAttribute.class);
                private int ordinal;
                private int active;
                private int skipped;

                /** Preserves trailing discarded positions. */
                @Override
                public void end() throws IOException
                {
                    super.end();
                    increment.setPositionIncrement(increment.getPositionIncrement() + skipped);
                }

                /** Emits lexical tokens only, annotating their synthetic paragraph membership. */
                @Override
                public boolean incrementToken() throws IOException
                {
                    while (input.incrementToken()) {
                        if ("begin".contentEquals(term)) active = ++ordinal;
                        else if ("end".contentEquals(term)) active = 0;
                        else if (!"skip".contentEquals(term)) {
                            paragraph.setFlags(active);
                            increment.setPositionIncrement(increment.getPositionIncrement() + skipped);
                            skipped = 0;
                            return true;
                        }
                        skipped += increment.getPositionIncrement();
                    }
                    return false;
                }

                /** Clears fixture state on analyzer reuse. */
                @Override
                public void reset() throws IOException
                {
                    super.reset();
                    resets++;
                    ordinal = active = skipped = 0;
                }
            });
        }
    }

    /** Observes the final lexical stream, retaining only paragraph ranges. */
    private static final class Collector extends TokenFilter
    {
        private final FlagsAttribute paragraph = addAttribute(FlagsAttribute.class);
        private final OffsetAttribute offset = addAttribute(OffsetAttribute.class);
        private final PositionIncrementAttribute increment = addAttribute(PositionIncrementAttribute.class);
        private final CollectorData data;
        private final BinaryDocValuesField destination;
        private int position;
        private int active;
        private int first;
        private int last;
        private int firstOffset;
        private int lastOffset;

        /** Associates this stream with document-local companion fields. */
        Collector(TokenStream input, CollectorData data, BinaryDocValuesField destination)
        {
            super(input);
            this.data = data;
            this.destination = destination;
        }

        /** Closes a pending range and fills the already-created binary field. */
        @Override
        public void end() throws IOException
        {
            super.end();
            finishRange();
            data.finalOffset = offset.endOffset();
            final ByteBuffer buffer = ByteBuffer.allocate(data.ranges.size() * 2 * Integer.BYTES);
            for (Range range : data.ranges) buffer.putInt(range.start()).putInt(range.end());
            destination.setBytesValue(new BytesRef(buffer.array()));
            data.ready = true;
        }

        /** Forwards each token unchanged, recording the final positions. */
        @Override
        public boolean incrementToken() throws IOException
        {
            if (!input.incrementToken()) return false;
            position += increment.getPositionIncrement();
            final int ordinal = paragraph.getFlags();
            if (ordinal != active) {
                finishRange();
                active = ordinal;
                if (active != 0) {
                    first = position;
                    firstOffset = offset.startOffset();
                }
            }
            if (active != 0) {
                last = position;
                lastOffset = offset.endOffset();
            }
            return true;
        }

        /** Initializes the per-document collector. */
        @Override
        public void reset() throws IOException
        {
            super.reset();
            position = -1;
            active = 0;
            data.ranges.clear();
            data.ready = false;
        }

        /** Records a nonempty paragraph using an exclusive end position. */
        private void finishRange()
        {
            if (active != 0) {
                data.ranges.add(new Range(first, last + 1, firstOffset, lastOffset));
                active = 0;
            }
        }
    }

    /** Replays only sparse marker events in the primary field's coordinate system. */
    private static final class BoundaryStream extends TokenStream
    {
        private final CharTermAttribute term = addAttribute(CharTermAttribute.class);
        private final OffsetAttribute offset = addAttribute(OffsetAttribute.class);
        private final PositionIncrementAttribute increment = addAttribute(PositionIncrementAttribute.class);
        private final CollectorData data;
        private int index;
        private int previous;

        /** Retains the shared sparse data, not any lexical token states. */
        BoundaryStream(CollectorData data)
        {
            this.data = data;
        }

        /** Reports the same final character offset as the original analysis. */
        @Override
        public void end() throws IOException
        {
            super.end();
            offset.setOffset(data.finalOffset, data.finalOffset);
        }

        /** Emits pstart/pend markers with absolute-position-derived increments. */
        @Override
        public boolean incrementToken()
        {
            if (index >= data.ranges.size() * 2) return false;
            clearAttributes();
            final Range range = data.ranges.get(index / 2);
            final boolean start = (index++ & 1) == 0;
            final int pos = start ? range.start() : range.end() - 1;
            final int off = start ? range.startOffset() : range.endOffset();
            term.append(start ? "pstart" : "pend");
            increment.setPositionIncrement(pos - previous);
            offset.setOffset(off, off);
            previous = pos;
            return true;
        }

        /** Fails immediately if Lucene processes this field before the primary field. */
        @Override
        public void reset() throws IOException
        {
            super.reset();
            if (!data.ready) throw new IllegalStateException("Primary field not consumed");
            index = 0;
            previous = -1;
        }
    }
}

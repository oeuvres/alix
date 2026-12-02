package com.github.oeuvres.alix.lucene.analysis;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.standard.StandardTokenizer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.FlagsAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.FieldType;
import org.apache.lucene.index.BinaryDocValues;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.DocValuesSkipIndexType;
import org.apache.lucene.index.DocValuesType;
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
 * Tests whether a single Lucene field can supply lexical postings, term vectors
 * and binary DocValues computed while its own TokenStream is consumed.
 * The binary format is a sequence of four big-endian ints per paragraph:
 * start position, exclusive end position, first lexical start offset and last
 * lexical end offset. Both coordinate ranges are half-open. These are lexical
 * offsets, not the offsets of the opening and closing markup tags.
 * The fixture uses begin/end markers and FlagsAttribute for membership, exactly
 * as in ParagraphIndexingTest. No production Alix analyzer is required.
 */
public class ParagraphBinaryFieldTest
{
    private static final String CONTENT = "content";
    private static final FieldType TEXT = fieldType();

    /**
     * Checks single-field indexation, late binary access, analyzer reuse,
     * lexical positions and offsets, empty and single-word paragraphs, and
     * finalization at end of input. Reopens the committed index for verification.
     * @throws IOException if indexing or reading fails
     */
    @Test
    public void testAttachedBinaryDocValues() throws IOException
    {
        final String[] inputs = {
            "begin alpha skip beta end heading list begin gamma delta end",
            "begin solo end begin skip end",
            "heading begin skip end",
            "begin first end begin last",
            "begin skip end"
        };
        final String[][] words = {
            {"alpha", "beta", "heading", "list", "gamma", "delta"},
            {"solo"}, {"heading"}, {"first", "last"}, {}
        };
        final int[][] positions = {
            {1, 3, 5, 6, 8, 9}, {1}, {0}, {1, 4}, {}
        };
        final int[][] bounds = {
            {1, 4, 6, 21, 8, 10, 45, 56},
            {1, 2, 6, 10},
            {},
            {1, 2, 6, 11, 4, 5, 22, 26},
            {},
        };
        try (FixtureAnalyzer analyzer = new FixtureAnalyzer();
             ByteBuffersDirectory directory = new ByteBuffersDirectory()) {
            try (IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig(analyzer))) {
                for (String input : inputs) {
                    final Document doc = new Document();
                    final ParagraphField field = new ParagraphField(CONTENT, input);
                    doc.add(field);
                    writer.addDocument(doc);
                    assertEquals(1, field.streamCalls);
                    assertEquals(1, field.binaryCalls);
                    assertNotNull(field.bounds, "Collector did not finalize");
                }
                writer.commit();
            }
            assertEquals(inputs.length, analyzer.resets, "Exactly one analysis per document");
            assertEquals(1, analyzer.components, "Analyzer components must be reused");

            try (DirectoryReader reader = DirectoryReader.open(directory)) {
                assertEquals(inputs.length, reader.numDocs());
                for (var leaf : reader.leaves()) {
                    final var info = leaf.reader().getFieldInfos().fieldInfo(CONTENT);
                    assertNotNull(info);
                    assertEquals(DocValuesType.BINARY, info.getDocValuesType());
                    assertEquals(DocValuesSkipIndexType.NONE, info.docValuesSkipIndexType());
                    assertEquals(IndexOptions.DOCS_AND_FREQS_AND_POSITIONS_AND_OFFSETS,
                        info.getIndexOptions());
                    assertTrue(info.hasTermVectors());
                    assertEquals(1, leaf.reader().getFieldInfos().size(), "No companion field");
                }
                final BinaryDocValues values = MultiDocValues.getBinaryValues(reader, CONTENT);
                assertNotNull(values);
                for (int doc = 0; doc < inputs.length; doc++) {
                    assertTrue(values.advanceExact(doc));
                    final BytesRef bytes = values.binaryValue();
                    assertEquals(bounds[doc].length * Integer.BYTES, bytes.length);
                    final ByteBuffer buffer = ByteBuffer.wrap(bytes.bytes, bytes.offset, bytes.length);
                    for (int expected : bounds[doc]) assertEquals(expected, buffer.getInt());
                    assertContent(reader, doc, inputs[doc], words[doc], positions[doc]);
                }
            }
        }
    }

    /**
     * Checks that side data has not changed lexical term vectors or postings.
     * @param reader committed index reader
     * @param doc global document ID
     * @param input original text
     * @param words expected distinct lexical terms
     * @param positions corresponding lexical positions
     * @throws IOException if reading fails
     */
    private static void assertContent(DirectoryReader reader, int doc, String input,
        String[] words, int[] positions) throws IOException
    {
        final Terms terms = reader.termVectors().get(doc, CONTENT);
        if (words.length == 0) {
            if (terms != null) assertNull(terms.iterator().next());
            return;
        }
        assertNotNull(terms);
        final TermsEnum te = terms.iterator();
        int count = 0;
        while (te.next() != null) {
            final String term = te.term().utf8ToString();
            int i = 0;
            while (i < words.length && !words[i].equals(term)) i++;
            assertTrue(i < words.length, "Unexpected lexical term: " + term);
            final PostingsEnum tv = te.postings(null, PostingsEnum.OFFSETS);
            assertEquals(0, tv.nextDoc());
            assertEquals(1, tv.freq());
            assertEquals(positions[i], tv.nextPosition());
            assertEquals(input.indexOf(term), tv.startOffset());
            assertEquals(input.indexOf(term) + term.length(), tv.endOffset());
            final PostingsEnum postings = MultiTerms.getTermPostingsEnum(reader, CONTENT,
                new BytesRef(term), PostingsEnum.OFFSETS);
            assertNotNull(postings);
            assertEquals(doc, postings.advance(doc));
            assertEquals(1, postings.freq());
            assertEquals(positions[i], postings.nextPosition());
            assertEquals(tv.startOffset(), postings.startOffset());
            assertEquals(tv.endOffset(), postings.endOffset());
            count++;
        }
        assertEquals(words.length, count);
    }

    /**
     * Creates one field type combining inverted terms, term vectors and binary DocValues.
     * @return frozen field type
     */
    private static FieldType fieldType()
    {
        final FieldType type = new FieldType();
        type.setTokenized(true);
        type.setIndexOptions(IndexOptions.DOCS_AND_FREQS_AND_POSITIONS_AND_OFFSETS);
        type.setStoreTermVectors(true);
        type.setStoreTermVectorPositions(true);
        type.setStoreTermVectorOffsets(true);
        type.setDocValuesType(DocValuesType.BINARY);
        type.freeze();
        return type;
    }

    /** One document-local field, with a text source and late binary value. */
    private static final class ParagraphField extends Field
    {
        private final String text;
        private BytesRef bounds;
        private int streamCalls;
        private int binaryCalls;

        /**
         * Creates a single-valued field with no initial binary value.
         * @param name field name
         * @param text text to analyze
         */
        ParagraphField(String name, String text)
        {
            super(name, TEXT);
            this.text = text;
        }

        /**
         * Supplies bounds after this field's own inversion has finished.
         * @return encoded paragraph ranges, possibly empty
         * @throws IllegalStateException if requested before token stream finalization
         */
        @Override
        public BytesRef binaryValue()
        {
            binaryCalls++;
            if (bounds == null) throw new IllegalStateException("Binary value requested before analysis finished");
            return bounds;
        }

        /**
         * Wraps the regular, reusable analyzer without changing its API.
         * @param analyzer normal index analyzer
         * @param reuse previous field token stream supplied by Lucene
         * @return final analyzer stream wrapped with a document-local collector
         */
        @Override
        public TokenStream tokenStream(Analyzer analyzer, TokenStream reuse)
        {
            streamCalls++;
            bounds = null;
            return new Collector(analyzer.tokenStream(name(), text), this);
        }
    }

    /** Reusable fixture analyzer; counts stream creation and reset operations. */
    private static final class FixtureAnalyzer extends Analyzer
    {
        int components;
        int resets;

        /**
         * Creates one reusable tokenizer and fixture filter.
         * @param fieldName field being analyzed
         * @return tokenizer and reusable filter chain
         */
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

                /**
                 * Preserves trailing discarded positions.
                 * @throws IOException if the upstream stream cannot finish
                 */
                @Override
                public void end() throws IOException
                {
                    super.end();
                    increment.setPositionIncrement(increment.getPositionIncrement() + skipped);
                }

                /**
                 * Emits lexical tokens only, annotating their synthetic paragraph membership.
                 * @return true if a lexical token is available
                 * @throws IOException if reading the upstream stream fails
                 */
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

                /**
                 * Clears fixture state on analyzer reuse.
                 * @throws IOException if resetting the upstream stream fails
                 */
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

    /** Collects four integers per nonempty paragraph without caching token states. */
    private static final class Collector extends TokenFilter
    {
        private final FlagsAttribute paragraph = addAttribute(FlagsAttribute.class);
        private final OffsetAttribute offset = addAttribute(OffsetAttribute.class);
        private final PositionIncrementAttribute increment = addAttribute(PositionIncrementAttribute.class);
        private final ParagraphField field;
        private int[] ranges = new int[32];
        private int size;
        private int position;
        private int active;
        private int first;
        private int last;
        private int firstOffset;
        private int lastOffset;

        /**
         * Associates this stream with its destination field.
         * @param input final analyzed lexical stream
         * @param field destination of the encoded paragraph bounds
         */
        Collector(TokenStream input, ParagraphField field)
        {
            super(input);
            this.field = field;
        }

        /**
         * Finalizes the last paragraph and supplies the field's binary value.
         * @throws IOException if the upstream stream cannot finish
         */
        @Override
        public void end() throws IOException
        {
            super.end();
            finishRange();
            final ByteBuffer buffer = ByteBuffer.allocate(size * Integer.BYTES);
            for (int i = 0; i < size; i++) buffer.putInt(ranges[i]);
            field.bounds = new BytesRef(buffer.array());
        }

        /**
         * Forwards the final lexical token unchanged and observes its position and offsets.
         * @return true if a lexical token is available
         * @throws IOException if reading the upstream stream fails
         */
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

        /**
         * Initializes the collector before consumption.
         * @throws IOException if resetting the upstream stream fails
         */
        @Override
        public void reset() throws IOException
        {
            super.reset();
            position = -1;
            active = size = 0;
            field.bounds = null;
        }

        /** Appends the pending half-open position and lexical-offset ranges. */
        private void finishRange()
        {
            if (active == 0) return;
            if (size + 4 > ranges.length) ranges = Arrays.copyOf(ranges, ranges.length * 2);
            ranges[size++] = first;
            ranges[size++] = last + 1;
            ranges[size++] = firstOffset;
            ranges[size++] = lastOffset;
            active = 0;
        }
    }
}

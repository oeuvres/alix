package com.github.oeuvres.alix.lucene.snippets;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.util.List;

import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.analysis.core.KeywordAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.queries.spans.SpanNearQuery;
import org.apache.lucene.queries.spans.SpanQuery;
import org.apache.lucene.queries.spans.SpanTermQuery;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;

import com.github.oeuvres.alix.util.fr.FrenchCliticTokenizer;

/**
 * Regression tests for index-aware clitic tokenization in span queries.
 */
public class SpanQueryParserTest {
    /**
     * Preserves indexed compounds, normalizes apostrophes, and splits only
     * unknown clitic compounds. Also checks literal queries and canonical replay.
     *
     * @throws IOException if the in-memory index cannot be accessed
     */
    @Test
    public void indexedCompounds() throws IOException {
        final String field = "content";
        try (var directory = new ByteBuffersDirectory();
             var analyzer = new KeywordAnalyzer();
             var writer = new IndexWriter(directory, new IndexWriterConfig(analyzer))) {
            final Document doc = new Document();
            for (final String term : List.of("comprendre", "s'agir", "se", "agir",
                "je", "aime", "donne", "le", "donne-moi", "moi", "s'agir de")) {
                doc.add(new TextField(field, term, Field.Store.NO));
            }
            writer.addDocument(doc);
            try (var reader = DirectoryReader.open(writer)) {
                final SpanQueryParser parser = new SpanQueryParser(field, reader,
                    new FrenchCliticTokenizer(), null,
                    new CharArraySet(List.of("se", "je", "le"), false));
                final SpanQuery reflexive = new SpanTermQuery(new Term(field, "s'agir"));
                final SpanQuery expected = new SpanNearQuery(new SpanQuery[] {
                    new SpanTermQuery(new Term(field, "comprendre")), reflexive
                }, 15, false);
                for (final String apostrophe : List.of("'", "\u2019", "\u2018", "\u02BC")) {
                    final var parsed = parser.parse("comprendre s" + apostrophe + "agir", 15);
                    assertEquals(expected, parsed.spanQuery());
                    assertEquals("comprendre s'agir", parsed.queryString());
                    assertEquals(expected, parser.parse(parsed.queryString(), 15).spanQuery());
                }
                assertEquals(reflexive, parser.parse("\"s’agir\"", 15).spanQuery());
                assertEquals(new SpanTermQuery(new Term(field, "s'agir de")),
                    parser.parse("\"s’agir de\"", 15).spanQuery());
                assertEquals(new SpanTermQuery(new Term(field, "aime")),
                    parser.parse("j'aime", 15).spanQuery());
                assertEquals(new SpanTermQuery(new Term(field, "donne-moi")),
                    parser.parse("donne-moi", 15).spanQuery());
                assertEquals(new SpanTermQuery(new Term(field, "donne")),
                    parser.parse("donne-le", 15).spanQuery());
            }
        }
    }
}

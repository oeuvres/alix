package com.github.oeuvres.alix.lucene.query;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.Arrays;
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
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.Test;

import com.github.oeuvres.alix.lucene.terms.TermLexicon;
import com.github.oeuvres.alix.util.fr.FrenchCliticTokenizer;

/**
 * Regression tests for lexical segmentation and positional interpretation of a
 * small index. Replaces the former SpanQueryParserTest, without relying on a
 * particular external corpus or dictionary file.
 */
public class LexicalQueryParserTest
{
    private static final String FIELD = "content";

    /**
     * Preserves the existing handling of indexed compounds, normalized
     * apostrophes, unindexed clitics and canonical replay.
     * @throws IOException if the in-memory index cannot be accessed
     */
    @Test
    public void indexedCompounds() throws IOException
    {
        try (var directory = new ByteBuffersDirectory();
             var analyzer = new KeywordAnalyzer();
             var writer = new IndexWriter(directory, new IndexWriterConfig(analyzer))) {
            writer.addDocument(document(List.of("comprendre", "s'agir", "se", "agir",
                "je", "aime", "donne", "le", "donne-moi", "moi", "s'agir de")));
            try (var reader = DirectoryReader.open(writer)) {
                final var parser = parser(reader, List.of("se", "je", "le"));
                final SpanQuery reflexive = term("s'agir");
                final SpanQuery expected = new SpanNearQuery(new SpanQuery[] {
                    term("comprendre"), reflexive
                }, 15, false);
                for (final String apostrophe : List.of("'", "\u2019", "\u2018", "\u02BC")) {
                    final var parsed = parser.parse("comprendre s" + apostrophe + "agir");
                    assertEquals(expected, SpanQueryBuilder.build(parsed, 15));
                    assertEquals("comprendre s'agir", parsed.queryString());
                    assertEquals(expected, SpanQueryBuilder.build(parser.parse(parsed.queryString()), 15));
                }
                assertEquals(reflexive, SpanQueryBuilder.build(parser.parse("\"s’agir\""), 15));
                assertEquals(term("s'agir de"), SpanQueryBuilder.build(parser.parse("\"s’agir de\""), 15));
                assertEquals(term("aime"), SpanQueryBuilder.build(parser.parse("j'aime"), 15));
                assertEquals(term("donne-moi"), SpanQueryBuilder.build(parser.parse("donne-moi"), 15));
                assertEquals(term("donne"), SpanQueryBuilder.build(parser.parse("donne-le"), 15));
            }
        }
    }

    /**
     * Identifies the longest indexed multiword expression, preserves its three
     * input notations, and does not cross explicit syntax or punctuation.
     * @throws IOException if the in-memory index cannot be accessed
     */
    @Test
    public void multiwordExpressions() throws IOException
    {
        try (var directory = new ByteBuffersDirectory();
             var analyzer = new KeywordAnalyzer();
             var writer = new IndexWriter(directory, new IndexWriterConfig(analyzer))) {
            writer.addDocument(document(List.of("prise", "prise de", "prise de conscience",
                "de", "conscience", "morale", "a", "b", "a b")));
            try (var reader = DirectoryReader.open(writer)) {
                final var parser = parser(reader, List.of("de"));
                for (final String expression : List.of("prise de conscience", "\"prise de conscience\"", "prise_de_conscience")) {
                    final LexicalQuery q = parser.parse(expression);
                    assertEquals(1, q.root().children().size());
                    assertEquals(expression, q.root().children().get(0).label());
                    assertEquals(term("prise de conscience"), SpanQueryBuilder.build(q, 10));
                    assertEquals("\"prise de conscience\"", q.queryString());
                    assertTrue(q.lexicon().hasPrefix("prise de "));
                    assertFalse(q.lexicon().hasPrefix("prise de x"));
                }
                final LexicalQuery two = parser.parse("prise de conscience morale");
                assertEquals(2, two.root().children().size());
                assertEquals(new SpanNearQuery(new SpanQuery[] {term("prise de conscience"), term("morale")}, 10, false),
                    SpanQueryBuilder.build(two, 10));
                final LexicalQuery separated = parser.parse("a,b");
                assertEquals(2, separated.root().children().size());
                assertEquals(SpanQueryBuilder.build(separated, 10),
                    SpanQueryBuilder.build(parser.parse(separated.queryString()), 10));
                assertEquals(2, parser.parse("prise (de conscience)").root().children().size());
            }
        }
    }

    /**
     * Preserves root articulations, lexical unions, empty atoms and independent
     * focus groups, including overlap between a wildcard and an exact form.
     * @throws IOException if the in-memory index cannot be accessed
     */
    @Test
    public void structures() throws IOException
    {
        try (var directory = new ByteBuffersDirectory();
             var analyzer = new KeywordAnalyzer();
             var writer = new IndexWriter(directory, new IndexWriterConfig(analyzer))) {
            writer.addDocument(document(List.of("accommodation", "accommoder", "Accommodement", "adaptation")));
            try (var reader = DirectoryReader.open(writer)) {
                final var parser = parser(reader, List.of());
                final LexicalQuery q = parser.parse("accommod* accommodation absent");
                final TermLexicon lexicon = q.lexicon();
                assertEquals(3, q.root().children().size());
                assertEquals("accommod*", q.root().children().get(0).label());
                assertEquals(3, q.root().children().get(0).termIds().length);
                assertArrayEquals(new int[] {lexicon.id("accommodation")}, q.root().children().get(1).termIds());
                assertEquals(0, q.root().children().get(2).termIds().length);
                assertEquals(3, q.termIds().length);
                assertTrue(SpanQueryBuilder.focuses(q).isEmpty());

                final LexicalQuery grouped = parser.parse("((accommodation accommoder) adaptation)");
                assertEquals(1, grouped.root().children().size());
                assertInstanceOf(LexicalQuery.Group.class, grouped.root().children().get(0));
                final List<LexicalQuery.Node> focuses = SpanQueryBuilder.focuses(grouped);
                assertEquals(2, focuses.size());
                assertEquals(2, focuses.get(0).termIds().length);
                assertEquals(1, focuses.get(1).termIds().length);
                assertEquals(3, grouped.termIds().length);
                assertEquals(term("accommodation"),
                    SpanQueryBuilder.build(parser.parse("accommodation (accommodation)"), 10));
                final SpanQuery empty = SpanQueryBuilder.build(parser.parse("accommodation zzzz*"), 10);
                assertEquals(0, new IndexSearcher(reader).count(empty));
            }
        }
    }

    /**
     * Verifies the per-variant bounded wildcard selection and the explicit
     * truncation signal, retaining a term with greater document frequency.
     * @throws IOException if the in-memory index cannot be accessed
     */
    @Test
    public void wildcardLimit() throws IOException
    {
        try (var directory = new ByteBuffersDirectory();
             var analyzer = new KeywordAnalyzer();
             var writer = new IndexWriter(directory, new IndexWriterConfig(analyzer))) {
            final Document doc = new Document();
            for (int i = 0; i < 300; i++) doc.add(new TextField(FIELD, "pref" + i, Field.Store.NO));
            writer.addDocument(doc);
            writer.addDocument(document(List.of("pref299")));
            try (var reader = DirectoryReader.open(writer)) {
                final var parser = parser(reader, List.of());
                final LexicalQuery q = parser.parse("pref*");
                assertTrue(q.truncated());
                assertEquals(256, q.termIds().length);
                assertTrue(Arrays.binarySearch(q.termIds(), q.lexicon().id("pref299")) >= 0);
            }
        }
    }

    /**
     * Creates a document using one exact indexed token for each supplied form.
     * @param terms indexed forms
     * @return test document
     */
    private static Document document(final List<String> terms)
    {
        final Document doc = new Document();
        for (final String term : terms) doc.add(new TextField(FIELD, term, Field.Store.NO));
        return doc;
    }

    /**
     * Creates a parser without external linguistic resources.
     * @param reader frozen test reader
     * @param stops optional stopwords
     * @return lexical parser bound to the test field
     * @throws IOException if the dictionary cannot be built
     */
    private static LexicalQueryParser parser(final DirectoryReader reader, final List<String> stops) throws IOException
    {
        return new LexicalQueryParser(reader, new TermLexicon(reader, FIELD), new FrenchCliticTokenizer(),
            null, new CharArraySet(stops, false));
    }

    /**
     * Builds one expected exact positional query.
     * @param value indexed form
     * @return expected span term query
     */
    private static SpanTermQuery term(final String value)
    {
        return new SpanTermQuery(new Term(FIELD, value));
    }
}

package com.github.oeuvres.alix.lucene.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.apache.lucene.analysis.core.WhitespaceAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.store.Directory;
import org.apache.lucene.util.FixedBitSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.github.oeuvres.alix.lucene.output.SeriesData;
import com.github.oeuvres.alix.lucene.terms.HistoNeighbors;
import com.github.oeuvres.alix.lucene.terms.TermLexicon;
import com.github.oeuvres.alix.lucene.terms.TermStats;
import com.github.oeuvres.alix.lucene.terms.TopTerms;
import com.github.oeuvres.alix.lucene.terms.TopTerms.TermEntry;
import com.github.oeuvres.alix.lucene.vecs.VecModel;

/** Regression tests for authoritative rankings and shared population counts. */
public class RankedTopTermsTest
{
    private static final String FIELD = "content";

    @TempDir
    Path temp;

    /**
     * Tests that dated counts include documents only once per term and that
     * positive and inverse rankings retain signed scores and share counts.
     * @throws IOException if fixture creation or collection fails
     */
    @Test
    public void chronology() throws IOException
    {
        try (Directory directory = new ByteBuffersDirectory()) {
            index(directory,
                "pivot positive negative negative negative filler filler filler",
                "pivot pivot positive positive negative negative filler filler",
                "pivot pivot pivot positive positive positive negative filler",
                "pivot positive positive");
            try (DirectoryReader reader = DirectoryReader.open(directory)) {
                final TopTerms terms = terms(reader);
                final TermLexicon lexicon = terms.lexicon();
                final int pivot = lexicon.id("pivot");
                final LexicalQuery.Atom atom = new LexicalQuery.Atom(
                    "pivot", "pivot", new int[] {pivot}, false, false, false);
                final LexicalQuery query = new LexicalQuery(lexicon,
                    new LexicalQuery.Group("pivot", "pivot", List.of(atom)));
                final FixedBitSet dated = new FixedBitSet(reader.maxDoc());
                dated.set(0, 3);
                final SeriesData data = new SeriesData(2000, 2002,
                    new int[] {2000, 2001, 2002, 0}, dated, new int[] {1, 1, 1});
                data.distribute(terms.termStats(), null);

                final HistoNeighbors.Result result = HistoNeighbors.find(reader, query,
                    terms.termStats(), data, null, 10, 1, 3);
                final HistoNeighbors.Focus focus = result.focuses().get(0);
                assertTrue(focus.eligible());
                assertEquals(6L, focus.freq());
                assertEquals(3, focus.docs());
                assertEquals(6L, result.population().termFreq(pivot));
                assertEquals(3, result.population().docs(pivot));
                assertEquals(7L, terms.termFreq(pivot));

                assertSame(focus.positive().termFreqRef(), focus.negative().termFreqRef());
                final TermEntry positive = find(focus.positive(), "positive");
                final TermEntry negative = find(focus.negative(), "negative");
                assertEquals(6L, positive.freq());
                assertEquals(3L, positive.docs());
                assertEquals(8L, positive.fieldFreq());
                assertEquals(3, result.years(positive.termId()));
                assertEquals(1d, positive.score(), 1e-10);
                assertEquals(-1d, negative.score(), 1e-10);
            }
        }
    }

    /**
     * Tests that external order is not reconstructed from the diagnostic scores.
     * @throws IOException if the fixture cannot be prepared
     */
    @Test
    public void externalOrder() throws IOException
    {
        try (Directory directory = new ByteBuffersDirectory()) {
            index(directory, "alpha alpha beta gamma");
            try (DirectoryReader reader = DirectoryReader.open(directory)) {
                final TopTerms terms = terms(reader);
                final int alpha = terms.lexicon().id("alpha");
                final int beta = terms.lexicon().id("beta");
                final double[] weights = new double[terms.lexicon().vocabSize()];
                weights[alpha] = 10d;
                weights[beta] = -0.5d;
                terms.setRanking(new int[] {beta, alpha}, weights, null);
                assertEquals(beta, terms.termId(0));
                assertEquals(-0.5d, terms.entry(0).score());
                assertEquals(alpha, terms.termId(1));
                assertEquals(10d, terms.entry(1).score());

                terms.setOrderedRanking(new int[] {alpha, beta}, new double[] {0d, -0.9d}, null);
                assertEquals(0d, terms.entry(0).score());
                assertEquals(-0.9d, terms.entry(1).score());
                assertThrows(IllegalArgumentException.class,
                    () -> terms.setOrderedRanking(new int[] {alpha, alpha}, null, null));
            }
        }
    }

    /**
     * Tests copy-on-write population isolation in independently ranked views.
     * @throws IOException if the fixture cannot be prepared
     */
    @Test
    public void forkPopulation() throws IOException
    {
        try (Directory directory = new ByteBuffersDirectory()) {
            index(directory, "alpha alpha beta gamma");
            try (DirectoryReader reader = DirectoryReader.open(directory)) {
                final TopTerms source = terms(reader);
                final int alpha = source.lexicon().id("alpha");
                final int beta = source.lexicon().id("beta");
                final TopTerms.Population population = source.beginPopulation();
                population.termFreq()[alpha] = 2L;
                population.termFreq()[beta] = 1L;
                population.termDocs()[alpha] = 1;
                population.termDocs()[beta] = 1;
                population.termContexts()[alpha] = 1;
                population.termContexts()[beta] = 1;
                population.complete(3L, 1, 1);

                final TopTerms fork = source.forkPopulation();
                fork.setOrderedRanking(new int[] {beta, alpha}, null, null);
                assertSame(source.termFreqRef(), fork.termFreqRef());
                source.populationExclude(new int[] {alpha});
                assertEquals(0L, source.termFreq(alpha));
                assertEquals(2L, fork.termFreq(alpha));
                fork.populationExclude(new int[] {beta});
                assertEquals(1L, source.termFreq(beta));
                assertEquals(0L, fork.termFreq(beta));
            }
        }
    }

    /**
     * Tests that unindexed nearest vectors cannot consume a published top-K slot.
     * Negative cosine scores remain valid when fewer positive neighbors exist.
     * @throws IOException if the fixture cannot be prepared
     */
    @Test
    public void indexedVectorNeighbors() throws IOException
    {
        try (Directory directory = new ByteBuffersDirectory()) {
            index(directory, "pivot beta beta gamma");
            try (DirectoryReader reader = DirectoryReader.open(directory)) {
                final TopTerms terms = terms(reader);
                final Path path = temp.resolve("model.bin");
                VecModel.write(path, new String[] {"pivot", "unindexed", "beta", "gamma"},
                    new double[][] {{1, 0}, {1, 0.01}, {1, 1}, {-1, 0}});
                final VecModel model = VecModel.load(path);
                model.nearest(new int[] {model.id("pivot")}, 2, terms, null);
                assertEquals(2, terms.size());
                assertEquals("beta", terms.entry(0).form());
                assertEquals(2L, terms.entry(0).freq());
                assertEquals("gamma", terms.entry(1).form());
                assertEquals(1L, terms.entry(1).freq());
                assertEquals(-1d, terms.entry(1).score(), 1e-6);
            }
        }
    }

    /**
     * Returns one retained word from a ranking.
     * @param terms ranked terms
     * @param form word to find
     * @return the ranked entry
     */
    private static TermEntry find(final TopTerms terms, final String form)
    {
        for (final TermEntry term : terms) {
            if (form.equals(term.form())) return term;
        }
        throw new AssertionError("Missing ranked word: " + form);
    }

    /**
     * Creates a small positional index in insertion order.
     * @param directory destination directory
     * @param texts document texts
     * @throws IOException if indexing fails
     */
    private static void index(final Directory directory, final String... texts) throws IOException
    {
        try (WhitespaceAnalyzer analyzer = new WhitespaceAnalyzer();
                IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig(analyzer))) {
            for (int i = 0; i < texts.length; i++) {
                final Document doc = new Document();
                doc.add(new StringField("alix.id", "d" + i, Field.Store.YES));
                doc.add(new TextField(FIELD, texts[i], Field.Store.NO));
                writer.addDocument(doc);
            }
        }
    }

    /**
     * Opens the field-aligned lexicon and count population.
     * @param reader index reader
     * @return whole-field term population
     * @throws IOException if statistics cannot be built
     */
    private TopTerms terms(final DirectoryReader reader) throws IOException
    {
        final Path side = Files.createDirectory(temp.resolve("stats"));
        return new TopTerms(TermStats.openOrBuild(reader, side, FIELD),
            new TermLexicon(reader, FIELD));
    }
}

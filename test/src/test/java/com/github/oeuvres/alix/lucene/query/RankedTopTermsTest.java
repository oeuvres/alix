package com.github.oeuvres.alix.lucene.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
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
import com.github.oeuvres.alix.lucene.terms.KeynessScorer.SimpleMaths;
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
     * Tests pooling before keyness, exact Jensen–Shannon similarity,
     * filtered and undated counts, rare terms, and inclusion of pivots.
     * @throws IOException if fixture creation or collection fails
     */
    @Test
    public void chronology() throws IOException
    {
        try (Directory directory = new ByteBuffersDirectory()) {
            index(directory,
                "pivot ".repeat(2) + "twin ".repeat(2) + "inverse ".repeat(8) + "filler ".repeat(8),
                "partner ".repeat(5) + "twin ".repeat(5) + "rare " + "filler ".repeat(9),
                "pivot ".repeat(6) + "partner " + "twin ".repeat(7) + "filler ".repeat(6),
                "inverse ".repeat(8) + "filler ".repeat(12),
                "pivot partner twin", // undated
                "pivot partner twin"); // excluded by filter
            try (DirectoryReader reader = DirectoryReader.open(directory)) {
                final TopTerms terms = terms(reader);
                final TermLexicon lexicon = terms.lexicon();
                final int pivot = lexicon.id("pivot");
                final int partner = lexicon.id("partner");
                final LexicalQuery.Group group = new LexicalQuery.Group(
                    "(pivot partner)", "(pivot partner)", List.of(
                        new LexicalQuery.Atom("pivot", "pivot",
                            new int[] {pivot}, false, false, false),
                        new LexicalQuery.Atom("partner", "partner",
                            new int[] {partner}, false, false, false)));
                final LexicalQuery query = new LexicalQuery(lexicon,
                    new LexicalQuery.Group("(pivot partner)", "(pivot partner)", List.of(group)));
                final FixedBitSet dated = new FixedBitSet(reader.maxDoc());
                dated.set(0, 4);
                dated.set(5);
                final FixedBitSet filter = new FixedBitSet(reader.maxDoc());
                filter.set(0, 5);
                final SeriesData data = new SeriesData(2000, 2004,
                    new int[] {2000, 2001, 2002, 2004, 0, 2001}, dated,
                    new int[] {1, 2, 1, 0, 1});
                data.distribute(terms.termStats(), filter);

                final HistoNeighbors.Result result = HistoNeighbors.find(reader, query,
                    terms.termStats(), data, filter, 10);
                assertTrue(result.eligible());
                assertEquals(14L, result.freq());
                assertEquals(3, result.docs());
                assertEquals(3, result.occupiedYears());
                assertEquals(8L, result.terms().termFreq(pivot));
                assertEquals(2, result.terms().docs(pivot));
                assertEquals(6L, result.terms().termFreq(partner));
                assertEquals(10L, terms.termFreq(pivot));

                final long[] pooled = {2, 5, 7, 0, 0};
                final TermEntry twin = find(result.terms(), "twin");
                assertEquals("twin", result.terms().entry(0).form());
                assertEquals(14L, twin.freq());
                assertEquals(3L, twin.docs());
                assertEquals(16L, twin.fieldFreq());
                assertEquals(3, result.years(twin.termId()));
                assertEquals(1d, twin.score(), 1e-12);
                final TermEntry pivotEntry = find(result.terms(), "pivot");
                assertEquals(expectedSimilarity(pooled, new long[] {2, 0, 6, 0, 0},
                    data.tokens(), 4), pivotEntry.score(), 1e-12);
                final TermEntry partnerEntry = find(result.terms(), "partner");
                assertEquals(expectedSimilarity(pooled, new long[] {0, 5, 1, 0, 0},
                    data.tokens(), 4), partnerEntry.score(), 1e-12);
                final TermEntry rare = find(result.terms(), "rare");
                assertEquals(1L, rare.freq());
                assertEquals(1, result.years(rare.termId()));
                assertEquals(expectedSimilarity(pooled, new long[] {0, 1, 0, 0, 0},
                    data.tokens(), 4), rare.score(), 1e-12);
                for (final TermEntry term : result.terms()) {
                    assertFalse("inverse".equals(term.form()));
                    assertTrue(term.score() > 0d && term.score() <= 1d);
                }
                assertEquals(16L, result.terms().termFreq(lexicon.id("inverse")));

                final SeriesData singleYear = new SeriesData(2000, 2004,
                    new int[] {2000, 2001, 2002, 2004, 0, 2001}, dated,
                    new int[] {1, 2, 1, 0, 1});
                final FixedBitSet oneDoc = new FixedBitSet(reader.maxDoc());
                oneDoc.set(0);
                singleYear.distribute(terms.termStats(), oneDoc);
                final HistoNeighbors.Result undefined = HistoNeighbors.find(reader, query,
                    terms.termStats(), singleYear, oneDoc, 10);
                assertFalse(undefined.eligible());
                assertEquals(0, undefined.terms().size());
                assertEquals(2L, undefined.freq());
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
     * Reference calculation using the direct Jensen–Shannon definition.
     * @param focus pooled focus occurrences by year
     * @param candidate candidate occurrences by year
     * @param population dated reference tokens by year
     * @param docs total dated reference documents
     * @return Jensen–Shannon similarity
     */
    private static double expectedSimilarity(final long[] focus, final long[] candidate,
            final long[] population, final int docs)
    {
        final double[] p = referenceProfile(focus, population, docs);
        final double[] q = referenceProfile(candidate, population, docs);
        double divergence = 0d;
        for (int i = 0; i < p.length; i++) {
            final double m = (p[i] + q[i]) / 2d;
            if (p[i] > 0d) divergence += p[i] * Math.log(p[i] / m);
            if (q[i] > 0d) divergence += q[i] * Math.log(q[i] / m);
        }
        return 1d - divergence / (2d * Math.log(2d));
    }

    /**
     * Independently builds a probability distribution of positive keyness.
     * @param counts lexical occurrences by year
     * @param population reference tokens by year
     * @param docs total dated reference documents
     * @return normalized keyness profile
     */
    private static double[] referenceProfile(final long[] counts, final long[] population,
            final int docs)
    {
        final long total = Arrays.stream(population).sum();
        final long cf = Arrays.stream(counts).sum();
        final SimpleMaths scorer = new SimpleMaths();
        scorer.corpus(total, docs);
        final double[] values = new double[counts.length];
        double sum = 0d;
        for (int i = 0; i < values.length; i++) {
            if (population[i] == 0 || counts[i] == 0) continue;
            scorer.focus(population[i], 0);
            final double score = scorer.score(counts[i], cf, 0);
            if (score > 1d) values[i] = Math.log(score);
            sum += values[i];
        }
        for (int i = 0; i < values.length; i++) values[i] /= sum;
        return values;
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

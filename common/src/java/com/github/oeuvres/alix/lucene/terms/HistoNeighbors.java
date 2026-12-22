package com.github.oeuvres.alix.lucene.terms;

import java.io.IOException;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.MultiTerms;
import org.apache.lucene.index.PostingsEnum;
import org.apache.lucene.index.Terms;
import org.apache.lucene.index.TermsEnum;
import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.util.FixedBitSet;

import com.github.oeuvres.alix.lucene.output.SeriesData;
import com.github.oeuvres.alix.lucene.query.LexicalQuery;
import com.github.oeuvres.alix.lucene.terms.KeynessScorer.SimpleMaths;

/**
 * Ranks terms by Jensen–Shannon similarity of their chronological keyness
 * profiles. Each populated bin is a Simple Maths focus against the remaining
 * dated reference population. Underrepresentation has zero mass. Two
 * independent options control logarithmic compression of positive ratios
 * and L1 normalization of the profiles. Both are enabled by default.
 * With L1 normalization the score is the standard Jensen–Shannon similarity;
 * without it, the score is the reciprocal of one plus the generalized
 * Jensen–Shannon divergence between nonnegative profiles. Disjoint supports
 * are excluded in both cases.
 *
 * <p>Query pivots are pooled before scoring, counting each indexed occurrence
 * once and each matching document once. The dated vocabulary is traversed
 * once, with one reusable candidate profile and a bounded ranking queue.
 * No term-by-year matrix, frequency threshold or minimum year coverage is
 * required. Pivot counts are retained in the dated population, but pivots
 * are excluded from the ranking.</p>
 */
public final class HistoNeighbors
{
    /** Natural logarithm of two. */
    private static final double LN2 = Math.log(2d);

    /** Converts the normalized overlapping entropy sum to similarity in [0, 1]. */
    private static final double INV_TWO_LOG_2 = 1d / (2d * LN2);

    /**
     * Dated population and its single chronological ranking.
     * @param terms ranked terms, also holding counts for the entire dated vocabulary
     * @param years occupied bins by dense term id
     * @param freq focus occurrences
     * @param docs distinct focus documents
     * @param occupiedYears occupied focus bins
     * @param eligible whether the focus has positive keyness mass
     */
    public record Result(TopTerms terms, int[] years, long freq, int docs,
            int occupiedYears, boolean eligible)
    {
        /**
         * Returns the number of occupied bins of a term.
         * @param termId dense field term id
         * @return occupied bin count
         */
        public int years(final int termId) { return years[termId]; }
    }

    /**
     * Entry of the bounded ranking queue.
     * @param termId dense field term id
     * @param score Jensen–Shannon similarity
     */
    private record Neighbor(int termId, double score) {}

    /** Higher similarity first, then lower term id. */
    private static final Comparator<Neighbor> BEST = Comparator
        .comparingDouble(Neighbor::score).reversed().thenComparingInt(Neighbor::termId);

    /** Prevents instantiation of this utility class. */
    private HistoNeighbors() {}

    /**
     * Collects a single lexical focus and ranks its chronological neighbors
     * using logarithmic compression and L1 normalization.
     * The reference data must already have been distributed with the supplied
     * filter and must not contain previously collected series.
     *
     * @param reader frozen index reader
     * @param query resolved lexical expression with exactly one top-level focus
     * @param stats statistics of the same text field and reader
     * @param data distributed reference population on the integer axis
     * @param filter eligible global document ids, or null
     * @param limit maximum number of ranked terms
     * @return dated vocabulary counts and one ranked list
     * @throws IOException if postings cannot be read
     * @throws IllegalArgumentException if the arguments or fields are incompatible
     */
    public static Result find(final IndexReader reader, final LexicalQuery query,
            final TermStats stats, final SeriesData data, final FixedBitSet filter,
            final int limit) throws IOException
    {
        return find(reader, query, stats, data, filter, limit, true, true);
    }

    /**
     * Collects a single lexical focus and ranks its chronological neighbors
     * with independently configurable logarithmic compression and L1
     * normalization. The reference data must already have been distributed
     * with the supplied filter and must not contain previously collected series.
     *
     * @param reader frozen index reader
     * @param query resolved lexical expression with exactly one top-level focus
     * @param stats statistics of the same text field and reader
     * @param data distributed reference population on the integer axis
     * @param filter eligible global document ids, or null
     * @param limit maximum number of ranked terms
     * @param ln true to use ln(ratio), false to use ratio minus one
     * @param l1 true to normalize each profile by its total positive mass
     * @return dated vocabulary counts and one ranked list
     * @throws IOException if postings cannot be read
     * @throws IllegalArgumentException if the arguments or fields are incompatible
     */
    public static Result find(final IndexReader reader, final LexicalQuery query,
            final TermStats stats, final SeriesData data, final FixedBitSet filter,
            final int limit, final boolean ln, final boolean l1) throws IOException
    {
        if (limit < 1 || !data.series().isEmpty() || query.root().children().size() != 1
                || !query.field().equals(stats.field()) || stats.maxDoc() != reader.maxDoc()) {
            throw new IllegalArgumentException("Invalid chronological neighbor arguments");
        }
        HistoTerms.collect(reader, query, data, filter);
        final TermLexicon lexicon = query.lexicon();
        final long[] population = data.tokens();
        final long corpusTokens = Arrays.stream(population).sum();
        final int corpusDocs = Arrays.stream(data.docs()).sum();
        final SimpleMaths[] scorers = scorers(population, corpusTokens, corpusDocs);

        // HistoTerms has already pooled distinct pivots in the single series.
        final SeriesData.Series series = data.series().get(0);
        final long[] focusCounts = series.tokens();
        final long focusFreq = Arrays.stream(focusCounts).sum();
        final int focusDocs = Arrays.stream(series.docs()).sum();
        int focusYears = 0;
        for (final long count : focusCounts) if (count > 0) focusYears++;
        final double[] focusVector = new double[population.length];
        final double focusMass = profile(focusCounts, focusFreq, focusDocs, population, corpusTokens, scorers, focusVector, ln);
        final boolean eligible = focusMass > 0d;
        final Similarity similarity = eligible ? new Similarity(focusVector, focusMass, l1) : null;

        final TopTerms dated = new TopTerms(stats, lexicon);
        final TopTerms.Population datedCounts = dated.beginPopulation();
        final long[] frequencies = datedCounts.termFreq();
        final int[] documents = datedCounts.termDocs();
        final int[] contexts = datedCounts.termContexts();
        final int[] coverage = new int[lexicon.vocabSize()];
        final BitSet pivots = new BitSet(lexicon.vocabSize());
        for (final int id : query.termIds()) pivots.set(id);
        final PriorityQueue<Neighbor> queue = new PriorityQueue<>(BEST.reversed());
        final Terms terms = MultiTerms.getTerms(reader, query.field());
        if (terms == null || !terms.hasFreqs()) {
            throw new IllegalArgumentException("No indexed frequencies for field " + query.field());
        }
        final TermsEnum iterator = terms.iterator();
        PostingsEnum postings = null;
        final long[] counts = new long[population.length];
        final double[] vector = new double[population.length];
        int termId = 0;
        while (iterator.next() != null) {
            // TermStats and TermLexicon share this merged lexicographic order.
            termId++;
            Arrays.fill(counts, 0L);
            postings = iterator.postings(postings, PostingsEnum.FREQS);
            long freq = 0;
            int docs = 0;
            int years = 0;
            for (int docId = postings.nextDoc(); docId != DocIdSetIterator.NO_MORE_DOCS;
                    docId = postings.nextDoc()) {
                if (filter != null && !filter.get(docId)) continue;
                final int bin = data.index(docId);
                if (bin < 0 || population[bin] <= 0) continue;
                final int n = postings.freq();
                if (counts[bin] == 0) years++;
                counts[bin] += n;
                freq += n;
                docs++;
            }
            frequencies[termId] = freq;
            documents[termId] = docs;
            contexts[termId] = docs; // one document is one context internally
            coverage[termId] = years;
            if (!eligible || freq == 0 || pivots.get(termId)) continue;

            final double mass = profile(counts, freq, docs, population, corpusTokens, scorers, vector, ln);
            if (!(mass > 0d)) continue;
            final double score = similarity.score(vector, mass);
            if (!(score > 0d)) continue;

            // Equal scores keep the earlier (lower) term id.
            if (queue.size() < limit) queue.add(new Neighbor(termId, score));
            else if (score > queue.peek().score()) {
                queue.poll();
                queue.add(new Neighbor(termId, score));
            }
        }
        datedCounts.complete(corpusTokens, corpusDocs, corpusDocs);
        final List<Neighbor> ordered = queue.stream().sorted(BEST).toList();
        final int[] ids = new int[ordered.size()];
        final double[] scores = new double[ordered.size()];
        for (int rank = 0; rank < ids.length; rank++) {
            ids[rank] = ordered.get(rank).termId();
            scores[rank] = ordered.get(rank).score();
        }
        dated.setOrderedRanking(ids, scores, null);
        return new Result(dated, coverage, focusFreq, focusDocs, focusYears, eligible);
    }

    /**
     * Builds the unnormalized positive Simple Maths profile. Positive ratios
     * are either compressed by the natural logarithm or shifted by subtracting
     * one, so statistical independence has zero mass in both cases. Every bin
     * is overwritten so the destination can be reused between candidates.
     *
     * @param counts lexical occurrences per bin
     * @param freq lexical occurrences in the dated reference population
     * @param docs distinct documents containing the lexical population
     * @param population dated reference tokens per bin
     * @param corpusTokens total dated reference tokens
     * @param scorers configured scorer by bin, null for degenerate comparisons
     * @param vector destination for nonnegative keyness values
     * @param ln true to use ln(ratio), false to use ratio minus one
     * @return total positive keyness mass, zero for an undefined profile
     */
    private static double profile(final long[] counts, final long freq, final int docs,
            final long[] population, final long corpusTokens,
            final SimpleMaths[] scorers, final double[] vector, final boolean ln)
    {
        double mass = 0d;
        for (int i = 0; i < vector.length; i++) {
            double value = 0d;
            // Compare count margins first: exact independence must not
            // acquire positive mass from floating-point rate multiplication.
            if (counts[i] > 0 && scorers[i] != null
                    && counts[i] * (double) corpusTokens > freq * (double) population[i]) {
                final double ratio = scorers[i].score(counts[i], freq, docs);
                if (ratio > 1d && Double.isFinite(ratio)) value = ln ? Math.log(ratio) : ratio - 1d;
            }
            vector[i] = value;
            mass += value;
        }
        return mass;
    }

    /**
     * Configures exactly one Simple Maths scorer per nondegenerate bin.
     * All use the same dated corpus and the default specificity and smoothing.
     *
     * @param population reference token counts per bin
     * @param corpusTokens total dated reference tokens
     * @param corpusDocs total dated reference documents
     * @return scorers indexed by bin, null for empty or all-corpus bins
     */
    private static SimpleMaths[] scorers(final long[] population, final long corpusTokens,
            final int corpusDocs)
    {
        final SimpleMaths[] scorers = new SimpleMaths[population.length];
        if (corpusTokens <= 0 || corpusDocs <= 0) return scorers;
        for (int i = 0; i < scorers.length; i++) {
            if (population[i] <= 0 || population[i] >= corpusTokens) continue;
            final SimpleMaths scorer = new SimpleMaths();
            scorer.corpus(corpusTokens, corpusDocs);
            scorer.focus(population[i], 0);
            scorers[i] = scorer;
        }
        return scorers;
    }

    /**
     * Prepared focus for standard or generalized Jensen–Shannon comparison,
     * using only dimensions with positive mass in both profiles. The entire
     * masses are retained so unshared dimensions contribute to the divergence.
     */
    private static final class Similarity
    {
        private final int[] indices;
        private final double[] p;
        private final double[] pLogP;
        private final double focusMass;
        private final boolean l1;

        /**
         * Optionally normalizes the focus and caches its positive coordinates
         * and entropy contributions.
         * @param vector nonnegative, unnormalized focus
         * @param mass positive sum of the focus values
         * @param l1 true to normalize profiles by their positive mass
         */
        private Similarity(final double[] vector, final double mass, final boolean l1)
        {
            this.l1 = l1;
            this.focusMass = mass;
            final double divisor = l1 ? mass : 1d;
            int size = 0;
            for (final double value : vector) if (value > 0d) size++;
            indices = new int[size];
            p = new double[size];
            pLogP = new double[size];
            int pos = 0;
            for (int i = 0; i < vector.length; i++) {
                if (vector[i] <= 0d) continue;
                final double value = vector[i] / divisor;
                indices[pos] = i;
                p[pos] = value;
                pLogP[pos] = value * Math.log(value);
                pos++;
            }
        }

        /**
         * Computes similarity from the overlapping entropy sum. With L1,
         * returns one minus Jensen–Shannon divergence divided by ln(2).
         * Without L1, returns one divided by one plus the generalized
         * Jensen–Shannon divergence, preserving its ascending distance order
         * without changing the descending similarity ranking.
         * Disjoint supports return zero in both modes; scores from different
         * modes are not directly comparable.
         * @param vector unnormalized candidate
         * @param mass positive sum of all candidate values
         * @return similarity in [0, 1], zero for disjoint supports
         */
        private double score(final double[] vector, final double mass)
        {
            final double divisor = l1 ? mass : 1d;
            double sum = 0d;
            for (int i = 0; i < indices.length; i++) {
                final double value = vector[indices[i]];
                if (value <= 0d) continue;
                final double q = value / divisor;
                final double pq = p[i] + q;
                sum += pq * Math.log(pq) - pLogP[i] - q * Math.log(q);
            }
            if (l1) return Math.max(0d, Math.min(1d, sum * INV_TWO_LOG_2));
            if (!(sum > 0d)) return 0d;
            final double divergence = Math.max(0d, 0.5d * ((focusMass + mass) * LN2 - sum));
            return 1d / (1d + divergence);
        }
    }
}

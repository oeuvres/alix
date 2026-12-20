package com.github.oeuvres.alix.lucene.terms;

import java.io.IOException;
import java.util.ArrayList;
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
import com.github.oeuvres.alix.lucene.terms.TermLexicon.TermFlag;

/**
 * Finds positive and negative chronological neighbors of lexical populations.
 * Similarity is Pearson correlation of annual relative frequencies over bins
 * with a nonzero reference token population. Actual zeros are observations;
 * empty reference bins are excluded. Both candidates and focuses require
 * minimum lexical support and a nonconstant profile.
 *
 * <p>All focuses share one traversal of the candidate vocabulary and its
 * frequency postings. Only the current candidate profile and bounded result
 * queues are retained; no term-by-year matrix is constructed.</p>
 */
public final class HistoNeighbors
{
    /**
     * Neighbors of one focus, with independently ordered positive and negative lists.
     * @param freq focus occurrences in dated documents
     * @param docs distinct dated documents containing the focus
     * @param years occupied bins of the focus
     * @param eligible whether the focus has enough support and a varying profile
     * @param positive positively correlated ranked terms
     * @param negative negatively correlated ranked terms
     */
    public record Focus(long freq, int docs, int years, boolean eligible,
            TopTerms positive, TopTerms negative) {}

    /**
     * Shared dated population, term coverage and its focus rankings.
     * @param population dated term counts, including pivots and non-candidates
     * @param years occupied bin counts by dense term id
     * @param focuses independent rankings in query order
     */
    public record Result(TopTerms population, int[] years, List<Focus> focuses)
    {
        /**
         * Returns the number of occupied bins of a term.
         * @param termId dense field term id
         * @return occupied bin count
         */
        public int years(final int termId) { return years[termId]; }
    }

    /** Internal priority-queue entry, not a second public term-list format. */
    private record Neighbor(int termId, double correlation) {}

    /** Greater absolute correlation first, then lower term id. */
    private static final Comparator<Neighbor> BEST = Comparator
            .comparingDouble((Neighbor n) -> Math.abs(n.correlation())).reversed()
            .thenComparingInt(Neighbor::termId);

    /** Prevents instantiation of this utility class. */
    private HistoNeighbors() {}

    /**
     * Collects query series and finds their chronological neighbors.
     * The reference data must already have been distributed with the supplied
     * filter and must not contain previously collected series.
     *
     * @param reader frozen index reader
     * @param query resolved lexical populations
     * @param stats statistics of the same text field and reader
     * @param data distributed reference population on the integer axis
     * @param filter eligible global document ids, or null
     * @param limit maximum candidates per direction and focus
     * @param minFreq minimum occurrences in eligible dated documents
     * @param minYears minimum occupied chronological bins
     * @return shared dated statistics and one ranking pair per query focus
     * @throws IOException if postings cannot be read
     * @throws IllegalArgumentException if the arguments or fields are incompatible
     */
    public static Result find(final IndexReader reader, final LexicalQuery query,
            final TermStats stats, final SeriesData data, final FixedBitSet filter,
            final int limit, final int minFreq, final int minYears) throws IOException
    {
        if (limit < 1 || minFreq < 1 || minYears < 1 || !data.series().isEmpty()
                || !query.field().equals(stats.field()) || stats.maxDoc() != reader.maxDoc()) {
            throw new IllegalArgumentException("Invalid chronological neighbor arguments");
        }
        HistoTerms.collect(reader, query, data, filter);
        final TermLexicon lexicon = query.lexicon();
        final long[] population = data.tokens();
        final List<SeriesData.Series> series = data.series();
        final List<Accumulator> focuses = new ArrayList<>(series.size());
        boolean any = false;
        for (final SeriesData.Series item : series) {
            final long[] counts = item.tokens();
            final Accumulator focus = new Accumulator(counts, population,
                Arrays.stream(item.docs()).sum(), minFreq, minYears);
            focuses.add(focus);
            any |= focus.eligible;
        }
        // Collect the entire dated vocabulary once, independently of candidate
        // eligibility, so the frequency population can be shared by all lists.
        final TopTerms dated = new TopTerms(stats, lexicon);
        final TopTerms.Population datedCounts = dated.beginPopulation();
        final long[] frequencies = datedCounts.termFreq();
        final int[] documents = datedCounts.termDocs();
        final int[] contexts = datedCounts.termContexts();
        final int[] coverage = new int[lexicon.vocabSize()];

        final BitSet excluded = new BitSet(lexicon.vocabSize());
        for (final int termId : query.termIds()) excluded.set(termId);
        final Terms terms = MultiTerms.getTerms(reader, query.field());
        if (terms == null || !terms.hasFreqs()) {
            throw new IllegalArgumentException("No indexed frequencies for field " + query.field());
        }
        final TermsEnum iterator = terms.iterator();
        PostingsEnum postings = null;
        final long[] counts = new long[data.length()];
        final double[] vector = new double[data.length()];
        int termId = 0;
        while (iterator.next() != null) {
            // TermStats and TermLexicon use this same merged lexicographic order.
            termId++;
            // Stopwords, pivots and low-frequency terms still contribute real
            // population counts, although they are never ranked.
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
            if (!any || excluded.get(termId) || lexicon.has(termId, TermFlag.STOPWORD)
                    || freq < minFreq || years < minYears || !normalize(counts, population, vector)) continue;
            for (final Accumulator focus : focuses) {
                if (!focus.eligible) continue;
                double correlation = 0;
                for (int i = 0; i < vector.length; i++) correlation += vector[i] * focus.vector[i];
                correlation = Math.max(-1d, Math.min(1d, correlation));
                if (correlation == 0d) continue;
                final PriorityQueue<Neighbor> queue = correlation > 0 ? focus.positive : focus.negative;
                final Neighbor candidate = new Neighbor(termId, correlation);
                if (queue.size() < limit) queue.add(candidate);
                else if (BEST.compare(candidate, queue.peek()) < 0) {
                    queue.poll();
                    queue.add(candidate);
                }
            }
        }
        final int docs = Arrays.stream(data.docs()).sum();
        datedCounts.complete(Arrays.stream(population).sum(), docs, docs);
        return new Result(dated, coverage, results(dated, focuses));
    }

    /**
     * Centers and L2-normalizes relative frequencies over populated bins.
     * The inner product of two such vectors is their Pearson correlation.
     *
     * @param counts lexical occurrences per bin
     * @param population reference token counts per bin
     * @param vector destination vector
     * @return true when there is a nonconstant profile over at least three bins
     */
    private static boolean normalize(final long[] counts, final long[] population, final double[] vector)
    {
        int n = 0;
        double mean = 0;
        double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < vector.length; i++) {
            vector[i] = 0;
            if (population[i] <= 0) continue;
            final double value = (double) counts[i] / population[i];
            vector[i] = value;
            mean += value;
            min = Math.min(min, value);
            max = Math.max(max, value);
            n++;
        }
        if (n < 3 || min == max) return false;
        mean /= n;
        double sumSquares = 0;
        for (int i = 0; i < vector.length; i++) {
            if (population[i] <= 0) continue;
            vector[i] -= mean;
            sumSquares += vector[i] * vector[i];
        }
        if (!(sumSquares > 0)) return false;
        final double norm = Math.sqrt(sumSquares);
        for (int i = 0; i < vector.length; i++) vector[i] /= norm;
        return true;
    }

    /**
     * Creates a ranking without duplicating the dated population arrays.
     * @param population dated counts
     * @param queue bounded candidate queue
     * @return ordered ranked terms with signed correlation scores
     */
    private static TopTerms ranking(final TopTerms population, final PriorityQueue<Neighbor> queue)
    {
        final List<Neighbor> ordered = queue.stream().sorted(BEST).toList();
        final int[] ids = new int[ordered.size()];
        final double[] scores = new double[ordered.size()];
        for (int rank = 0; rank < ids.length; rank++) {
            ids[rank] = ordered.get(rank).termId();
            scores[rank] = ordered.get(rank).correlation();
        }
        return population.forkPopulation().setOrderedRanking(ids, scores, null);
    }

    /**
     * Converts bounded queues to ranked views in query order.
     * @param population shared dated population
     * @param focuses accumulators in query order
     * @return ranked results in query order
     */
    private static List<Focus> results(final TopTerms population, final List<Accumulator> focuses)
    {
        return focuses.stream().map(f -> new Focus(f.freq, f.docs, f.years, f.eligible,
                ranking(population, f.positive), ranking(population, f.negative))).toList();
    }

    /** Request-local focus profile and its bounded ranking queues. */
    private static final class Accumulator
    {
        final long freq;
        final int docs;
        final int years;
        final boolean eligible;
        final double[] vector;
        final PriorityQueue<Neighbor> positive = new PriorityQueue<>(BEST.reversed());
        final PriorityQueue<Neighbor> negative = new PriorityQueue<>(BEST.reversed());

        /**
         * Builds a normalized focus profile and evaluates its lexical support.
         * @param counts focus occurrences per bin
         * @param population reference token counts per bin
         * @param docs distinct documents containing the focus
         * @param minFreq minimum frequency
         * @param minYears minimum occupied bins
         */
        Accumulator(final long[] counts, final long[] population, final int docs,
                final int minFreq, final int minYears)
        {
            this.docs = docs;
            long sum = 0;
            int occupied = 0;
            for (int i = 0; i < population.length; i++) {
                if (population[i] <= 0 || counts[i] <= 0) continue;
                sum += counts[i];
                occupied++;
            }
            freq = sum;
            years = occupied;
            vector = new double[population.length];
            eligible = freq >= minFreq && years >= minYears && normalize(counts, population, vector);
        }
    }
}

package com.github.oeuvres.alix.lucene.output;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.util.FixedBitSet;

import com.github.oeuvres.alix.lucene.terms.TermStats;

/**
 * Request-local statistical data distributed over a common dense integer axis.
 *
 * <p>The document coordinates, their presence bitset and the unfiltered
 * document counts are borrowed from the numeric field's cache and are read-only.
 * The reference population and the individual series have independent working
 * arrays, all indexed by {@code value - min()}.</p>
 *
 * <p>Producers accumulate directly into the arrays of a {@link Series} and
 * are responsible for counting distinct matching documents. This class does
 * not interpret the observations or compute scores. It is not thread-safe.</p>
 */
public final class SeriesData
{
    private final int min;
    private final int length;
    private final int[] docValues;
    private final FixedBitSet docHasValue;
    private final int[] docsAll;
    private final List<Series> series = new ArrayList<>();
    private int[] docs;
    private long[] tokens;
    private long[] width;
    private String textField;

    /**
     * Creates an empty statistical accumulator for a numeric field.
     * The supplied arrays and bitset must belong to the same reader snapshot
     * and must not be modified for the lifetime of this accumulator.
     *
     * @param min inclusive lower coordinate
     * @param max inclusive upper coordinate
     * @param docValues raw coordinates by global document id
     * @param docHasValue live documents with a coordinate
     * @param docsAll unfiltered live document counts by bin
     * @throws IllegalArgumentException if the dense range or array lengths are invalid
     * @throws NullPointerException if a required array or bitset is null
     */
    public SeriesData(final int min, final int max, final int[] docValues,
            final FixedBitSet docHasValue, final int[] docsAll)
    {
        final long range = (long) max - min + 1;
        if (range <= 0 || range > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid dense range: [" + min + ", " + max + "]");
        }
        this.min = min;
        this.length = (int) range;
        this.docValues = Objects.requireNonNull(docValues);
        this.docHasValue = Objects.requireNonNull(docHasValue);
        this.docsAll = Objects.requireNonNull(docsAll);
        if (docHasValue.length() != docValues.length || docsAll.length != length) {
            throw new IllegalArgumentException("Inconsistent coordinate array lengths");
        }
    }

    /**
     * Appends an independent series with initially zero matching document counts.
     * Labels need not be unique.
     *
     * @param label readable label
     * @return the new series
     */
    public Series addSeries(final String label)
    {
        final Series result = new Series(label, length);
        series.add(result);
        return result;
    }

    /**
     * Distributes reference document counts, indexed token counts and positional
     * widths over the axis. Documents with a coordinate but no indexed tokens
     * still contribute to the document counts. Repeated calls replace the
     * reference statistics without modifying any series.
     *
     * @param stats statistics of the text field on the same reader snapshot
     * @param filter eligible global document ids, or null for all live documents
     * @throws IllegalArgumentException if the document address spaces differ
     * @throws NullPointerException if stats is null
     */
    public void distribute(final TermStats stats, final FixedBitSet filter)
    {
        Objects.requireNonNull(stats);
        final int maxDoc = docValues.length;
        if (stats.maxDoc() != maxDoc || (filter != null && filter.length() != maxDoc)) {
            throw new IllegalArgumentException("Inconsistent document address spaces");
        }
        textField = stats.field();
        docs = new int[length];
        tokens = new long[length];
        width = new long[length];
        final FixedBitSet candidates = filter == null ? docHasValue : filter;
        for (int from = 0; from < maxDoc;) {
            final int docId = candidates.nextSetBit(from);
            if (docId == DocIdSetIterator.NO_MORE_DOCS) break;
            from = docId + 1;
            final int bin = index(docId);
            if (bin < 0) continue;
            docs[bin]++;
            tokens[bin] += stats.docTokens(docId);
            width[bin] += stats.docWidth(docId);
        }
    }

    /**
     * Returns the reference population's document counts.
     *
     * @return reference counts, or null before distribution
     */
    public int[] docs() { return docs; }

    /**
     * Returns the unfiltered live document counts by bin.
     * The returned cached array must not be modified.
     *
     * @return read-only-by-contract document counts
     */
    public int[] docsAll() { return docsAll; }

    /**
     * Maps a global document id to its bin index.
     *
     * @param docId global document id
     * @return bin index, or -1 for an invalid id, missing or out-of-range value
     */
    public int index(final int docId)
    {
        if (docId < 0 || docId >= docValues.length || !docHasValue.get(docId)) return -1;
        final long bin = (long) docValues[docId] - min;
        return bin < 0 || bin >= length ? -1 : (int) bin;
    }

    /**
     * Returns the number of bins.
     *
     * @return dense axis length
     */
    public int length() { return length; }

    /**
     * Returns the inclusive upper coordinate.
     *
     * @return maximum coordinate
     */
    public int max() { return min + (length - 1); }

    /**
     * Returns the inclusive lower coordinate.
     *
     * @return minimum coordinate
     */
    public int min() { return min; }

    /**
     * Returns the series in insertion order. The list cannot be modified
     * directly; the individual series remain mutable.
     *
     * @return unmodifiable view of the series
     */
    public List<Series> series() { return Collections.unmodifiableList(series); }

    /**
     * Returns the text field of the reference population.
     *
     * @return field name, or null before distribution
     */
    public String textField() { return textField; }

    /**
     * Returns the reference population's indexed token counts.
     *
     * @return counts, or null before distribution
     */
    public long[] tokens() { return tokens; }

    /**
     * Returns the reference population's summed positional widths.
     *
     * @return widths, or null before distribution
     */
    public long[] width() { return width; }

    /**
     * One statistical population on the enclosing data's coordinate system.
     * The document array is allocated immediately; the other measures are
     * allocated on demand. A null measure means it has not been collected,
     * whereas a zero is a value in an allocated measure.
     */
    public static final class Series
    {
        private final String label;
        private final int[] docs;
        private int[] contexts;
        private long[] tokens;
        private double[] scores;

        /**
         * Creates a series with its own matching document counts.
         *
         * @param label readable label
         * @param length common number of bins
         */
        private Series(final String label, final int length)
        {
            this.label = Objects.requireNonNull(label);
            docs = new int[length];
        }

        /**
         * Returns the context counts without allocating a measure.
         *
         * @return counts, or null if not allocated
         */
        public int[] contexts() { return contexts; }

        /**
         * Returns the mutable distinct matching document counts.
         *
         * @return matching document counts
         */
        public int[] docs() { return docs; }

        /**
         * Allocates context counts on first use, preserving subsequent values.
         *
         * @return mutable context counts
         */
        public int[] ensureContexts()
        {
            if (contexts == null) contexts = new int[docs.length];
            return contexts;
        }

        /**
         * Allocates scores on first use, preserving subsequent values.
         *
         * @return mutable scores
         */
        public double[] ensureScores()
        {
            if (scores == null) scores = new double[docs.length];
            return scores;
        }

        /**
         * Allocates token counts on first use, preserving subsequent values.
         *
         * @return mutable token counts
         */
        public long[] ensureTokens()
        {
            if (tokens == null) tokens = new long[docs.length];
            return tokens;
        }

        /**
         * Returns the readable label of this series.
         *
         * @return series label
         */
        public String label() { return label; }

        /**
         * Returns the scores without allocating a measure.
         *
         * @return scores, or null if not allocated
         */
        public double[] scores() { return scores; }

        /**
         * Returns the token counts without allocating a measure.
         *
         * @return counts, or null if not allocated
         */
        public long[] tokens() { return tokens; }
    }
}

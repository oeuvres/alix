package com.github.oeuvres.alix.lucene.terms;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.MultiTerms;
import org.apache.lucene.index.PostingsEnum;
import org.apache.lucene.index.Terms;
import org.apache.lucene.index.TermsEnum;
import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.util.BytesRefBuilder;
import org.apache.lucene.util.FixedBitSet;

import com.github.oeuvres.alix.lucene.output.SeriesData;
import com.github.oeuvres.alix.lucene.query.LexicalQuery;

/**
 * Distributes indexed occurrences of resolved lexical populations over a
 * common numeric axis. Each top-level lexical node defines an independent
 * series, irrespective of how a positional search would interpret that node.
 *
 * <p>Each distinct term's postings are traversed once. A term can contribute
 * to several series, but its occurrences are counted only once within each
 * series. Document counts are distinct within each series.</p>
 *
 * <p>The reader, query lexicon, reference statistics, numeric coordinates and
 * filter must belong to the same frozen index snapshot. The reference
 * population must have been distributed with the same filter before collection.
 * Scoring is a separate pass over the collected arrays, without index access.</p>
 */
public final class HistoTerms
{
    /** Prevents instantiation of this utility class. */
    private HistoTerms() {}

    /**
     * Appends a series for each top-level query node and collects its indexed
     * occurrences and distinct documents. Unresolved nodes produce zero-filled
     * series. The numeric accumulator's coordinate lookup excludes deleted
     * documents and documents without a coordinate.
     *
     * @param reader frozen reader used by the lexical query and numeric field
     * @param query resolved lexical populations in user order
     * @param data accumulator with distributed reference statistics
     * @param filter eligible global document ids, or null for all live documents
     * @throws IOException if postings cannot be read
     * @throws IllegalArgumentException if fields or document address spaces differ,
     *         or the indexed field does not store frequencies
     * @throws IllegalStateException if reference statistics are not distributed
     * @throws NullPointerException if reader, query or data is null
     */
    public static void collect(final IndexReader reader, final LexicalQuery query,
            final SeriesData data, final FixedBitSet filter) throws IOException
    {
        Objects.requireNonNull(reader);
        Objects.requireNonNull(query);
        Objects.requireNonNull(data);
        if (data.tokens() == null) {
            throw new IllegalStateException("Distribute reference statistics before collecting terms");
        }
        if (!query.field().equals(data.textField())) {
            throw new IllegalArgumentException("Query and reference text fields differ");
        }
        final int maxDoc = reader.maxDoc();
        if (filter != null && filter.length() != maxDoc) {
            throw new IllegalArgumentException("Filter and reader document address spaces differ");
        }
        final List<LexicalQuery.Node> nodes = query.root().children();
        final int size = nodes.size();
        if (size == 0) return;

        final TermLexicon lexicon = query.lexicon();
        final Map<Integer, List<Integer>> memberships = new TreeMap<>();
        final long[][] tokens = new long[size][];
        final int[][] docs = new int[size][];
        final FixedBitSet[] seen = new FixedBitSet[size];
        for (int i = 0; i < size; i++) {
            final LexicalQuery.Node node = nodes.get(i);
            final SeriesData.Series series = data.addSeries(node.label());
            tokens[i] = series.ensureTokens();
            docs[i] = series.docs();
            final int[] termIds = node.termIds();
            if (termIds.length == 0) continue;
            seen[i] = new FixedBitSet(maxDoc);
            for (final int termId : termIds) {
                memberships.computeIfAbsent(termId, id -> new ArrayList<>()).add(i);
            }
        }
        if (memberships.isEmpty()) return;
        final Terms terms = MultiTerms.getTerms(reader, query.field());
        if (terms == null || !terms.hasFreqs()) {
            throw new IllegalArgumentException("No indexed frequencies for field '" + query.field() + "'");
        }

        final TermsEnum iterator = terms.iterator();
        final BytesRefBuilder bytes = new BytesRefBuilder();
        PostingsEnum postings = null;
        for (final Map.Entry<Integer, List<Integer>> entry : memberships.entrySet()) {
            final int termId = entry.getKey();
            if (!iterator.seekExact(lexicon.formBytes(termId, bytes))) {
                throw new IllegalArgumentException("Query term missing from reader: " + lexicon.form(termId));
            }
            final int[] seriesIds = entry.getValue().stream().mapToInt(Integer::intValue).toArray();
            postings = iterator.postings(postings, PostingsEnum.FREQS);
            for (int docId = postings.nextDoc(); docId != DocIdSetIterator.NO_MORE_DOCS;
                    docId = postings.nextDoc()) {
                if (filter != null && !filter.get(docId)) continue;
                final int bin = data.index(docId);
                if (bin < 0) continue;
                final int freq = postings.freq();
                for (final int seriesId : seriesIds) {
                    tokens[seriesId][bin] += freq;
                    if (!seen[seriesId].get(docId)) {
                        seen[seriesId].set(docId);
                        docs[seriesId][bin]++;
                    }
                }
            }
        }
    }

    /**
     * Scores every collected token series, using each bin as the focus and
     * all other bins of the reference population as its comparison corpus.
     * The series' union counts and distinct document counts supply collection
     * frequency and document frequency; no per-term scores are averaged.
     *
     * <p>The supplied scorer is request-local and reinitialized for every bin.
     * Missing or degenerate comparisons and non-finite scorer results remain
     * {@link Double#NaN}. Existing scorer semantics are preserved, including
     * their exclusion of absent terms. Serialization may represent these
     * undefined scores as JSON null.</p>
     *
     * @param data accumulator with reference and collected series counts
     * @param scorer configured Alix keyness scorer
     * @throws IllegalStateException if reference statistics are not distributed
     * @throws NullPointerException if data or scorer is null
     */
    public static void score(final SeriesData data, final KeynessScorer scorer)
    {
        Objects.requireNonNull(data);
        Objects.requireNonNull(scorer);
        final long[] reference = data.tokens();
        if (reference == null || data.docs() == null) {
            throw new IllegalStateException("Distribute reference statistics before scoring terms");
        }
        final long corpusTokens = Arrays.stream(reference).sum();
        final int corpusDocs = Arrays.stream(data.docs()).sum();
        if (corpusTokens > 0 && corpusDocs > 0) scorer.corpus(corpusTokens, corpusDocs);
        for (final SeriesData.Series series : data.series()) {
            final long[] tokens = series.tokens();
            if (tokens == null) continue;
            final double[] scores = series.ensureScores();
            Arrays.fill(scores, Double.NaN);
            final long cf = Arrays.stream(tokens).sum();
            final int df = Arrays.stream(series.docs()).sum();
            if (corpusTokens <= 0 || corpusDocs <= 0 || cf <= 0 || df <= 0) continue;
            for (int bin = 0; bin < reference.length; bin++) {
                final long focusTokens = reference[bin];
                if (focusTokens <= 0 || focusTokens >= corpusTokens) continue;
                scorer.focus(focusTokens, 0);
                final double value = scorer.score(tokens[bin], cf, df);
                if (Double.isFinite(value)) scores[bin] = value;
            }
        }
    }
}

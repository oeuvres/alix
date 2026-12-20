package com.github.oeuvres.alix.lucene.terms;

import java.io.IOException;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Objects;

import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.MultiTerms;
import org.apache.lucene.index.PostingsEnum;
import org.apache.lucene.index.Terms;
import org.apache.lucene.index.TermsEnum;
import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.util.FixedBitSet;

import com.github.oeuvres.alix.lucene.terms.TermLexicon.TermFlag;
import com.github.oeuvres.alix.util.TopArray;

/**
 * Mutable term-population and optional ranking for one indexed text field.
 *
 * <p>
 * A {@code TopTerms} instance is bound to one field's immutable
 * {@link TermStats} and {@link TermLexicon}. The global field statistics remain
 * owned by {@link TermStats}; this class only keeps references to the current
 * population counts.
 * </p>
 *
 * <p>
 * On construction, the current population is the whole field: occurrence,
 * document-count, and context-count arrays alias {@link TermStats}. In that
 * default population one document is one context. Calling
 * {@link #select(IndexReader, FixedBitSet)} or {@link #beginPopulation()}
 * switches the instance to local mutable buffers.
 * </p>
 *
 * <p>
 * Terms may be removed from the analytical population through
 * {@link #populationExclude(int[])}. Their local counts are preserved as immutable
 * {@link ExcludedTerm} snapshots for display, while ranking and token totals use
 * the remaining vocabulary.
 * </p>
 *
 * <p>
 * Ranking is optional. A population may be prepared without producing a ranking.
 * {@link #include(int[])} and {@link #exclude(int[])} retain persistent ranking
 * preferences without changing population counts or scorer totals. Iteration is
 * only available after a ranking method has been called.
 * </p>
 *
 * <p>
 * This class is mutable and not thread-safe.
 * </p>
 */
public final class TopTerms implements Iterable<TopTerms.TermEntry>
{
    /** Indexed field of those term stats. */
    private final String field;
    
    /** Number of contexts in the current population. */
    private int contexts;

    /** Number of documents in the current population. */
    private int docs;

    /** Stable snapshots of terms excluded from the analytical population. */
    private ExcludedTerms excludedTerms = ExcludedTerms.empty();

    /** Source of immutable field-level statistics. */
    private final TermStats termStats;

    /** Optional per-rank highlight strings. */
    private String[] hilites;

    /** Maps dense term ids to display terms. */
    private final TermLexicon lexicon;

    /**
     * Optional active corpus supplying scorer marginals; {@code null} means the
     * immutable whole field in {@link #termStats}.
     */
    private TopTerms corpus;

    /** Caller-defined raw query-event count (descriptive metadata only). */
    private long pivotCount;

    /** Term ids forbidden from rankings without changing population counts. */
    private final BitSet rankingExclude = new BitSet();

    /** Term ids required in rankings without changing population counts. */
    private final BitSet rankingInclude = new BitSet();

    /**
     * True when {@link #termFreq} and {@link #termDocs} are local mutable
     * buffers owned by this instance.
     */
    private boolean mutable;

    /** Ranked term ids; {@code null} means no ranking has been produced. */
    private int[] rank2termId;

    /** Scores in rank order; {@code null} means score == frequency. */
    private double[] rankScores;

    /** Current population context counts, indexed by dense term id. */
    private int[] termContexts;

    /** Current population document counts, indexed by dense term id. */
    private int[] termDocs;

    /** Current population occurrence counts, indexed by dense term id. */
    private long[] termFreq;

    /** Number of token occurrences in the current population. */
    private long tokens;

    /**
     * Creates a term-population container for one text field.
     *
     * <p>
     * The initial population is the whole field. Count arrays alias
     * {@link TermStats}; they must not be modified until the instance has
     * switched to local buffers.
     * </p>
     *
     * @param termStats field-level statistics
     * @param lexicon    dense term lexicon aligned with {@code termStats}
     * @throws IllegalArgumentException if vocabulary sizes differ
     * @throws NullPointerException     if an argument is {@code null}
     */
    public TopTerms(final TermStats termStats, final TermLexicon lexicon)
    {
        this.termStats = Objects.requireNonNull(termStats, "termStats");
        this.lexicon = Objects.requireNonNull(lexicon, "lexicon");
        if (!lexicon.field().equals(termStats.field())) {
            throw new IllegalArgumentException(
                    "Field name mismatch: lexicon=" + lexicon.field()
                            + ", termStats=" + termStats.field());
        }
        if (lexicon.vocabSize() != termStats.vocabSize()) {
            throw new IllegalArgumentException(
                    "Vocabulary size mismatch: lexicon=" + lexicon.vocabSize()
                            + ", termStats=" + termStats.vocabSize());
        }
        this.field = lexicon.field();
        reset();
    }

    /**
     * Starts a local population and returns its writable count sink.
     *
     * <p>
     * The returned object owns the complete population lifecycle: callers write
     * occurrence, document, and context counts into its arrays, then call
     * {@link Population#complete(long, int, int)} once to publish the totals to
     * this {@code TopTerms} instance. This keeps count vectors and population
     * totals in one transaction.
     * </p>
     *
     * @return writable local population
     */
    public Population beginPopulation()
    {
        useLocal();
        return new Population();
    }

    /**
     * Returns the current population context count.
     *
     * <p>
     * A context is the counting unit chosen by the population collector. For a
     * normal field or document-subset population, one context is one document.
     * For snippet co-occurrence populations, one context is one merged snippet.
     * </p>
     *
     * @return context count
     */
    public int contexts()
    {
        return contexts;
    }

    /**
     * Returns the current population context count for one term.
     *
     * @param termId dense term id
     * @return number of population contexts containing the term
     */
    public int contexts(final int termId)
    {
        return termContexts[termId];
    }

    /**
     * Returns the current population document count.
     *
     * @return document count
     */
    public int docs()
    {
        return docs;
    }

    /**
     * Returns the current population document count for one term.
     *
     * @param termId dense term id
     * @return number of population documents containing the term
     */
    public int docs(final int termId)
    {
        return termDocs[termId];
    }
    
    /**
     * Returns the ranked entry at a zero-based position.
     * @param rank position in the ranking
     * @return entry backed by the current population
     * @throws IllegalStateException if no ranking exists
     */
    public TermEntry entry(final int rank)
    {
        return new TermEntry(rank, termId(rank));
    }

    /**
     * Excludes terms from subsequent rankings without changing the analytical
     * population.
     *
     * <p>
     * Calls are cumulative. For ids previously passed to {@link #include(int[])},
     * this call wins and removes them from the inclusion set. Null arrays, empty
     * arrays, duplicate ids, and ids outside the vocabulary are ignored.
     * </p>
     *
     * @param termIds dense term ids to exclude from rankings
     * @return this instance
     */
    public TopTerms exclude(final int[] termIds)
    {
        updateRankingSelection(termIds, rankingExclude, rankingInclude);
        return this;
    }

    /**
     * Returns immutable snapshots of terms excluded from the current analytical
     * population.
     *
     * @return population-excluded terms in first-exclusion order
     */
    public ExcludedTerms excludedTerms()
    {
        return excludedTerms;
    }

    /**
     * Returns the indexed field name covered by these term stats.
     *
     * @return field name, never null
     */
    public String field()
    {
        return field;
    }

    /**
     * Creates an independent ranking over this completed population.
     *
     * <p>Counts are shared read-only until either instance collects or edits a
     * population, at which point its count arrays detach. Do not retain or
     * modify writable population arrays after publishing the population.
     * Ranking preferences and the ranking itself are not inherited.</p>
     * @return an unranked view of the same population
     */
    public TopTerms forkPopulation()
    {
        final TopTerms fork = new TopTerms(termStats, lexicon);
        fork.termFreq = termFreq;
        fork.termDocs = termDocs;
        fork.termContexts = termContexts;
        fork.tokens = tokens;
        fork.docs = docs;
        fork.contexts = contexts;
        fork.corpus = corpus;
        fork.pivotCount = pivotCount;
        fork.excludedTerms = excludedTerms;
        mutable = false;
        return fork;
    }

    /**
     * Includes terms in subsequent rankings without changing the analytical
     * population.
     *
     * <p>
     * Included terms bypass ranking flag filters and consume places within the
     * requested top limit. Calls are cumulative. For ids previously passed to
     * {@link #exclude(int[])}, this call wins and removes them from the exclusion
     * set. Null arrays, empty arrays, duplicate ids, and ids outside the
     * vocabulary are ignored.
     * </p>
     *
     * @param termIds dense term ids to include in rankings
     * @return this instance
     */
    public TopTerms include(final int[] termIds)
    {
        updateRankingSelection(termIds, rankingInclude, rankingExclude);
        return this;
    }

    /**
     * Returns an iterator over the current ranking.
     *
     * @return iterator over ranked terms
     * @throws IllegalStateException if no ranking has been produced
     */
    @Override
    public Iterator<TermEntry> iterator()
    {
        if (rank2termId == null) {
            throw new IllegalStateException(
                    "No ranking: call rank(...), ranking(...), or setRanking(...) first");
        }
        return new TermIter();
    }

    /**
     * Returns the term lexicon aligned with this instance.
     *
     * @return field term lexicon
     */
    public TermLexicon lexicon()
    {
        return lexicon;
    }

    /**
     * Returns the pivot-event count published with the current population.
     *
     * @return pivot-event count, {@code 0} for the whole field or a document subset
     */
    public long pivotCount()
    {
        return pivotCount;
    }

    /**
     * Excludes terms from the current analytical population while preserving
     * immutable snapshots for display.
     *
     * <p>
     * For each previously unexcluded term, this method records its local
     * occurrence, document, and context counts together with its field-level
     * statistics. It then subtracts the term's local occurrences from
     * {@link #tokens()}, clears the three local per-term counts, and invalidates
     * any existing ranking. Population document and context totals are not
     * changed because excluding a vocabulary item does not remove contexts or
     * documents from the population.
     * </p>
     *
     * <p>
     * Repeated calls accumulate exclusions. Duplicate ids, including ids
     * excluded by an earlier call, are ignored. Snapshots preserve the order in
     * which terms are first excluded.
     * </p>
     *
     * @param termIds dense ids of terms to remove from the population;
     *                {@code null} and empty arrays leave it unchanged
     * @return all population-excluded term snapshots
     * @throws IllegalArgumentException if a term id is outside the vocabulary or
     *                                  the population token total is inconsistent
     */
    public ExcludedTerms populationExclude(final int[] termIds)
    {
        if (termIds == null || termIds.length == 0) {
            return excludedTerms;
        }
        ensureMutablePopulation();

        final BitSet alreadyExcluded = new BitSet(termStats.vocabSize());
        for (final ExcludedTerm term : excludedTerms) {
            alreadyExcluded.set(term.termId());
        }

        int additionCount = 0;
        for (final int termId : termIds) {
            checkTermId(termId, "termIds");
            if (!alreadyExcluded.get(termId)) {
                alreadyExcluded.set(termId);
                additionCount++;
            }
        }
        if (additionCount == 0) {
            return excludedTerms;
        }

        final ExcludedTerm[] snapshots = Arrays.copyOf(
            excludedTerms.entries,
            excludedTerms.size() + additionCount);
        alreadyExcluded.clear();
        for (final ExcludedTerm term : excludedTerms) {
            alreadyExcluded.set(term.termId());
        }

        int index = excludedTerms.size();
        long excludedTokenCount = 0L;
        for (final int termId : termIds) {
            if (alreadyExcluded.get(termId)) {
                continue;
            }
            alreadyExcluded.set(termId);
            final long frequency = termFreq[termId];
            snapshots[index++] = new ExcludedTerm(
                termId,
                lexicon.form(termId),
                frequency,
                termDocs[termId],
                termContexts[termId],
                termStats.termFreq(termId),
                termStats.termDocs(termId));
            excludedTokenCount += frequency;
        }

        if (excludedTokenCount > tokens) {
            throw new IllegalArgumentException(
                "excluded term occurrences=" + excludedTokenCount
                    + " exceed population tokens=" + tokens);
        }
        for (int snapshotIndex = excludedTerms.size(); snapshotIndex < snapshots.length; snapshotIndex++) {
            final int termId = snapshots[snapshotIndex].termId();
            termContexts[termId] = 0;
            termDocs[termId] = 0;
            termFreq[termId] = 0L;
        }
        tokens -= excludedTokenCount;
        excludedTerms = new ExcludedTerms(snapshots);
        clearRanking();
        return excludedTerms;
    }

    /**
     * Convenience: ranks the current population by raw occurrence count.
     *
     * <p>
     * Equivalent to {@code rank(new KeynessScorer.Count(), topK)}.
     * </p>
     *
     * @param topK maximum number of ranked terms to retain
     * @return this instance
     * @throws IllegalArgumentException if {@code topK < 1}
     */
    public TopTerms rank(final int topK)
    {
        return rank(new KeynessScorer.Tf(), topK);
    }

    /**
     * Ranks flag-matching terms by raw occurrence count.
     *
     * <p>
     * The flags restrict ranking candidates only. A term is eligible when it
     * carries at least one supplied flag. Population counts and token totals
     * remain unchanged. No flags, or {@link TermFlag#NULL}, select all terms.
     * </p>
     *
     * @param topK maximum number of ranked terms to retain
     * @param flags accepted term flags
     * @return this instance
     * @throws IllegalArgumentException if {@code topK < 1}
     */
    public TopTerms rank(final int topK, final TermFlag... flags)
    {
        return rank(new KeynessScorer.Tf(), topK, flags);
    }

    /**
     * Ranks the current population with a keyness scorer.
     *
     * <p>
     * The current population is the scorer focus. Its token total is passed
     * unchanged to the scorer; raw query events are descriptive metadata. By
     * default, the corpus is the immutable whole field. External collectors may publish metadata
     * through {@link Population#complete(long, int, int, TopTerms, long)}.
     * </p>
     *
     * @param scorer scorer used to rank terms
     * @param topK maximum number of ranked terms to retain
     * @return this instance
     * @throws IllegalArgumentException if {@code topK < 1}
     */
    public TopTerms rank(final KeynessScorer scorer, final int topK)
    {
        return rank(scorer, topK, TermFlag.NULL);
    }

    /**
     * Ranks flag-matching terms with a keyness scorer.
     *
     * <p>
     * The flags restrict ordinary ranking candidates only. Population counts,
     * corpus marginals, and the descriptive pivot-event count are unchanged. Stored
     * exclusions are omitted. The scorer receives the number of distinct terms
     * with positive frequency in the entire analytical population, independently
     * of ranking flags and inclusions. Stored inclusions bypass the flag filter,
     * consume places within {@code topK}, and displace the lowest-scoring ordinary
     * terms. No flags, or {@link TermFlag#NULL}, select all ordinary terms.
     * </p>
     *
     * @param scorer scorer used to rank terms; {@code null} means raw count
     * @param topK maximum number of ranked terms to retain
     * @param flags accepted term flags
     * @return this instance
     * @throws IllegalArgumentException if {@code topK < 1}
     */
    public TopTerms rank(
        KeynessScorer scorer,
        final int topK,
        final TermFlag... flags)
    {
        if (scorer == null) scorer = new KeynessScorer.Tf();

        final BitSet filter = rankingFilter(flags);
        checkTopK(topK);

        final int vocabSize = termStats.vocabSize();
        final long corpusTokens = corpus == null ? termStats.fieldTokens() : corpus.tokens;
        final int corpusDocs = corpus == null ? termStats.fieldDocs() : corpus.docs;
        final long[] corpusFreq = corpus == null ? termStats.termFreqRef() : corpus.termFreq;
        final int[] corpusDf = corpus == null ? termStats.termDocsRef() : corpus.termDocs;
        final double[] scoreVec = new double[vocabSize];
        final TopArray included = new TopArray(topK);

        int distinctTerms = 0;
        for (int termId = 1; termId < vocabSize; termId++) {
            if (termFreq[termId] > 0L) distinctTerms++;
        }

        scorer.corpus(corpusTokens, corpusDocs);
        scorer.focus(tokens, 0d);

        for (int termId = rankingInclude.nextSetBit(1);
                termId >= 0;
                termId = rankingInclude.nextSetBit(termId + 1)) {
            final double score = scorer.score(termFreq[termId], corpusFreq[termId], corpusDf[termId]);
            scoreVec[termId] = rankingScore(score);
            included.push(termId, scoreVec[termId]);
        }

        final int ordinaryLimit = topK - included.size();
        final TopArray ordinary = ordinaryLimit > 0
            ? new TopArray(ordinaryLimit)
            : null;

        if (ordinary != null) {
            for (int termId = firstCandidate(filter);
                    termId >= 0 && termId < vocabSize;
                    termId = nextCandidate(filter, termId)) {
                if (rankingExclude.get(termId) || rankingInclude.get(termId)) {
                    continue;
                }
                if (termFreq[termId] == 0L) {
                    continue;
                }

                final double score = scorer.score(termFreq[termId], corpusFreq[termId], corpusDf[termId]);
                if (Double.isNaN(score)) {
                    continue;
                }

                scoreVec[termId] = score;
                ordinary.push(termId, score);
            }
        }

        buildRanking(included, ordinary, scoreVec, null);
        return this;
    }

    /**
     * Ranks the current population by a caller-supplied score vector.
     *
     * <p>
     * This method does not change the current population. A fresh instance ranks
     * the whole field because {@link #reset()} is the constructor state.
     * </p>
     *
     * @param weights score vector indexed by dense term id
     * @param topK    maximum number of ranked terms to retain
     * @return this instance
     * @throws IllegalArgumentException if {@code weights.length != vocabSize()}
     *                                  or if {@code topK < 1}
     * @throws NullPointerException     if {@code weights == null}
     */
    public TopTerms ranking(final double[] weights, final int topK)
    {
        return ranking(weights, topK, TermFlag.NULL);
    }

    /**
     * Ranks flag-matching terms by a caller-supplied score vector.
     *
     * <p>
     * The flags restrict ordinary ranking candidates only. A term is eligible
     * when it carries at least one supplied flag. Stored exclusions are omitted.
     * Stored inclusions bypass the flag filter, consume places within
     * {@code topK}, and displace the lowest-scoring ordinary terms. If
     * inclusions alone exceed {@code topK}, only their highest-scoring terms are
     * retained. The supplied vector is not modified. No flags, or
     * {@link TermFlag#NULL}, select all ordinary terms.
     * </p>
     *
     * @param weights score vector indexed by dense term id
     * @param topK    maximum number of ranked terms to retain
     * @param flags   accepted term flags
     * @return this instance
     * @throws IllegalArgumentException if {@code weights.length != vocabSize()}
     *                                  or if {@code topK < 1}
     * @throws NullPointerException     if {@code weights == null}
     */
    public TopTerms ranking(
        final double[] weights,
        final int topK,
        final TermFlag... flags)
    {
        final double[] w = Objects.requireNonNull(weights, "weights");
        final BitSet filter = rankingFilter(flags);
        checkTopK(topK);
        checkVectorLength(w.length, "weights.length");

        final double[] scoreVec = normalizeIncludedScores(w);
        final TopArray included = new TopArray(topK);
        for (int termId = rankingInclude.nextSetBit(1);
                termId >= 0;
                termId = rankingInclude.nextSetBit(termId + 1)) {
            included.push(termId, rankingScore(scoreVec[termId]));
        }

        final int ordinaryLimit = topK - included.size();
        final TopArray ordinary = ordinaryLimit > 0
            ? new TopArray(ordinaryLimit)
            : null;

        if (ordinary != null) {
            for (int termId = firstCandidate(filter);
                    termId >= 0 && termId < scoreVec.length;
                    termId = nextCandidate(filter, termId)) {
                if (rankingExclude.get(termId) || rankingInclude.get(termId)) {
                    continue;
                }
                final double score = scoreVec[termId];
                if (Double.isNaN(score) || score <= 0d) {
                    continue;
                }
                ordinary.push(termId, score);
            }
        }

        buildRanking(included, ordinary, scoreVec, null);
        return this;
    }

    /**
     * Resets this instance to the whole-field population and clears ranking.
     *
     * <p>
     * After reset, occurrence and document-count arrays alias
     * {@link TermStats}. They must not be modified. Methods that collect local
     * statistics switch back to local mutable buffers before writing. Stored
     * ranking inclusions and exclusions are retained.
     * </p>
     *
     * @return this instance
     */
    public TopTerms reset()
    {
        termFreq = termStats.termFreqRef();
        termDocs = termStats.termDocsRef();
        termContexts = termDocs;
        tokens = termStats.fieldTokens();
        docs = termStats.fieldDocs();
        contexts = docs;
        corpus = null;
        pivotCount = 0L;
        mutable = false;
        excludedTerms = ExcludedTerms.empty();
        clearRanking();
        return this;
    }

    /**
     * Scores one term of the current population, independently of any ranking.
     *
     * <p>
     * The scorer receives the same corpus marginals and focus tokens as in {@link #rank(KeynessScorer, int, TermFlag...)}. Ranking flags,
     * inclusions and exclusions are ignored; the current ranking is unchanged.
     * This allows scoring a term that a ranking excluded or did not retain.
     * </p>
     *
     * @param scorer scorer, re-initialized with this population by the call
     * @param termId dense term id
     * @return the score, or {@link Double#NaN} for a term absent from the
     *         population or an invalid table
     * @throws IllegalArgumentException if the term id is outside the vocabulary
     * @throws NullPointerException if {@code scorer} is {@code null}
     */
    public double score(final KeynessScorer scorer, final int termId)
    {
        Objects.requireNonNull(scorer, "scorer");
        checkTermId(termId, "termId");
        final long corpusTokens = corpus == null ? termStats.fieldTokens() : corpus.tokens;
        final int corpusDocs = corpus == null ? termStats.fieldDocs() : corpus.docs;
        final long corpusFreq = corpus == null ? termStats.termFreq(termId) : corpus.termFreq[termId];
        final int corpusDf = corpus == null ? termStats.termDocs(termId) : corpus.termDocs[termId];
        scorer.corpus(corpusTokens, corpusDocs);
        scorer.focus(tokens, 0d);
        return scorer.score(termFreq[termId], corpusFreq, corpusDf);
    }

    /**
     * Selects a document subset as the current population, collecting occurrence
     * and document counts from the index.
     *
     * <p>
     * This method prepares a local population but does not produce a ranking.
     * Call {@link #rank(KeynessScorer, int)} or another ranking method afterwards.
     * Sparse subsets use postings skipping; dense subsets retain scalar iteration.
     * </p>
     *
     * @param reader reader snapshot matching this instance
     * @param docs   global document-id bitset defining the local population
     * @return this instance
     * @throws IOException              if postings traversal fails
     * @throws IllegalArgumentException if {@code docs} is shorter than
     *                                  {@code reader.maxDoc()}
     * @throws IllegalStateException    if the field has no terms or lacks frequencies
     * @throws NullPointerException     if an argument is {@code null}
     */
    public TopTerms select(final IndexReader reader, final FixedBitSet docs) throws IOException
    {
        final IndexReader r = Objects.requireNonNull(reader, "reader");
        final FixedBitSet bits = Objects.requireNonNull(docs, "docs");
        checkDocIdSetLength(r, bits, "docs");

        final Terms terms = requireTerms(r);
        useLocal();
        final int selected = bits.cardinality();
        if (selected == 0) return this;
        final boolean sparse = selected <= r.maxDoc() / 2;

        final TermsEnum tenum = terms.iterator();
        PostingsEnum postings = null;
        int termId = 1;
        long tokenCount = 0L;

        while (tenum.next() != null) {
            postings = tenum.postings(postings, PostingsEnum.FREQS);

            int docId = postings.nextDoc();
            while (docId != DocIdSetIterator.NO_MORE_DOCS) {
                if (!bits.get(docId)) {
                    if (sparse) {
                        final int accepted = bits.nextSetBit(docId);
                        if (accepted == DocIdSetIterator.NO_MORE_DOCS || accepted >= r.maxDoc()) break;
                        docId = postings.advance(accepted);
                    }
                    else {
                        docId = postings.nextDoc();
                    }
                    continue;
                }
                final int freq = postings.freq();
                termFreq[termId] += freq;
                termDocs[termId]++;
                termContexts[termId]++;
                tokenCount += freq;
                docId = postings.nextDoc();
            }

            termId++;
        }

        tokens = tokenCount;
        this.docs = selected;
        this.contexts = this.docs;
        return this;
    }

    /**
     * Installs an authoritative ranking without sorting or selecting again.
     * The caller has already enforced all candidate restrictions. Identifiers
     * must be unique; optional score and highlight arrays are in rank order.
     * Negative, zero and nonmonotone scores are valid.
     * @param ids ordered distinct term ids
     * @param values scores in rank order, or null for frequency scores
     * @param marks highlight strings in rank order, or null
     * @return this instance
     * @throws IllegalArgumentException if ids or array lengths are invalid
     */
    public TopTerms setOrderedRanking(final int[] ids, final double[] values, final String[] marks)
    {
        Objects.requireNonNull(ids, "ids");
        if ((values != null && values.length != ids.length)
                || (marks != null && marks.length != ids.length)) {
            throw new IllegalArgumentException("Rank arrays have different lengths");
        }
        final BitSet seen = new BitSet(termStats.vocabSize());
        for (final int id : ids) {
            checkTermId(id, "rank id");
            if (seen.get(id)) throw new IllegalArgumentException("Duplicate ranked term: " + id);
            seen.set(id);
        }
        rank2termId = ids.clone();
        rankScores = values == null ? null : values.clone();
        hilites = marks == null ? null : marks.clone();
        return this;
    }

    /**
     * Sets a ranking produced by an external component.
     *
     * <p>
     * The population is not changed. With no mandatory inclusions, the supplied
     * order is preserved, after removing duplicates and stored exclusions.
     * Mandatory inclusions may require rebuilding the constrained ranking.
     * {@link TermEntry#freq()} continues to report population counts.
     * </p>
     *
     * @param rank2termId ranked dense term ids
     * @param scores      score vector indexed by dense term id, or {@code null}
     * @param hilites     optional per-rank highlight strings, or {@code null}
     * @return this instance
     * @throws IllegalArgumentException if arrays are not aligned with this field
     * @throws NullPointerException     if {@code rank2termId == null}
     */
    public TopTerms setRanking(
        final int[] rank2termId,
        final double[] scores,
        final String[] hilites)
    {
        return setRanking(rank2termId, scores, hilites, TermFlag.NULL);
    }

    /**
     * Sets a flag-filtered ranking produced by an external component.
     *
     * <p>
     * Every ordinary source term must carry at least one supplied flag. Stored
     * exclusions are omitted. Stored inclusions bypass the flag filter, may be
     * inserted even when they are absent from the source ranking, and consume
     * places within the source ranking length. No flags, or
     * {@link TermFlag#NULL}, accept all ordinary source terms.
     * </p>
     *
     * @param rank2termId ranked dense term ids
     * @param scores      score vector indexed by dense term id, or {@code null}
     * @param hilites     optional per-rank highlight strings, or {@code null}
     * @param flags       accepted term flags
     * @return this instance
     * @throws IllegalArgumentException if arrays are not aligned with this field
     *                                  or a ranked term carries none of the flags
     * @throws NullPointerException     if {@code rank2termId == null}
     */
    public TopTerms setRanking(
        final int[] rank2termId,
        final double[] scores,
        final String[] hilites,
        final TermFlag... flags)
    {
        final int[] ranks = Objects.requireNonNull(rank2termId, "rank2termId");
        final BitSet filter = rankingFilter(flags);
        checkRankIds(ranks, filter);

        if (scores != null) {
            checkVectorLength(scores.length, "scores.length");
        }
        if (hilites != null && hilites.length != ranks.length) {
            throw new IllegalArgumentException(
                    "hilites.length=" + hilites.length
                            + ", expected " + ranks.length);
        }
        if (ranks.length == 0 || rankingInclude.isEmpty()) {
            final int[] ordered = new int[ranks.length];
            final double[] values = scores == null ? null : new double[ranks.length];
            final String[] marks = hilites == null ? null : new String[ranks.length];
            final BitSet seen = new BitSet(termStats.vocabSize());
            int count = 0;
            for (int i = 0; i < ranks.length; i++) {
                final int id = ranks[i];
                if (seen.get(id) || rankingExclude.get(id)) continue;
                seen.set(id);
                ordered[count] = id;
                if (values != null) values[count] = scores[id];
                if (marks != null) marks[count] = hilites[i];
                count++;
            }
            return setOrderedRanking(Arrays.copyOf(ordered, count),
                values == null ? null : Arrays.copyOf(values, count),
                marks == null ? null : Arrays.copyOf(marks, count));
        }

        final double[] scoreVec = normalizeIncludedScores(scores);
        final TopArray included = new TopArray(ranks.length);
        for (int termId = rankingInclude.nextSetBit(1);
                termId >= 0;
                termId = rankingInclude.nextSetBit(termId + 1)) {
            included.push(termId, rankingScore(score(termId, scoreVec)));
        }

        final int ordinaryLimit = ranks.length - included.size();
        final TopArray ordinary = ordinaryLimit > 0
            ? new TopArray(ordinaryLimit)
            : null;

        if (ordinary != null) {
            final BitSet seen = new BitSet(termStats.vocabSize());
            for (final int termId : ranks) {
                if (seen.get(termId)
                        || rankingExclude.get(termId)
                        || rankingInclude.get(termId)) {
                    continue;
                }
                seen.set(termId);
                ordinary.push(termId, rankingScore(score(termId, scoreVec)));
            }
        }

        buildRanking(included, ordinary, scoreVec, null);
        this.hilites = remapHilites(ranks, hilites);
        return this;
    }



    /**
     * Sets current population totals after an external collector has written
     * into this instance's local buffers.
     *
     * @param tokens current population token count
     * @param docs current population document count
     * @param contexts current population context count
     * @throws IllegalArgumentException if a value is negative
     */
    private void setTotals(
        final long tokens,
        final int docs,
        final int contexts
    ) {
        if (tokens < 0L) {
            throw new IllegalArgumentException("tokens must be >= 0");
        }
        if (docs < 0) {
            throw new IllegalArgumentException("docs must be >= 0");
        }
        if (contexts < 0) {
            throw new IllegalArgumentException("contexts must be >= 0");
        }
        this.tokens = tokens;
        this.docs = docs;
        this.contexts = contexts;
    }

    /**
     * Returns the number of ranked terms.
     *
     * @return ranked term count, or {@code 0} before ranking
     */
    public int size()
    {
        return rank2termId == null ? 0 : rank2termId.length;
    }

    /**
     * Returns the current population context-count vector.
     *
     * <p>
     * The returned array is aliased, not copied.
     * </p>
     *
     * @return context-count vector indexed by dense term id
     */
    public int[] termContextsRef()
    {
        return termContexts;
    }

    /**
     * Returns the current population document-count vector.
     *
     * <p>
     * The returned array is aliased, not copied.
     * </p>
     *
     * @return document-count vector indexed by dense term id
     */
    public int[] termDocsRef()
    {
        return termDocs;
    }

    /**
     * Returns the current population occurrence count for one term.
     *
     * @param termId dense term id
     * @return occurrence count
     */
    public long termFreq(final int termId)
    {
        return termFreq[termId];
    }

    /**
     * Replaces the current population occurrence-count vector.
     *
     * <p>
     * The supplied array is aliased, not copied.
     * </p>
     *
     * @param termFreq occurrence-count vector indexed by dense term id
     * @return this instance
     * @throws IllegalArgumentException if the vector length differs from the vocabulary size
     * @throws NullPointerException if {@code termFreq} is {@code null}
     */
    public TopTerms termFreq(final long[] termFreq)
    {
        final long[] frequencies = Objects.requireNonNull(termFreq, "termFreq");
        checkVectorLength(frequencies.length, "termFreq.length");
        this.termFreq = frequencies;
        mutable = false;
        clearRanking();
        return this;
    }

    /**
     * Returns the current population occurrence-count vector.
     *
     * <p>
     * The returned array is aliased, not copied.
     * </p>
     *
     * @return occurrence-count vector indexed by dense term id
     */
    public long[] termFreqRef()
    {
        return termFreq;
    }

    /**
     * Returns the term identifier at a zero-based rank.
     * @param rank position in the ranking
     * @return dense term id
     * @throws IllegalStateException if no ranking exists
     */
    public int termId(final int rank)
    {
        if (rank2termId == null) throw new IllegalStateException("No ranking");
        return rank2termId[rank];
    }

    /**
     * Returns the field-level statistics this instance is bound to.
     *
     * @return field-level statistics
     */
    public TermStats termStats()
    {
        return termStats;
    }

    /**
     * Returns the current population token count.
     *
     * @return token count
     */
    public long tokens()
    {
        return tokens;
    }

    /**
     * Builds a ranking from mandatory and ordinary retained lists.
     *
     * @param included mandatory retained terms
     * @param ordinary ordinary retained terms, or {@code null}
     * @param scores score vector indexed by dense term id, or {@code null}
     * @param hilites optional per-rank highlight strings, or {@code null}
     */
    private void buildRanking(
        final TopArray included,
        final TopArray ordinary,
        final double[] scores,
        final String[] hilites)
    {
        final int ordinarySize = ordinary == null ? 0 : ordinary.size();
        final int size = included.size() + ordinarySize;
        if (size == 0) {
            rank2termId = new int[0];
            this.rankScores = scores == null ? null : new double[0];
            this.hilites = hilites;
            return;
        }

        final TopArray top = new TopArray(size);
        for (int rank = 0; rank < included.size(); rank++) {
            final int termId = included.id(rank);
            top.push(termId, rankingScore(score(termId, scores)));
        }
        for (int rank = 0; rank < ordinarySize; rank++) {
            final int termId = ordinary.id(rank);
            top.push(termId, rankingScore(score(termId, scores)));
        }
        buildRanking(top, scores, hilites);
    }

    /**
     * Builds a ranking from one retained top list.
     *
     * @param top retained top list
     * @param scores score vector indexed by dense term id, or {@code null}
     * @param hilites optional per-rank highlight strings, or {@code null}
     */
    private void buildRanking(
        final TopArray top,
        final double[] scores,
        final String[] hilites)
    {
        final int size = top.size();
        final int[] ranks = new int[size];

        for (int rank = 0; rank < size; rank++) {
            ranks[rank] = top.id(rank);
        }

        this.rank2termId = ranks;
        this.rankScores = scores == null ? null : new double[size];
        if (rankScores != null) {
            for (int rank = 0; rank < size; rank++) rankScores[rank] = scores[ranks[rank]];
        }
        this.hilites = hilites;
    }

    /**
     * Checks that a document-id bitset can address reader document ids.
     *
     * @param reader reader snapshot
     * @param bits   document-id bitset
     * @param name   parameter name for error messages
     * @throws IllegalArgumentException if the bitset is shorter than reader maxDoc
     */
    private static void checkDocIdSetLength(
        final IndexReader reader,
        final FixedBitSet bits,
        final String name)
    {
        if (bits.length() < reader.maxDoc()) {
            throw new IllegalArgumentException(
                    name + ".length()=" + bits.length()
                            + " < reader.maxDoc()=" + reader.maxDoc());
        }
    }

    /**
     * Checks ranked term ids.
     *
     * @param rank2termId ranked dense term ids
     * @throws IllegalArgumentException if a term id is outside the vocabulary
     */
    private void checkRankIds(final int[] rank2termId, final BitSet filter)
    {
        for (int rank = 0; rank < rank2termId.length; rank++) {
            final int termId = rank2termId[rank];
            final String name = "rank2termId[" + rank + "]";
            checkTermId(termId, name);
            if (filter != null
                    && !filter.get(termId)
                    && !rankingInclude.get(termId)) {
                throw new IllegalArgumentException(
                    name + "=" + termId + " is excluded by the ranking flags");
            }
        }
    }

    /**
     * Checks one dense term id.
     *
     * @param termId dense term id
     * @param name parameter name for error messages
     * @throws IllegalArgumentException if the term id is outside the vocabulary
     */
    private void checkTermId(final int termId, final String name)
    {
        final int vocabSize = termStats.vocabSize();
        if (termId <= 0 || termId >= vocabSize) {
            throw new IllegalArgumentException(
                name + "=" + termId + ", expected 1.." + (vocabSize - 1));
        }
    }

    /**
     * Checks that an explicit active corpus is aligned with this instance.
     *
     * @param corpus active corpus population
     * @throws IllegalArgumentException if field, vocabulary size, or backing term statistics differ
     */
    private void checkCorpus(final TopTerms corpus)
    {
        if (!field.equals(corpus.field)) {
            throw new IllegalArgumentException(
                "Corpus field mismatch: focus=" + field + ", corpus=" + corpus.field);
        }
        if (termStats.vocabSize() != corpus.termStats.vocabSize()) {
            throw new IllegalArgumentException(
                "Corpus vocabulary mismatch: focus=" + termStats.vocabSize()
                    + ", corpus=" + corpus.termStats.vocabSize());
        }
        if (termStats != corpus.termStats) {
            throw new IllegalArgumentException(
                "Corpus must share the same TermStats instance as the focus");
        }
    }

    /**
     * Checks a top-list capacity.
     *
     * @param topK maximum retained term count
     * @throws IllegalArgumentException if {@code topK < 1}
     */
    private static void checkTopK(final int topK)
    {
        if (topK < 1) {
            throw new IllegalArgumentException("topK must be >= 1");
        }
    }

    /**
     * Checks a vector length against the vocabulary size.
     *
     * @param length actual length
     * @param name   label for error messages
     * @throws IllegalArgumentException if the length does not match
     */
    private void checkVectorLength(final int length, final String name)
    {
        final int vocabSize = termStats.vocabSize();
        if (length != vocabSize) {
            throw new IllegalArgumentException(
                    name + "=" + length + ", expected " + vocabSize);
        }
    }

    /**
     * Clears the ranked projection without changing the current population.
     */
    private void clearRanking()
    {
        rank2termId = null;
        rankScores = null;
        hilites = null;
    }

    /**
     * Returns the first term id eligible for a ranking.
     *
     * @param filter eligible term ids, or {@code null} for all terms
     * @return first eligible term id, or {@code -1} when the filter is empty
     */
    private static int firstCandidate(final BitSet filter)
    {
        return filter == null ? 1 : filter.nextSetBit(1);
    }

    /**
     * Returns the next term id eligible for a ranking.
     *
     * @param filter eligible term ids, or {@code null} for all terms
     * @param termId current term id
     * @return next eligible term id, or {@code -1} when none remains
     */
    private static int nextCandidate(final BitSet filter, final int termId)
    {
        return filter == null ? termId + 1 : filter.nextSetBit(termId + 1);
    }

    /**
     * Resolves optional term flags to a private union ranking filter.
     *
     * @param flags accepted term flags
     * @return eligible term ids, or {@code null} for all terms
     */
    private BitSet rankingFilter(final TermFlag... flags)
    {
        if (flags == null || flags.length == 0) {
            return null;
        }

        final BitSet filter = new BitSet(termStats.vocabSize());
        boolean hasFlag = false;
        for (final TermFlag flag : flags) {
            if (flag == null) {
                continue;
            }
            if (flag == TermFlag.NULL) {
                return null;
            }
            filter.or(lexicon.bits(flag));
            hasFlag = true;
        }
        return hasFlag ? filter : null;
    }

    /**
     * Returns field terms or fails with a uniform message.
     *
     * @param reader reader snapshot
     * @return field terms
     * @throws IOException           if Lucene term metadata access fails
     * @throws IllegalStateException if the field has no terms or lacks frequencies
     */
    private Terms requireTerms(final IndexReader reader) throws IOException
    {
        final String field = termStats.field();
        final Terms terms = MultiTerms.getTerms(reader, field);

        if (terms == null) {
            throw new IllegalStateException("Field '" + field + "' has no terms");
        }
        if (!terms.hasFreqs()) {
            throw new IllegalStateException(
                    "Field '" + field + "' was not indexed with term frequencies");
        }

        return terms;
    }

    /**
     * Detaches the current population vectors from immutable field statistics
     * without clearing their values.
     */
    private void ensureMutablePopulation()
    {
        if (mutable) {
            return;
        }
        termFreq = termFreq.clone();
        termDocs = termDocs.clone();
        termContexts = termContexts.clone();
        mutable = true;
    }

    /**
     * Normalizes NaN scores for mandatory included terms without modifying the
     * caller's vector.
     *
     * @param source source score vector, or {@code null}
     * @return the source vector, a normalized clone, or {@code null}
     */
    private double[] normalizeIncludedScores(final double[] source)
    {
        if (source == null) {
            return null;
        }
        double[] normalized = source;
        for (int termId = rankingInclude.nextSetBit(1);
                termId >= 0;
                termId = rankingInclude.nextSetBit(termId + 1)) {
            if (!Double.isNaN(source[termId])) {
                continue;
            }
            if (normalized == source) {
                normalized = source.clone();
            }
            normalized[termId] = Double.NEGATIVE_INFINITY;
        }
        return normalized;
    }

    /**
     * Restores source highlights for terms retained in the constrained ranking.
     *
     * @param sourceRanks source ranked term ids
     * @param sourceHilites source highlights, or {@code null}
     * @return highlights aligned with the current ranking, or {@code null}
     */
    private String[] remapHilites(
        final int[] sourceRanks,
        final String[] sourceHilites)
    {
        if (sourceHilites == null) {
            return null;
        }
        final String[] remapped = new String[rank2termId.length];
        for (int rank = 0; rank < rank2termId.length; rank++) {
            final int termId = rank2termId[rank];
            for (int sourceRank = 0; sourceRank < sourceRanks.length; sourceRank++) {
                if (sourceRanks[sourceRank] == termId) {
                    remapped[rank] = sourceHilites[sourceRank];
                    break;
                }
            }
        }
        return remapped;
    }

    /**
     * Returns one term's stored score, falling back to current frequency.
     *
     * @param termId dense term id
     * @param scoreVec score vector, or {@code null}
     * @return stored score or current population frequency
     */
    private double score(final int termId, final double[] scoreVec)
    {
        return scoreVec == null ? (double) termFreq[termId] : scoreVec[termId];
    }

    /**
     * Converts an unrankable mandatory score into the lowest sortable value.
     *
     * @param score original score
     * @return original score, or negative infinity for NaN
     */
    private static double rankingScore(final double score)
    {
        return Double.isNaN(score) ? Double.NEGATIVE_INFINITY : score;
    }

    /**
     * Updates persistent ranking selection, with the latest call winning.
     *
     * @param termIds optional dense term ids
     * @param selected destination selection
     * @param opposite opposite selection to clear
     */
    private void updateRankingSelection(
        final int[] termIds,
        final BitSet selected,
        final BitSet opposite)
    {
        if (termIds == null || termIds.length == 0) {
            return;
        }
        final int vocabSize = termStats.vocabSize();
        boolean changed = false;
        for (final int termId : termIds) {
            if (termId <= 0 || termId >= vocabSize) {
                continue;
            }
            if (!selected.get(termId) || opposite.get(termId)) {
                changed = true;
            }
            selected.set(termId);
            opposite.clear(termId);
        }
        if (changed) {
            clearRanking();
        }
    }

    /**
     * Switches this instance to local mutable buffers and clears them.
     */
    private void useLocal()
    {
        final int vocabSize = termStats.vocabSize();

        if (!mutable) {
            termFreq = new long[vocabSize];
            termDocs = new int[vocabSize];
            termContexts = new int[vocabSize];
            mutable = true;
        } else {
            Arrays.fill(termFreq, 0L);
            Arrays.fill(termDocs, 0);
            Arrays.fill(termContexts, 0);
        }

        tokens = 0L;
        docs = 0;
        contexts = 0;
        corpus = null;
        pivotCount = 0L;
        excludedTerms = ExcludedTerms.empty();
        clearRanking();
    }

    /**
     * Immutable snapshot of one term removed from the analytical population.
     *
     * @param termId dense term id
     * @param form display term
     * @param freq local occurrence count before exclusion
     * @param docs local count of documents containing the term before exclusion
     * @param contexts local count of contexts containing the term before exclusion
     * @param fieldFreq full-field occurrence count
     * @param fieldDocs full-field document count
     */
    public record ExcludedTerm(
        int termId,
        String form,
        long freq,
        int docs,
        int contexts,
        long fieldFreq,
        int fieldDocs
    ) {
    }

    /**
     * Immutable ordered collection of terms excluded from one analytical
     * population.
     *
     * <p>
     * Entries preserve first-exclusion order. The collection is replaced when a
     * new population starts through {@link #beginPopulation()}, {@link #reset()}, or
     * {@link #select(IndexReader, FixedBitSet)}.
     * </p>
     */
    public static final class ExcludedTerms implements Iterable<ExcludedTerm>
    {
        /** Shared empty collection. */
        private static final ExcludedTerms EMPTY = new ExcludedTerms(new ExcludedTerm[0]);

        /** Snapshots in first-exclusion order. */
        private final ExcludedTerm[] entries;

        /**
         * Creates an immutable collection from snapshots.
         *
         * @param entries snapshots in display order
         */
        private ExcludedTerms(final ExcludedTerm[] entries)
        {
            this.entries = entries.clone();
        }

        /**
         * Returns the shared empty collection.
         *
         * @return empty excluded-term collection
         */
        private static ExcludedTerms empty()
        {
            return EMPTY;
        }

        /**
         * Finds an excluded term by dense term id.
         *
         * @param termId dense term id
         * @return matching snapshot, or {@code null} when the term is not excluded
         */
        public ExcludedTerm find(final int termId)
        {
            for (final ExcludedTerm entry : entries) {
                if (entry.termId() == termId) {
                    return entry;
                }
            }
            return null;
        }

        /**
         * Reports whether the collection is empty.
         *
         * @return {@code true} when no term is excluded
         */
        public boolean isEmpty()
        {
            return entries.length == 0;
        }

        /**
         * Returns an iterator in first-exclusion order.
         *
         * @return snapshot iterator
         */
        @Override
        public Iterator<ExcludedTerm> iterator()
        {
            return Arrays.asList(entries).iterator();
        }

        /**
         * Returns the number of excluded terms.
         *
         * @return excluded-term count
         */
        public int size()
        {
            return entries.length;
        }
    }

    /**
     * Writable local population with an explicit completion step.
     *
     * <p>
     * Instances are created only by {@link #beginPopulation()}. Count arrays are
     * live aliases owned by the enclosing {@code TopTerms}. A population may be
     * completed exactly once.
     * </p>
     */
    public final class Population
    {
        /** Whether totals have already been published. */
        private boolean completed;

        /** Creates a population bound to the enclosing count arrays. */
        private Population()
        {
        }

        /**
         * Publishes population totals with the whole field as scoring corpus and
         * no raw query events.
         *
         * @param tokens population token count
         * @param docs population document count
         * @param contexts population context count
         * @throws IllegalArgumentException if a value is negative
         * @throws IllegalStateException if this population was already completed
         */
        public void complete(
            final long tokens,
            final int docs,
            final int contexts
        ) {
            complete(tokens, docs, contexts, null, 0L);
        }

        /**
         * Publishes population totals and scoring metadata to the enclosing
         * {@code TopTerms}.
         *
         * <p>
         * A null {@code corpus} means the immutable whole field. The
         * {@code pivotCount} is a generic caller-defined event count; this class
         * does not assume that the event is a term, span, snippet, or document.
         * It is not added to the focus token total during scoring.
         * </p>
         *
         * @param tokens population token count
         * @param docs population document count
         * @param contexts population context count
         * @param corpus active corpus population, or {@code null} for the whole field
         * @param pivotCount pivot-event count in the active corpus
         * @throws IllegalArgumentException if a value is negative or the corpus is
         *                                  not aligned with this instance
         * @throws IllegalStateException if this population was already completed
         */
        public void complete(
            final long tokens,
            final int docs,
            final int contexts,
            final TopTerms corpus,
            final long pivotCount
        ) {
            if (completed) {
                throw new IllegalStateException("population already completed");
            }
            if (pivotCount < 0L) {
                throw new IllegalArgumentException(
                    "pivotCount must be >= 0: " + pivotCount);
            }
            if (corpus != null) {
                TopTerms.this.checkCorpus(corpus);
            }

            TopTerms.this.setTotals(tokens, docs, contexts);
            TopTerms.this.corpus = corpus;
            TopTerms.this.pivotCount = pivotCount;
            completed = true;
        }

        /**
         * Returns the writable per-term context counts.
         *
         * @return context-count vector indexed by dense term id
         */
        public int[] termContexts()
        {
            return TopTerms.this.termContexts;
        }

        /**
         * Returns the writable per-term document counts.
         *
         * @return document-count vector indexed by dense term id
         */
        public int[] termDocs()
        {
            return TopTerms.this.termDocs;
        }

        /**
         * Returns the writable per-term occurrence counts.
         *
         * @return occurrence-count vector indexed by dense term id
         */
        public long[] termFreq()
        {
            return TopTerms.this.termFreq;
        }
    }

    /**
     * Read-only view of one ranked term.
     */
    public final class TermEntry
    {
        /** Rank in the current ranked list. */
        private final int rank;

        /** Dense term id. */
        private final int termId;

        /**
         * Creates one ranked term entry.
         *
         * @param rank zero-based rank
         * @param termId dense term id
         */
        TermEntry(final int rank, final int termId)
        {
            this.rank = rank;
            this.termId = termId;
        }

        /**
         * Returns the current population context count for this term.
         *
         * @return current count of contexts containing this term
         */
        public long contexts()
        {
            return termContexts[termId];
        }

        /**
         * Returns the current population document count for this term.
         *
         * @return current count of documents containing this term
         */
        public long docs()
        {
            return termDocs[termId];
        }

        /**
         * Returns the full-field document count for this term.
         *
         * @return global count of documents containing this term
         */
        public long fieldDocs()
        {
            return termStats.termDocs(termId);
        }

        /**
         * Returns the full-field occurrence count.
         *
         * @return full-field occurrence count
         */
        public long fieldFreq()
        {
            return termStats.termFreq(termId);
        }

        /**
         * Returns the display term.
         *
         * @return display term
         */
        public String form()
        {
            return lexicon.form(termId);
        }

        /**
         * Returns the current population occurrence count.
         *
         * @return current population occurrence count
         */
        public long freq()
        {
            return termFreq[termId];
        }

        /**
         * Returns optional highlight markup.
         *
         * @return highlight markup, or {@code null}
         */
        public String hilite()
        {
            return hilites == null ? null : hilites[rank];
        }

        /**
         * Returns the ranking score.
         *
         * <p>
         * If no rank score array is attached, the current population frequency is
         * used as score.
         * </p>
         *
         * @return ranking score
         */
        public double score()
        {
            return rankScores != null ? rankScores[rank] : (double) termFreq[termId];
        }

        /**
         * Returns the dense term id.
         *
         * @return dense term id
         */
        public int termId()
        {
            return termId;
        }

        /**
         * Returns a textual representation of this ranked term.
         *
         * @return display form, score, and occurrence count
         */
        @Override
        public String toString()
        {
            return form() + " (" + score() + " ; " + freq() + ")";
        }

    }

    /**
     * Iterator over the current ranking.
     */
    private final class TermIter implements Iterator<TermEntry>
    {
        /** Cursor in {@link TopTerms#rank2termId}. */
        private int cursor;

        /**
         * Reports whether another ranked term is available.
         *
         * @return {@code true} if another ranked term is available
         */
        @Override
        public boolean hasNext()
        {
            return cursor < rank2termId.length;
        }

        /**
         * Returns the next ranked term.
         *
         * @return next ranked term
         * @throws NoSuchElementException if no ranked term remains
         */
        @Override
        public TermEntry next()
        {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            final int rank = cursor++;
            return new TermEntry(rank, rank2termId[rank]);
        }
    }
}

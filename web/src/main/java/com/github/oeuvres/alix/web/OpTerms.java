package com.github.oeuvres.alix.web;

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

import org.apache.lucene.queries.spans.SpanQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.util.FixedBitSet;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import com.github.oeuvres.alix.lucene.LuceneIndex;
import com.github.oeuvres.alix.lucene.fluc.FlucNum;
import com.github.oeuvres.alix.lucene.fluc.FlucText;
import com.github.oeuvres.alix.lucene.query.LexicalQuery;
import com.github.oeuvres.alix.lucene.query.SpanQueryBuilder;
import com.github.oeuvres.alix.lucene.snippets.DocSnippets;
import com.github.oeuvres.alix.lucene.snippets.FocusPivots;
import com.github.oeuvres.alix.lucene.snippets.SpanWalker;
import com.github.oeuvres.alix.lucene.snippets.TopCoocSnippets;
import com.github.oeuvres.alix.lucene.terms.KeynessScorer;
import com.github.oeuvres.alix.lucene.terms.PartScorer;
import com.github.oeuvres.alix.lucene.terms.Partition;
import com.github.oeuvres.alix.lucene.terms.PartitionScorer;
import com.github.oeuvres.alix.lucene.terms.TermLexicon;
import com.github.oeuvres.alix.lucene.terms.TermLexicon.TermFlag;
import com.github.oeuvres.alix.lucene.terms.ThemeTerms;
import com.github.oeuvres.alix.lucene.terms.TopTerms;
import com.github.oeuvres.alix.lucene.terms.TopTerms.TermEntry;
import com.github.oeuvres.alix.lucene.util.BitsCollectorManager;
import com.github.oeuvres.alix.web.util.HttpPars;

import static com.github.oeuvres.alix.web.Pars.*;


/**
 * {@code /{index}/terms} — ranked term lists.
 *
 * <p>
 * Returns a JSON document with top-level {@code meta} and {@code data} keys.
 * On error, the document contains {@code errors} instead of (or alongside)
 * {@code data}.
 * </p>
 *
 * <h2>Parameters</h2>
 * <table>
 *   <tr><td>{@code field}</td><td>indexed field name; defaults to index content field</td></tr>
 *   <tr><td>{@code terms}</td><td>number of results; default 50, max 5000</td></tr>
 *   <tr><td>{@code tsort}</td><td>local keyness scorer for theme voting (default simpleridf); raw or bm25 with vote=none</td></tr>
 *   <tr><td>{@code vote}</td><td>theme aggregation: rrf (default) or none for legacy whole-field scoring</td></tr>
 *   <tr><td>{@code rrf}</td><td>nonnegative rank offset; defaults to index configuration</td></tr>
 *   <tr><td>{@code votes}</td><td>maximum keywords per document ballot; defaults to index configuration</td></tr>
 *   <tr><td>{@code specif}</td><td>local keyness specificity; default 0.5</td></tr>
 *   <tr><td>{@code simplek}</td><td>optional smoothing centre for Simple Maths scorers</td></tr>
 *   <tr><td>{@code idfexp}</td><td>BM25 IDF exponent; used with vote=none and tsort=bm25 in theme mode</td></tr>
 *   <tr><td>{@code q}</td><td>query terms for co-occurrence mode</td></tr>
 *   <tr><td>{@code focusrank}</td><td>common (default for multiple focuses: shared vocabulary of exclusive focuses) or rrf (union of ranked terms)</td></tr>
 * </table>
 *
 * <h2>Response</h2>
 * <pre>
 * {
 *   "meta": {
 *     "QTime": 42,
 *     "params": { "field": "text", "terms": 50, "vote": "rrf", "tsort": "simpleridf", "specif": 0.5 }
 *   },
 *   "data": [
 *     { "term": "enfant", "count": 8234, "score": 12.47 },
 *     …
 *   ]
 * }
 * </pre>
 */
public final class OpTerms extends Op
{

    /**
     * Collects and ranks the ordinary search snippets, partitioning by exact
     * focus membership only for a top-level union of two to four focuses.
     *
     * @param index Lucene index
     * @param pars request parameters
     * @param meta response metadata
     * @return cooccurrence terms, or null without a usable query
     * @throws IOException if index or rail access fails
     */
    protected static FocusPivots focusTerms(final LuceneIndex index, final HttpPars pars, final MetaUtil meta) throws IOException
    {
        return focusTerms(index, pars, meta, false);
    }

    /**
     * Collects and ranks query contexts using either ordinary search or
     * independent root-level focuses. Both interpretations share the same
     * context collection, filters, population statistics and ranking.
     * @param index Lucene index
     * @param pars request parameters
     * @param meta response metadata
     * @param independentFocuses whether to collect the union of all root-level
     *        focuses instead of ordinary positional search matches
     * @return cooccurrence terms, or null without a usable query
     * @throws IOException if index or rail access fails
     * @throws IllegalArgumentException if independent comparison exceeds the
     *         supported number of focuses
     */
    protected static FocusPivots focusTerms(final LuceneIndex index, final HttpPars pars,
            final MetaUtil meta, final boolean independentFocuses) throws IOException
    {
        final String q = pars.getString(Q, null);
        if (q == null || q.isBlank()) return null;
        final FlucText contentFluc = contentFluc(index, pars, meta);
        if (contentFluc == null) return null;
        return focusTerms(index, pars, meta, independentFocuses, contentFluc,
            lexicalQuery(contentFluc, pars, meta));
    }

    /**
     * Collects contexts from an already resolved query.
     * @param index Lucene index
     * @param pars request parameters
     * @param meta response metadata
     * @param independentFocuses whether root focuses are independent
     * @param contentFluc resolved text field
     * @param parsed resolved lexical query
     * @return ranked contexts, or null without a usable positional query
     * @throws IOException if index or rail access fails
     */
    private static FocusPivots focusTerms(final LuceneIndex index, final HttpPars pars,
            final MetaUtil meta, final boolean independentFocuses, final FlucText contentFluc,
            final LexicalQuery parsed) throws IOException
    {
        if (parsed == null) return null;
        final int slop = pars.getInt(SLOP, SLOP_RANGE, SLOP_DEFAULT, SLOP);
        final List<LexicalQuery.Node> focuses = independentFocuses
            ? SpanQueryBuilder.rootFocuses(parsed) : SpanQueryBuilder.focuses(parsed);
        if (independentFocuses && focuses.size() > FocusPivots.MAX_FOCUSES) {
            throw new IllegalArgumentException("at most " + FocusPivots.MAX_FOCUSES
                + " focuses are supported (" + focuses.size() + " requested)");
        }
        final SpanQuery span = independentFocuses
            ? SpanQueryBuilder.buildUnion(parsed) : spanQuery(parsed, pars, meta);
        if (span == null) return null;
        if (independentFocuses) meta.put("spanQuery", span.toString(parsed.field()));

        final int terms = pars.getInt(TERMS, TERMS_RANGE, TERMS_DEFAULT, TERMS);
        final int left = pars.getInt(LEFT, LEFT_RANGE, slop);
        final int right = pars.getInt(RIGHT, RIGHT_RANGE, slop);
        final TermLexicon contentLexicon = contentFluc.termLexicon();
        final String include = pars.getString("include", null);
        final int[] incIds = include == null ? null : contentLexicon.termIds(include.split(","));
        final String exclude = pars.getString("exclude", null);
        final int[] excIds = exclude == null ? null : contentLexicon.termIds(exclude.split(","));
        final TermFlag[] tflags = pars.getEnums(TFLAG, TermFlag.NULL);
        final KeynessScorer scorer = tsort(pars);

        final Query filterQuery = filterQuery(index, pars, meta);
        TopTerms corpus = null;
        FixedBitSet corpusDocs = null;
        if (filterQuery != null) {
            corpusDocs = index.searcher().search(
                filterQuery,
                new BitsCollectorManager(index.searcher())
            );
            corpus = contentFluc.topTerms().select(index.reader(), corpusDocs);
        }

        final List<String> labels = new ArrayList<>();
        int[][] focusIds = new int[0][];
        if (!focuses.isEmpty() && focuses.size() <= FocusPivots.MAX_FOCUSES) {
            focusIds = new int[focuses.size()][];
            for (int i = 0; i < focuses.size(); i++) {
                final LexicalQuery.Node focus = focuses.get(i);
                labels.add(focus.queryString());
                focusIds[i] = focus.termIds();
            }
        }
        final FocusPivots result = new FocusPivots(span, contentFluc.termStats(),
            contentLexicon, contentFluc.termRail(), corpus, left, right, labels, focusIds, parsed.termIds());
        final SpanWalker walker = new SpanWalker(index.searcher(), span,
            new DocSnippets(DocSnippets.Usage.POSITIONS, slop), filterQuery, corpusDocs);
        walker.walk(result);
        final boolean common = labels.size() >= 2 && "common".equals(pars.getString("focusrank", "common"));
        result.complete(scorer, terms, incIds, excIds, common, tflags);
        meta.put("freqScope", "contexts");
        meta.put("focusrank", common ? "common" : "rrf");
        meta.put("pivotCount", result.spanCount());
        return result;
    }

    /**
     * Ranks whole-field theme terms, filtered terms or span cooccurrences.
     * Used by the terms operation and by the query-free compass.
     *
     * @param index Lucene index
     * @param pars request parameters
     * @param meta response metadata
     * @return ranked terms, or null when the content field is unavailable
     * @throws IOException if index access fails
     */
    protected static TopTerms topTerms(final LuceneIndex index, final HttpPars pars, final MetaUtil meta) throws IOException
    {
        final FlucText contentFluc = contentFluc(index, pars, meta);
        if (contentFluc == null) return null;
        return topTerms(index, pars, meta, contentFluc, lexicalQuery(contentFluc, pars, meta));
    }

    /**
     * Ranks terms using an already resolved field and lexical query.
     * @param index Lucene index
     * @param pars request parameters
     * @param meta response metadata
     * @param contentFluc resolved text field
     * @param parsed resolved lexical query, or null
     * @return ranked terms
     * @throws IOException if index access fails
     */
    private static TopTerms topTerms(final LuceneIndex index, final HttpPars pars,
            final MetaUtil meta, final FlucText contentFluc, final LexicalQuery parsed) throws IOException
    {
        final int terms = pars.getInt(TERMS, TERMS_RANGE, TERMS_DEFAULT, TERMS);
        TermLexicon contentLexicon = contentFluc.termLexicon();
        TopTerms topTerms = contentFluc.topTerms();
        String include = pars.getString("include", null);
        int[] incIds = null;
        if (include != null) {
            String[] incs = include.split(",");
            incIds = contentLexicon.termIds(incs);
        }
        String exclude = pars.getString("exclude", null);
        if (exclude != null) {
            String[] excs = exclude.split(",");
            int[] termIds = contentLexicon.termIds(excs);
            if (termIds.length > 0) topTerms.exclude(termIds);
        }

        
        final TermFlag[] tflags = pars.getEnums(TFLAG, TermFlag.NULL);

        // Build a filter query from years and tags
        final Query filterQuery = filterQuery(index, pars, meta);
        final SpanQuery spanQuery = spanQuery(parsed, pars, meta);
        meta.put("freqScope", spanQuery != null ? "contexts" : filterQuery != null ? "documents" : "field");
        
        // no queries, theme terms
        if (filterQuery == null && spanQuery == null) {
            final String vote = pars.getString("vote", "rrf");
            final double[] weights;
            if ("none".equals(vote)) {
                final String tsort = pars.getString(TSORT, "bm25");
                final ThemeTerms theme = "raw".equals(tsort) ? new ThemeTerms.Raw()
                    : new ThemeTerms.BM25(pars.getDouble(IDFEXP, IDFEXP_DEFAULT, IDFEXP));
                weights = contentFluc.termStats().termWeights(index.reader(), theme);
                meta.put("themeScorer", "raw".equals(tsort) ? "raw" : "bm25");
                meta.put("vote", "none");
            }
            else {
                // Rank within the chosen vocabulary; never change CF, DF or lengths.
                final BitSet candidates = new BitSet(contentLexicon.vocabSize());
                boolean all = tflags.length == 0;
                for (final TermFlag flag : tflags) {
                    if (flag == TermFlag.NULL) { all = true; break; }
                    candidates.or(contentLexicon.bits(flag));
                }
                if (all) {
                    candidates.set(1, contentLexicon.vocabSize());
                    candidates.andNot(contentLexicon.bits(TermFlag.STOPWORD));
                }
                if (incIds != null) {
                    for (final int id : incIds) if (id > 0) candidates.set(id);
                }
                final String tsort = pars.getString(TSORT, "simpleridf");
                final KeynessScorer scorer;
                if ("simpleridf".equals(tsort) || "rrf".equals(tsort)) {
                    // The old tsort=rrf remains an alias for the default local scorer.
                    final double specif = pars.getDouble(SPECIF, SPECIF_RANGE, SPECIF_DEFAULT, SPECIF);
                    final double simplek = pars.getDouble(SIMPLEK, SIMPLEK_RANGE, Double.NaN);
                    scorer = new KeynessScorer.SimpleRidf(simplek).specif(specif);
                } else if ("bm25".equals(tsort)) {
                    // BM25Alpha is the local keyness variant; the original
                    // corpus BM25 sum remains available with vote=none.
                    final double specif = pars.getDouble(SPECIF, SPECIF_RANGE, SPECIF_DEFAULT, SPECIF);
                    scorer = new KeynessScorer.BM25Alpha(150, 0.75f).specif(specif);
                } else {
                    scorer = tsort(pars);
                }
                final int rrf = pars.getInt("rrf", new int[] {0, Integer.MAX_VALUE}, index.themeRrf());
                final int votes = pars.getInt("votes", new int[] {1, Math.max(5000, index.themeVotes())}, index.themeVotes());
                weights = ThemeTerms.rrf(index.reader(), contentFluc.termStats(), candidates,
                    scorer, rrf, votes);
                meta.put("themeScorer", scorer.code());
                meta.put("vote", "rrf");
            }
            topTerms.include(incIds);
            return topTerms.ranking(weights, terms, tflags);
        }
        // no coocs, doc filter query, contrastive terms from a part
        else if (spanQuery == null) {
            final KeynessScorer scorer = tsort(pars);
            final FlucNum fyears = index.flucNum(pars.getString(FYEAR, index.year()));
            final int[] bounds = yearBounds(fyears, pars);
            if (bounds != null && bounds[0] <= bounds[1]) {
                // Compare periods within the same non-chronological metadata selection.
                final Query metadataQuery = filterQuery(index, pars, meta, false);
                final FixedBitSet bits = metadataQuery == null ? null
                    : index.searcher().search(metadataQuery, new BitsCollectorManager(index.searcher()));
                final int[] docTokens = contentFluc.termStats().docTokens();
                boolean focus = false;
                boolean rest = false;
                for (int docId = 0; docId < docTokens.length; docId++) {
                    if (docTokens[docId] <= 0 || (bits != null && !bits.get(docId))
                            || !fyears.hasValue(docId)) continue;
                    final int year = fyears.docValue(docId);
                    if (year >= bounds[0] && year <= bounds[1]) focus = true;
                    else rest = true;
                    if (focus && rest) break;
                }
                // A chronological contrast requires text in both populations.
                if (focus && rest) {
                    final Partition partition = Partition.build(fyears, contentFluc,
                        bounds[0], bounds[1], bits);
                    return new PartitionScorer(partition, new PartScorer.LogLikelihoodTail())
                        .score(index.reader(), topTerms, terms);
                }
            }

            // Empty selections and selections without a comparison period use ordinary ranking.
            final FixedBitSet focusDocs = index.searcher().search(filterQuery,
                new BitsCollectorManager(index.searcher()));
            topTerms.select(index.reader(), focusDocs);
            if (topTerms.tokens() == 0L) return topTerms.rank(terms, tflags);
            return topTerms.rank(scorer, terms, tflags);
        }
        else {
            final KeynessScorer scorer = tsort(pars);
            meta.put("spanQuery", spanQuery.toString());
            // pivotsIds
            final int[] pivotIds = parsed.termIds();

            // A filtered co-occurrence focus must be scored against the same
            // filtered corpus. Null means the immutable whole field.
            TopTerms corpus = null;
            FixedBitSet corpusDocs = null;
            if (filterQuery != null) {
                corpusDocs = index.searcher().search(
                    filterQuery,
                    new BitsCollectorManager(index.searcher())
                );
                corpus = contentFluc.topTerms().select(index.reader(), corpusDocs);
            }

            // same as for the span query parser
            final int slop = pars.getInt(SLOP, SLOP_RANGE, SLOP_DEFAULT, SLOP);
            final int left = pars.getInt(LEFT, LEFT_RANGE, slop);
            final int right = pars.getInt(RIGHT, RIGHT_RANGE, slop);
            final SpanWalker walker = new SpanWalker(
                index.searcher(),
                spanQuery,
                new DocSnippets(DocSnippets.Usage.POSITIONS, slop),
                filterQuery,
                corpusDocs
            );
            
            final TopTerms.Population population = topTerms.beginPopulation();
            final TopCoocSnippets consumer = new TopCoocSnippets(
                contentFluc.termStats(),
                contentFluc.termRail(),
                left,
                right
            ).bindTo(population, corpus);
            walker.walk(consumer);
            consumer.complete(); // update TopTerms population
            topTerms.include(incIds);
            topTerms.exclude(pivotIds);
            meta.put("focusDocs", consumer.documentCount());
            meta.put("focusTokens", consumer.tokenCount());
            meta.put("focusSnippets", consumer.contextCount());
            meta.put("pivotCount", consumer.pivotCount());
            return topTerms.rank(scorer, terms, tflags);
        }
    }
    
    
    @Override
    protected void html(LuceneIndex index, HttpServletRequest request, HttpServletResponse response)
            throws IOException
    {
        final HttpPars pars = (HttpPars) request.getAttribute(ALIX_PARS);
        final MetaUtil meta = (MetaUtil) request.getAttribute(ALIX_META);
        final FocusPivots focusTerms = focusTerms(index, pars, meta);
        if (focusTerms != null) {
            TermsUtil.html(response.getWriter(), focusTerms);
            return;
        }
        TopTerms topTerms = topTerms(index, pars, meta);
        Writer writer = response.getWriter();
        if (topTerms != null) {
            writer.append("<table class=\"terms\">\n");
            int rank = 1;
            for (TermEntry term : topTerms) {
                writer.append("  <tr>\n")
                  .append("    <th class=\"no\">%d</th>\n".formatted(rank++))
                  .append("    <td class=\"term\">%s</td>\n".formatted(term.form()))
                  .append("    <td class=\"count\" align=\"right\">%d</td>\n".formatted(term.freq()))
                  .append("    <td class=\"docs\" align=\"right\">%d</td>\n".formatted(term.docs()))
                  .append("    <td class=\"score\" align=\"right\">%f</td>\n".formatted(term.score()))
                  .append("  </tr>\n");
            }
            writer.append("</table>\n");
        }
        else {
            writer.append(meta.toString());
        }
    }

    @Override
    protected void json(
        final LuceneIndex index,
        final HttpServletRequest request,
        final HttpServletResponse response
    ) throws IOException
    {
        final HttpPars pars = (HttpPars) request.getAttribute(ALIX_PARS);
        final MetaUtil meta = (MetaUtil) request.getAttribute(ALIX_META);
        final FlucText content = contentFluc(index, pars, meta);
        if (content == null) {
            TermsUtil.json(request, response, (TopTerms) null, null);
            return;
        }
        final LexicalQuery query = lexicalQuery(content, pars, meta);
        final FocusPivots focusTerms = focusTerms(index, pars, meta, false, content, query);
        if (focusTerms != null) {
            TermsUtil.json(request, response, focusTerms, query);
            return;
        }
        final TopTerms topTerms = topTerms(index, pars, meta, content, query);
        TermsUtil.json(request, response, topTerms, query);
    }
    
    @Override
    protected void txt(
        final LuceneIndex index,
        final HttpServletRequest request,
        final HttpServletResponse response
    ) throws IOException
    {
        final HttpPars pars = (HttpPars) request.getAttribute(ALIX_PARS);
        final MetaUtil meta = (MetaUtil) request.getAttribute(ALIX_META);
        final FocusPivots focusTerms = focusTerms(index, pars, meta);
        if (focusTerms != null) {
            TermsUtil.txt(request, response, focusTerms);
            return;
        }
        TopTerms topTerms = topTerms(index, pars, meta);
        TermsUtil.txt(request, response, topTerms);
    }
}

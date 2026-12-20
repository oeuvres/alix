package com.github.oeuvres.alix.web;

import static com.github.oeuvres.alix.common.Names.ALIX_BOOKID;
import static com.github.oeuvres.alix.common.Names.ALIX_ID;
import static com.github.oeuvres.alix.web.Pars.*;
import static com.github.oeuvres.alix.web.util.GsonUtil.array;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.apache.lucene.document.Document;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.MultiTerms;
import org.apache.lucene.index.PostingsEnum;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.index.Terms;
import org.apache.lucene.index.TermsEnum;
import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.util.BytesRefBuilder;
import org.apache.lucene.util.FixedBitSet;

import com.github.oeuvres.alix.lucene.LuceneIndex;
import com.github.oeuvres.alix.lucene.fluc.FlucNum;
import com.github.oeuvres.alix.lucene.fluc.FlucText;
import com.github.oeuvres.alix.lucene.query.LexicalQuery;
import com.github.oeuvres.alix.lucene.terms.TermStats;
import com.github.oeuvres.alix.lucene.util.BitsCollectorManager;
import com.github.oeuvres.alix.web.util.GsonUtil;
import com.github.oeuvres.alix.web.util.HttpPars;
import com.google.gson.stream.JsonWriter;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code /{index}/biblio.json}: a document-level bibliography with independent
 * lexical frequencies for each top-level query node, in query order.
 *
 * <p>As in {@link OpChronoterms}, each node represents the union of its
 * resolved indexed terms, without positional constraints. A document matches
 * if at least one series has occurrences. Without a query, all eligible
 * documents containing the selected text field are considered.</p>
 *
 * <p>Rows contain the stored document id, book id and configured bibliographic
 * label. Chapters are not aggregated. The default unbounded view returns
 * twenty documents, ordered by descending sum of series counts (natural
 * document order for ties or an empty query). When a date interval is
 * requested, the standard rows limit applies. The {@code rows} and
 * {@code from} parameters control the slice of this ordering; totals refer
 * to all matching documents, before pagination.</p>
 */
public final class OpBiblio extends Op
{
    /** Default page size before a date interval has been selected. */
    private static final int BIBLIO_ROWS_DEFAULT = 20;

    /**
     * Collects the independent lexical union frequencies per eligible document.
     * Each distinct term's postings are traversed once, even when it belongs
     * to several series. Within a series, lexical node term ids are distinct.
     *
     * @param reader frozen index reader
     * @param query resolved lexical query, or null
     * @param filter eligible live global document ids
     * @return frequencies indexed by series, then global docId
     * @throws IOException if reading postings fails
     * @throws IllegalArgumentException if the resolved field lacks frequencies
     *         or a resolved term is missing from the reader
     */
    private static long[][] collect(final IndexReader reader, final LexicalQuery query,
            final FixedBitSet filter) throws IOException
    {
        if (query == null) return new long[0][];
        final List<LexicalQuery.Node> nodes = query.root().children();
        final long[][] counts = new long[nodes.size()][reader.maxDoc()];
        final Map<Integer, List<Integer>> memberships = new TreeMap<>();
        for (int i = 0; i < nodes.size(); i++) {
            for (final int termId : nodes.get(i).termIds()) {
                memberships.computeIfAbsent(termId, id -> new ArrayList<>()).add(i);
            }
        }
        if (memberships.isEmpty()) return counts;

        final Terms terms = MultiTerms.getTerms(reader, query.field());
        if (terms == null || !terms.hasFreqs()) {
            throw new IllegalArgumentException("No indexed frequencies for field '" + query.field() + "'");
        }
        final TermsEnum iterator = terms.iterator();
        final BytesRefBuilder bytes = new BytesRefBuilder();
        PostingsEnum postings = null;
        for (final Map.Entry<Integer, List<Integer>> entry : memberships.entrySet()) {
            if (!iterator.seekExact(query.lexicon().formBytes(entry.getKey(), bytes))) {
                throw new IllegalArgumentException("Query term missing from reader: "
                        + query.lexicon().form(entry.getKey()));
            }
            postings = iterator.postings(postings, PostingsEnum.FREQS);
            for (int docId = postings.nextDoc(); docId != DocIdSetIterator.NO_MORE_DOCS;
                    docId = postings.nextDoc()) {
                if (!filter.get(docId)) continue;
                final int freq = postings.freq();
                for (final int seriesId : entry.getValue()) {
                    counts[seriesId][docId] += freq;
                }
            }
        }
        return counts;
    }

    /**
     * Collects the filtered bibliography, ranks matching documents and writes
     * the requested page with unpaginated series totals.
     *
     * @param index target index
     * @param request servlet request
     * @param response servlet response
     * @throws IOException if index access or response writing fails
     */
    @Override
    protected void json(final LuceneIndex index, final HttpServletRequest request,
            final HttpServletResponse response) throws IOException
    {
        final HttpPars pars = (HttpPars) request.getAttribute(ALIX_PARS);
        final MetaUtil meta = (MetaUtil) request.getAttribute(ALIX_META);
        final FlucText flucText = contentFluc(index, pars, meta);
        if (flucText == null) {
            AlixServlet.jsonError(request, response);
            return;
        }

        final String yearField = pars.getString(FYEAR, index.year());
        final FlucNum flucYear = index.flucNum(yearField);
        final boolean dated = pars.getInt(START, Integer.MIN_VALUE) != Integer.MIN_VALUE
                || pars.getInt(END, Integer.MAX_VALUE) != Integer.MAX_VALUE;
        if (dated && flucYear == null) {
            response.setStatus(404);
            meta.put("error", "field '" + yearField + "' not found or not a numeric field valid for chronology");
            AlixServlet.jsonError(request, response);
            return;
        }
        if (flucYear != null) meta.put("yearField", yearField);
        final int rows = pars.getInt(ROWS, ROWS_RANGE, dated ? ROWS_DEFAULT : BIBLIO_ROWS_DEFAULT);
        final int from = Math.max(0, pars.getInt(FROM, 0));
        final String docline = pars.getString(DOCLINE, index.docline());
        final LexicalQuery query = lexicalQuery(flucText, pars, meta);
        final TermStats stats = flucText.termStats();
        final IndexReader reader = index.reader();
        final Query filterQuery = filterQuery(index, pars, meta);
        final FixedBitSet filter = index.searcher().search(
                filterQuery == null ? MatchAllDocsQuery.INSTANCE : filterQuery,
                new BitsCollectorManager(index.searcher()));

        // yearBounds() can omit a range spanning the entire dated corpus.
        // An explicitly selected date interval must still exclude undated docs.
        if (dated) {
            for (int docId = 0; docId < reader.maxDoc(); docId++) {
                if (filter.get(docId) && !flucYear.hasValue(docId)) filter.clear(docId);
            }
        }

        final long[][] counts = collect(reader, query, filter);
        final long[] totals = new long[counts.length];
        final long[] weights = new long[reader.maxDoc()];
        final List<Integer> hits = new ArrayList<>();
        for (int docId = 0; docId < reader.maxDoc(); docId++) {
            if (!filter.get(docId)) continue;
            if (query == null) {
                if (stats.docWidth(docId) > 0) hits.add(docId);
                continue;
            }
            long weight = 0;
            for (int i = 0; i < counts.length; i++) {
                final long count = counts[i][docId];
                weight += count;
                totals[i] += count;
            }
            if (weight == 0) continue;
            weights[docId] = weight;
            hits.add(docId);
        }
        if (query != null) {
            hits.sort(Comparator.comparingLong((Integer docId) -> weights[docId])
                    .reversed().thenComparingInt(Integer::intValue));
        }

        final int start = Math.min(from, hits.size());
        final int end = start + Math.min(rows, hits.size() - start);
        final StoredFields stored = reader.storedFields();
        final Set<String> fields = new HashSet<>(Set.of(ALIX_ID, ALIX_BOOKID, "title", "booktitle", "byline"));
        if (docline != null) fields.add(docline);

        try (JsonWriter json = GsonUtil.GSON.newJsonWriter(response.getWriter()) ) {
            json.beginObject();
            json.name("meta").beginObject();
            meta.toJson(json, pars);
            json.endObject();
            json.name("data").beginObject();
            json.name("series");
            writeSeries(json, query);
            json.name("totalRows").value(hits.size());
            array(json.name("totals"), totals);
            json.name("from").value(start);
            json.name("next");
            if (end < hits.size()) json.value(end);
            else json.nullValue();
            json.name("rows").beginArray();
            for (int i = start; i < end; i++) {
                final int docId = hits.get(i);
                final Document doc = stored.document(docId, fields);
                json.beginObject();
                json.name("id").value(doc.get(ALIX_ID));
                json.name("byline").value(doc.get("byline"));
                json.name("year");
                if (flucYear != null && flucYear.hasValue(docId)) {
                    json.value(flucYear.docValue(docId));
                }
                else json.nullValue();
                json.name("bookid").value(doc.get(ALIX_BOOKID));
                json.name("booktitle").value(doc.get("booktitle"));
                json.name("title").value(doc.get("title"));
                json.name("docline").value(docline == null ? null : doc.get(docline));
                json.name("tokens").value(stats.docTokens(docId));
                json.name("counts").beginArray();
                for (final long[] series : counts) json.value(series[docId]);
                json.endArray();
                json.endObject();
            }
            json.endArray();
            json.endObject();
            json.endObject();
        }
    }

    /**
     * Writes lexical series descriptors in the same order and format as
     * the chronology, retaining unresolved labels with empty term arrays.
     *
     * @param json target JSON writer, positioned before the series value
     * @param query resolved lexical query, or null
     * @throws IOException if writing fails
     */
    private static void writeSeries(final JsonWriter json, final LexicalQuery query)
            throws IOException
    {
        json.beginArray();
        if (query != null) {
            for (final LexicalQuery.Node node : query.root().children()) {
                json.beginObject();
                json.name("label").value(node.label());
                json.name("terms").beginArray();
                for (final int termId : node.termIds()) {
                    json.value(query.lexicon().form(termId));
                }
                json.endArray();
                json.endObject();
            }
        }
        json.endArray();
    }
}

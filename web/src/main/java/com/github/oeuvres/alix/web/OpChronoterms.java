package com.github.oeuvres.alix.web;

import static com.github.oeuvres.alix.web.Pars.*;

import java.io.IOException;
import java.util.List;

import org.apache.lucene.search.Query;
import org.apache.lucene.util.FixedBitSet;

import com.github.oeuvres.alix.lucene.LuceneIndex;
import com.github.oeuvres.alix.lucene.fluc.FlucNum;
import com.github.oeuvres.alix.lucene.fluc.FlucText;
import com.github.oeuvres.alix.lucene.output.SeriesData;
import com.github.oeuvres.alix.lucene.query.LexicalQuery;
import com.github.oeuvres.alix.lucene.terms.HistoTerms;
import com.github.oeuvres.alix.lucene.terms.KeynessScorer;
import com.github.oeuvres.alix.lucene.util.BitsCollectorManager;
import com.github.oeuvres.alix.web.util.HttpPars;
import com.google.gson.stream.JsonWriter;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code /{index}/chronoterms.json}: lexical frequencies, matching document
 * counts and keyness scores distributed over an integer field (usually year).
 * Each top-level lexical query node produces a series; its descendant terms
 * are counted as a union, without positional constraints.
 *
 * <p>Type and tag filters define both the reference and matching populations.
 * Year bounds are intentionally ignored so the chronology covers the complete
 * numeric axis. The client can calculate relative frequencies directly from
 * the returned integer arrays. Scores are computed on the server by the
 * configured Alix keyness scorer, contrasting each bin with all other bins.</p>
 *
 * <p>Without a text query the response contains reference statistics and an
 * empty series array. Unresolved query nodes retain their labels and have
 * empty term arrays and zero frequencies. Undefined scores are JSON null.</p>
 */
public final class OpChronoterms extends Op
{
    /**
     * Collects reference statistics and lexical series, then writes a common-axis,
     * series-oriented JSON dataset.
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
        final String yearName = pars.getString(FYEAR, index.year());
        final FlucNum flucYear = index.flucNum(yearName);
        if (flucYear == null) {
            response.setStatus(404);
            meta.put("error", "field '" + yearName + "' not found or not a numeric field valid for chronology");
            AlixServlet.jsonError(request, response);
            return;
        }
        meta.put("yearField", yearName);
        final FlucText flucText = contentFluc(index, pars, meta);
        if (flucText == null) {
            AlixServlet.jsonError(request, response);
            return;
        }
        final LexicalQuery query = lexicalQuery(flucText, pars, meta);
        final Query filterQuery = filterQuery(index, pars, meta, false);
        final FixedBitSet filter = filterQuery == null ? null : index.searcher().search(
                filterQuery, new BitsCollectorManager(index.searcher()));
        final SeriesData data = flucYear.seriesData();
        data.distribute(flucText.termStats(), filter);
        if (query != null) {
            HistoTerms.collect(index.reader(), query, data, filter);
            final KeynessScorer scorer = tsort(pars);
            HistoTerms.score(data, scorer);
            meta.put("scorer", scorer.code());
            meta.put("scoreNeutral", scorer.neutral());
        }

        try (JsonWriter json = AlixServlet.GSON.newJsonWriter(response.getWriter()) ) {
            json.beginObject();
            json.name("meta").beginObject();
            meta.toJson(json, pars);
            json.endObject();
            json.name("data");
            writeData(json, data, query);
            json.endObject();
        }
    }

    /**
     * Writes an integer vector as a JSON array.
     *
     * @param json target JSON writer
     * @param values integer values
     * @throws IOException if writing fails
     */
    private static void writeArray(final JsonWriter json, final int[] values) throws IOException
    {
        json.beginArray();
        for (final int value : values) json.value(value);
        json.endArray();
    }

    /**
     * Writes a long vector as a JSON array, without rounding frequencies.
     *
     * @param json target JSON writer
     * @param values long integer values
     * @throws IOException if writing fails
     */
    private static void writeArray(final JsonWriter json, final long[] values) throws IOException
    {
        json.beginArray();
        for (final long value : values) json.value(value);
        json.endArray();
    }

    /**
     * Writes a score vector, representing non-finite values as JSON null.
     *
     * @param json target JSON writer
     * @param values floating-point scores
     * @throws IOException if writing fails
     */
    private static void writeArray(final JsonWriter json, final double[] values) throws IOException
    {
        json.beginArray();
        for (final double value : values) {
            if (Double.isFinite(value)) json.value(value);
            else json.nullValue();
        }
        json.endArray();
    }

    /**
     * Writes the common coordinates, reference statistics and ordered series.
     * Term labels are resolved from the same lexicon that supplied the counts.
     *
     * @param json target JSON writer, positioned before the data value
     * @param data populated statistical series
     * @param query lexical query, or null for reference statistics only
     * @throws IOException if writing fails
     */
    private static void writeData(final JsonWriter json, final SeriesData data,
            final LexicalQuery query) throws IOException
    {
        json.beginObject();
        json.name("min").value(data.min());
        json.name("max").value(data.max());
        json.name("length").value(data.length());
        json.name("values").beginArray();
        for (int bin = 0; bin < data.length(); bin++) json.value(data.min() + bin);
        json.endArray();
        json.name("docsAll");
        writeArray(json, data.docsAll());
        json.name("docs");
        writeArray(json, data.docs());
        json.name("tokens");
        writeArray(json, data.tokens());
        json.name("width");
        writeArray(json, data.width());
        json.name("series").beginArray();
        final List<SeriesData.Series> seriesList = data.series();
        if (query != null) {
            final List<LexicalQuery.Node> nodes = query.root().children();
            for (int i = 0; i < seriesList.size(); i++) {
                final SeriesData.Series series = seriesList.get(i);
                final LexicalQuery.Node node = nodes.get(i);
                json.beginObject();
                json.name("label").value(series.label());
                json.name("terms").beginArray();
                for (final int termId : node.termIds()) json.value(query.lexicon().form(termId));
                json.endArray();
                json.name("docs");
                writeArray(json, series.docs());
                json.name("tokens");
                writeArray(json, series.tokens());
                if (series.scores() != null) {
                    json.name("scores");
                    writeArray(json, series.scores());
                }
                json.endObject();
            }
        }
        json.endArray();
        json.endObject();
    }
}

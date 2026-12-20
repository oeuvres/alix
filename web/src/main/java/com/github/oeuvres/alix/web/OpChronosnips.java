package com.github.oeuvres.alix.web;

import static com.github.oeuvres.alix.web.Pars.*;

import java.io.IOException;

import org.apache.lucene.queries.spans.SpanQuery;
import org.apache.lucene.search.Query;

import com.github.oeuvres.alix.lucene.LuceneIndex;
import com.github.oeuvres.alix.lucene.fluc.FlucNum;
import com.github.oeuvres.alix.lucene.fluc.FlucText;
import com.github.oeuvres.alix.lucene.output.SeriesData;
import com.github.oeuvres.alix.lucene.snippets.DocSnippets;
import com.github.oeuvres.alix.lucene.snippets.HistoSnippets;
import com.github.oeuvres.alix.lucene.snippets.SpanWalker;
import com.github.oeuvres.alix.web.util.GsonUtil;
import com.github.oeuvres.alix.web.util.HttpPars;
import com.google.gson.stream.JsonWriter;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Existing {@code /{index}/chrono.json} operation: distribution of merged
 * search snippets by numeric field value, or corpus statistics without a span
 * query. The legacy response columns and type-filter semantics are preserved.
 */
public class OpChronosnips extends Op
{
    /**
     * Writes the legacy histogram JSON from the independent reference and
     * matching populations. The legacy {@code docs} column describes matching
     * documents when a span query exists, otherwise reference documents.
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
        final SeriesData data = seriesData(index, pars, meta);
        try (JsonWriter json = GsonUtil.GSON.newJsonWriter(response.getWriter()) ) {
            json.beginObject();
            json.name("meta").beginObject();
            meta.toJson(json, pars);
            json.endObject();
            if (data != null) {
                final SeriesData.Series series = data.series().isEmpty() ? null : data.series().get(0);
                final int[] docs = series == null ? data.docs() : series.docs();
                final int[] contexts = series == null ? null : series.contexts();
                json.name("data").beginObject();
                json.name("length").value(data.length());
                json.name("min").value(data.min());
                json.name("max").value(data.max());
                json.name("cols").beginArray();
                json.value("docsAll");
                json.value("docs");
                json.value("width");
                json.value("tokens");
                if (contexts != null) json.value("snippets");
                json.endArray();
                json.name("rows").beginArray();
                for (int bin = 0; bin < data.length(); bin++) {
                    json.beginObject();
                    json.name("value").value(data.min() + bin);
                    json.name("docsAll").value(data.docsAll()[bin]);
                    json.name("docs").value(docs[bin]);
                    json.name("width").value(data.width()[bin]);
                    json.name("tokens").value(data.tokens()[bin]);
                    if (contexts != null) json.name("snippets").value(contexts[bin]);
                    json.endObject();
                }
                json.endArray();
                json.endObject();
            }
            json.endObject();
        }
    }

    /**
     * Collects unfiltered reference statistics, then optionally counts merged
     * snippets using the existing type filter. Year and tag filters are not
     * introduced here, in order to preserve the original operation's behaviour.
     *
     * @param index target index
     * @param pars request parameters
     * @param meta response metadata
     * @return collected data, or null if a requested field is unavailable
     * @throws IOException if field access or snippet traversal fails
     */
    private SeriesData seriesData(final LuceneIndex index, final HttpPars pars,
            final MetaUtil meta) throws IOException
    {
        final String yearName = pars.getString(FYEAR, index.year());
        final FlucNum flucYear = index.flucNum(yearName);
        if (flucYear == null) {
            pars.response().setStatus(404);
            meta.put("error", "field '" + yearName + "' not found or not a numeric field valid for histogram");
        }
        final String textName = pars.getString(FTEXT, index.content());
        final FlucText flucText = index.flucText(textName);
        if (flucText == null) {
            pars.response().setStatus(404);
            meta.put("error", "field '" + textName + "' not found or not a text field");
        }
        if (flucText == null || flucYear == null) return null;
        meta.put("yearField", yearName);

        final SeriesData data = flucYear.seriesData();
        final Query filterQuery = typeQuery(index, pars);
        data.distribute(flucText.termStats(), null);
        final SpanQuery spanQuery = spanQuery(index, pars, meta);
        if (spanQuery == null) return data;
        final int slop = pars.getInt(SLOP, SLOP_RANGE, SLOP_DEFAULT, SLOP);
        final SpanWalker walker = new SpanWalker(index.searcher(), spanQuery,
            new DocSnippets(DocSnippets.Usage.FREQS, slop), filterQuery);
        final SeriesData.Series series = data.addSeries(pars.getString(Q, ""));
        walker.walk(new HistoSnippets(data, series));
        return data;
    }
}

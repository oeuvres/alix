package com.github.oeuvres.alix.web;

import static com.github.oeuvres.alix.web.Pars.*;

import java.io.IOException;

import org.apache.lucene.search.Query;
import org.apache.lucene.util.FixedBitSet;

import com.github.oeuvres.alix.lucene.LuceneIndex;
import com.github.oeuvres.alix.lucene.fluc.FlucNum;
import com.github.oeuvres.alix.lucene.fluc.FlucText;
import com.github.oeuvres.alix.lucene.output.SeriesData;
import com.github.oeuvres.alix.lucene.query.LexicalQuery;
import com.github.oeuvres.alix.lucene.terms.HistoNeighbors;
import com.github.oeuvres.alix.lucene.util.BitsCollectorManager;
import com.github.oeuvres.alix.web.util.GsonUtil;
import com.github.oeuvres.alix.web.util.HttpPars;
import com.google.gson.stream.JsonWriter;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code /{index}/chrononeighbors.json}: finds lexical populations with
 * synchronous or inverse annual relative-frequency profiles. Uses the same
 * text, numeric axis and type/tag filters as Chronoterms; year bounds are
 * intentionally ignored. Exactly one query focus is accepted.
 *
 * <p>Data contains pivots, terms (positive correlations), and negative.
 * Counts refer to dated documents; field counts refer to the whole field.
 * Scores are signed Pearson correlations.</p>
 */
public final class OpChroneighbors extends Op
{
    /** Initial experimental minimum support in the selected corpus. */
    private static final int MIN_FREQ = 20;
    private static final int MIN_YEARS = 3;
    private static final int TERMS_DEFAULT_CHRONO = 20;

    /**
     * Resolves one lexical focus and writes positive and negative correlations.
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
        if (query != null && query.root().children().size() != 1) {
            response.setStatus(400);
            meta.put("error", "Exactly one chronological focus is required");
            AlixServlet.jsonError(request, response);
            return;
        }
        final int limit = pars.getInt(TERMS, TERMS_RANGE, TERMS_DEFAULT_CHRONO);
        meta.put("metric", "pearson");
        meta.put("freqScope", "dated");
        meta.put("minFreq", MIN_FREQ);
        meta.put("minYears", MIN_YEARS);
        final HistoNeighbors.Result result;
        if (query == null) result = null;
        else {
            final Query filterQuery = filterQuery(index, pars, meta, false);
            final FixedBitSet filter = filterQuery == null ? null : index.searcher().search(
                    filterQuery, new BitsCollectorManager(index.searcher()));
            final SeriesData data = flucYear.seriesData();
            data.distribute(flucText.termStats(), filter);
            result = HistoNeighbors.find(index.reader(), query, flucText.termStats(),
                    data, filter, limit, MIN_FREQ, MIN_YEARS);
        }

        try (JsonWriter json = GsonUtil.GSON.newJsonWriter(response.getWriter())) {
            json.beginObject();
            json.name("meta").beginObject();
            meta.toJson(json, pars);
            json.endObject();
            json.name("data").beginObject();
            json.name("pivots").beginArray();
            if (result != null) {
                for (final int id : query.termIds()) {
                    json.beginObject();
                    TermsUtil.pivotFields(json, result.population(), id, false);
                    json.name("years").value(result.years(id));
                    json.endObject();
                }
            }
            json.endArray();
            if (result != null) {
                json.name("freq").value(result.freq());
                json.name("docs").value(result.docs());
                json.name("years").value(result.occupiedYears());
                json.name("eligible").value(result.eligible());
            }
            TermsUtil.rankedList(json, "terms", result == null ? null : result.positive(), false,
                    result == null ? null : result.years());
            TermsUtil.rankedList(json, "negative", result == null ? null : result.negative(), false,
                    result == null ? null : result.years());
            json.endObject();
            json.endObject();
        }
    }
}

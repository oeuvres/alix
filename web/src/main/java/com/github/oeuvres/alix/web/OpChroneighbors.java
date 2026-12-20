package com.github.oeuvres.alix.web;

import static com.github.oeuvres.alix.web.Pars.*;
import static com.github.oeuvres.alix.web.util.GsonUtil.number;

import java.io.IOException;
import java.util.List;

import org.apache.lucene.search.Query;
import org.apache.lucene.util.FixedBitSet;

import com.github.oeuvres.alix.lucene.LuceneIndex;
import com.github.oeuvres.alix.lucene.fluc.FlucNum;
import com.github.oeuvres.alix.lucene.fluc.FlucText;
import com.github.oeuvres.alix.lucene.output.SeriesData;
import com.github.oeuvres.alix.lucene.query.LexicalQuery;
import com.github.oeuvres.alix.lucene.terms.HistoNeighbors;
import com.github.oeuvres.alix.lucene.terms.TermLexicon;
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
 * intentionally ignored. Each query focus is ranked independently.
 */
public final class OpChroneighbors extends Op
{
    /** Initial experimental minimum support in the selected corpus. */
    private static final int MIN_FREQ = 20;
    private static final int MIN_YEARS = 3;
    private static final int TERMS_DEFAULT_CHRONO = 20;

    /**
     * Resolves lexical focuses, collects chronological neighbors and serializes
     * separate lists of positive and negative correlations per focus.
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
        final int limit = pars.getInt(TERMS, TERMS_RANGE, TERMS_DEFAULT_CHRONO);
        meta.put("metric", "pearson");
        meta.put("minFreq", MIN_FREQ);
        meta.put("minYears", MIN_YEARS);
        final List<HistoNeighbors.Focus> results;
        if (query == null) results = List.of();
        else {
            final Query filterQuery = filterQuery(index, pars, meta, false);
            final FixedBitSet filter = filterQuery == null ? null : index.searcher().search(
                    filterQuery, new BitsCollectorManager(index.searcher()));
            final SeriesData data = flucYear.seriesData();
            data.distribute(flucText.termStats(), filter);
            results = HistoNeighbors.find(index.reader(), query, flucText.termStats(),
                    data, filter, limit, MIN_FREQ, MIN_YEARS);
        }

        try (JsonWriter json = GsonUtil.GSON.newJsonWriter(response.getWriter())) {
            json.beginObject();
            json.name("meta").beginObject();
            meta.toJson(json, pars);
            json.endObject();
            json.name("data").beginObject();
            json.name("series").beginArray();
            if (query != null) {
                final List<LexicalQuery.Node> nodes = query.root().children();
                for (int i = 0; i < results.size(); i++) {
                    final HistoNeighbors.Focus focus = results.get(i);
                    final LexicalQuery.Node node = nodes.get(i);
                    json.beginObject();
                    json.name("label").value(node.label());
                    json.name("terms").beginArray();
                    for (int id : node.termIds()) json.value(query.lexicon().form(id));
                    json.endArray();
                    json.name("freq").value(focus.freq());
                    json.name("years").value(focus.years());
                    json.name("eligible").value(focus.eligible());
                    json.name("positive");
                    writeNeighbors(json, query.lexicon(), focus.positive());
                    json.name("negative");
                    writeNeighbors(json, query.lexicon(), focus.negative());
                    json.endObject();
                }
            }
            json.endArray();
            json.endObject();
            json.endObject();
        }
    }

    /**
     * Writes one direction of the ranked chronological neighborhood.
     * @param json target JSON writer
     * @param lexicon term lexicon from the same reader
     * @param neighbors ordered candidates
     * @throws IOException if response writing fails
     */
    private static void writeNeighbors(final JsonWriter json, final TermLexicon lexicon,
            final List<HistoNeighbors.Neighbor> neighbors) throws IOException
    {
        json.beginArray();
        for (final HistoNeighbors.Neighbor neighbor : neighbors) {
            json.beginObject();
            json.name("id").value(neighbor.termId());
            json.name("form").value(lexicon.form(neighbor.termId()));
            json.name("freq").value(neighbor.freq());
            json.name("years").value(neighbor.years());
            number(json.name("correlation"), neighbor.correlation());
            json.endObject();
        }
        json.endArray();
    }
}

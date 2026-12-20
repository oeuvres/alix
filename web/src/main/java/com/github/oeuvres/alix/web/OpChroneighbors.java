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
import com.github.oeuvres.alix.lucene.terms.HistoNeighbors;
import com.github.oeuvres.alix.lucene.terms.TopTerms;
import com.github.oeuvres.alix.lucene.terms.TopTerms.TermEntry;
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
 *
 * <p>The data object carries distinct pivot forms and resolved focuses.
 * Each focus has separate ranked {@code positive} and {@code negative}
 * term lists. Frequencies refer to eligible dated documents, while
 * {@code fieldFreq} and {@code fieldDocs} refer to the full text field.
 * The dated population is shared by all rankings and supplies exact
 * occurrence and document counts for individual pivots and candidates.
 * The score of a ranked term is its signed Pearson correlation.</p>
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
            json.name("focuses").beginArray();
            if (result != null) {
                final List<LexicalQuery.Node> nodes = query.root().children();
                for (int i = 0; i < result.focuses().size(); i++) {
                    final HistoNeighbors.Focus focus = result.focuses().get(i);
                    final LexicalQuery.Node node = nodes.get(i);
                    json.beginObject();
                    TermsUtil.focusFields(json, query.lexicon(), node);
                    json.name("freq").value(focus.freq());
                    json.name("docs").value(focus.docs());
                    json.name("years").value(focus.years());
                    json.name("eligible").value(focus.eligible());
                    json.name("positive");
                    writeNeighbors(json, result, focus.positive());
                    json.name("negative");
                    writeNeighbors(json, result, focus.negative());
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
     * @param result shared dated population and coverage
     * @param neighbors ordered candidates
     * @throws IOException if response writing fails
     */
    private static void writeNeighbors(final JsonWriter json, final HistoNeighbors.Result result,
            final TopTerms neighbors) throws IOException
    {
        json.beginArray();
        int rank = 0;
        for (final TermEntry term : neighbors) {
            json.beginObject();
            TermsUtil.termFields(json, term, rank++, false);
            json.name("years").value(result.years(term.termId()));
            json.endObject();
        }
        json.endArray();
    }
}

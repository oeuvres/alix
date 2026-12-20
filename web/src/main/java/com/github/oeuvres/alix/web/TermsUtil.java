package com.github.oeuvres.alix.web;

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.github.oeuvres.alix.lucene.query.LexicalQuery;
import com.github.oeuvres.alix.lucene.snippets.FocusPivots;
import com.github.oeuvres.alix.lucene.terms.TermLexicon;
import com.github.oeuvres.alix.lucene.terms.TopTerms;
import com.github.oeuvres.alix.lucene.terms.TopTerms.TermEntry;
import com.github.oeuvres.alix.web.util.GsonUtil;
import com.github.oeuvres.alix.web.util.HttpPars;
import com.google.gson.stream.JsonWriter;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import static com.github.oeuvres.alix.web.Pars.*;
import static com.github.oeuvres.alix.web.util.GsonUtil.number;

/**
 * Serializes ranked terms and query populations for the web operations.
 *
 * <p>Lexical focuses describe the resolved groups of the query, whereas pivots
 * are their constituent indexed forms. A form may belong to several focuses.
 * Word lists identify forms by name, never by a reader-local lexicon id.</p>
 *
 * <p>A statistical partition is independent of the lexical root groups:
 * {@code populationFocuses} gives the labels in mask bit order;
 * {@code populations} gives the exact-membership populations in row order.
 * Map retains its existing graph-oriented property names and endpoint ids.</p>
 */
public class TermsUtil
{
    /**
     * Writes the selected terms and per-population counts and scores as text.
     * @param request servlet request carrying metadata
     * @param response servlet response
     * @param terms partitioned cooccurrence terms
     * @throws IOException if writing fails
     */
    static void txt(final HttpServletRequest request, final HttpServletResponse response,
            final FocusPivots terms) throws IOException
    {
        final Writer writer = response.getWriter();
        final MetaUtil meta = (MetaUtil) request.getAttribute(ALIX_META);
        meta.toString(writer, (HttpPars) request.getAttribute(ALIX_PARS));
        for (final FocusPivots.Population pop : terms.populations()) {
            writer.append(label(terms, pop.mask())).append("\n");
        }
        for (int r = 0; r < terms.size(); r++) {
            final int id = terms.termId(r);
            writer.append(String.valueOf(r + 1)).append(". ").append(terms.lexicon().form(id)).append(" (");
            for (int p = 0; p < terms.populations().size(); p++) {
                if (p > 0) writer.append(" | ");
                writer.append(String.valueOf(terms.populations().get(p).terms().termFreq(id)))
                    .append(" ; ").append(String.format(Locale.ROOT, "%.5g", terms.score(p, id)));
            }
            writer.append("), ");
        }
    }

    /**
     * Writes a table with one count and one score column per population.
     * @param writer HTML writer
     * @param terms partitioned cooccurrence terms
     * @throws IOException if writing fails
     */
    static void html(final Writer writer, final FocusPivots terms) throws IOException
    {
        writer.append("<table class=\"terms\"><tr><th></th><th></th>");
        for (final FocusPivots.Population pop : terms.populations()) {
            writer.append("<th colspan=\"2\">").append(escape(label(terms, pop.mask()))).append("</th>");
        }
        writer.append("</tr>\n");
        for (int r = 0; r < terms.size(); r++) {
            final int id = terms.termId(r);
            writer.append("<tr><th class=\"no\">").append(String.valueOf(r + 1))
                .append("</th><td class=\"term\">").append(escape(terms.lexicon().form(id))).append("</td>");
            for (int p = 0; p < terms.populations().size(); p++) {
                writer.append("<td class=\"count\">").append(String.valueOf(terms.populations().get(p).terms().termFreq(id)))
                    .append("</td><td class=\"score\">").append(String.format(Locale.ROOT, "%.5g", terms.score(p, id)))
                    .append("</td>");
            }
            writer.append("</tr>\n");
        }
        writer.append("</table>\n");
    }

    /**
     * Writes a ranked term list as text.
     * @param request servlet request carrying metadata
     * @param response servlet response
     * @param terms ranked terms
     * @throws IOException if writing fails
     */
    static void txt(
        final HttpServletRequest request,
        final HttpServletResponse response,
        TopTerms terms
    ) throws IOException {
        int rank = 1;
        Writer writer = response.getWriter();
        MetaUtil meta = (MetaUtil)request.getAttribute(ALIX_META);
        // why this write nothing?
        meta.toString(writer, (HttpPars)request.getAttribute(ALIX_PARS));
        for (TermEntry term : terms) {
            writer.append(String.valueOf(rank++)).append(". ")
            .append(term.form())
            .append(" (")
            .append(String.format(Locale.FRANCE, "%.5g", term.score()))
            .append(" ; ")
            .append(String.valueOf(term.freq()))
            .append("), ");
        }
    }

    /**
     * Writes cooccurrence terms, query pivots and exact-membership populations.
     * @param request servlet request carrying metadata
     * @param response servlet response
     * @param terms partitioned cooccurrence terms
     * @param query resolved lexical expression, or null
     * @throws IOException if writing fails
     */
    static void json(final HttpServletRequest request, final HttpServletResponse response,
            final FocusPivots terms, final LexicalQuery query) throws IOException
    {
        final JsonWriter jw = GsonUtil.GSON.newJsonWriter(response.getWriter());
        jw.beginObject();
        jw.name("meta");
        jw.beginObject();
        ((MetaUtil) request.getAttribute(ALIX_META)).toJson(jw, (HttpPars) request.getAttribute(ALIX_PARS));
        jw.endObject();
        jw.name("data");
        jw.beginObject();
        focuses(jw, query);
        jw.name("docs").value(terms.docs());
        jw.name("contexts").value(terms.contexts());
        jw.name("tokens").value(terms.tokens());
        jw.name("pivots").beginArray();
        for (final int id : terms.pivotIds()) {
            jw.beginObject();
            pivotFields(jw, terms, id);
            jw.endObject();
        }
        jw.endArray();
        jw.name("terms").beginArray();
        for (int r = 0; r < terms.size(); r++) {
            jw.beginObject();
            termFields(jw, terms, r);
            jw.endObject();
        }
        jw.endArray();
        jw.endObject();
        jw.endObject();
    }

    /**
     * Writes a ranked term list and any excluded pivots as JSON.
     * @param request servlet request carrying metadata
     * @param response servlet response
     * @param terms ranked terms, or null when unavailable
     * @param query resolved lexical expression, or null
     * @throws IOException if writing fails
     */
    static void json(
        final HttpServletRequest request,
        final HttpServletResponse response,
        final TopTerms terms, final LexicalQuery query
    ) throws IOException {
        JsonWriter jw = GsonUtil.GSON.newJsonWriter(response.getWriter());
        MetaUtil meta = (MetaUtil)request.getAttribute(ALIX_META);
        boolean hasContexts = meta.get("spanQuery") != null;
        jw.beginObject();

        // meta
        jw.name("meta");
        jw.beginObject();
        meta.toJson(jw, (HttpPars)request.getAttribute(ALIX_PARS));
        jw.endObject(); // meta

        // Always publish the same list keys, including empty arrays.
        if (terms != null) {
            jw.name("data");
            jw.beginObject();
            focuses(jw, query);
            jw.name("pivots").beginArray();
            for (final TopTerms.ExcludedTerm pivot : terms.excludedTerms()) {
                jw.beginObject();
                jw.name("form").value(pivot.form());
                jw.name("docs").value(pivot.docs());
                if (hasContexts) jw.name("contexts").value(pivot.contexts());
                jw.name("freq").value(pivot.freq());
                fieldCounts(jw, pivot.fieldFreq(), pivot.fieldDocs());
                jw.endObject();
            }
            jw.endArray(); // pivots

            jw.name("terms");
            jw.beginArray();
            int rank = 0;
            for (TermEntry term : terms) {
                jw.beginObject();
                termFields(jw, term, rank++, hasContexts);
                jw.endObject();
            }
            jw.endArray(); // terms
            jw.endObject(); // data
        }

        jw.endObject();
    }

    /**
     * Writes an ordered term list, with optional chronological coverage.
     * @param jw JSON writer inside the data object
     * @param name list property
     * @param terms ranked terms, or null for an empty list
     * @param hasContexts whether context counts are meaningful
     * @param years optional occupied bins by term id
     * @throws IOException if writing fails
     */
    static void rankedList(final JsonWriter jw, final String name, final TopTerms terms,
            final boolean hasContexts, final int[] years) throws IOException
    {
        jw.name(name).beginArray();
        if (terms != null) {
            int rank = 0;
            for (final TermEntry term : terms) {
                jw.beginObject();
                termFields(jw, term, rank++, hasContexts);
                if (years != null) jw.name("years").value(years[term.termId()]);
                jw.endObject();
            }
        }
        jw.endArray();
    }

    /**
     * Writes whole-field statistics, independent of the selected population.
     * @param jw JSON writer inside an object
     * @param freq occurrences in the entire field
     * @param docs documents in the entire field
     * @throws IOException if writing fails
     */
    static void fieldCounts(final JsonWriter jw, final long freq, final long docs) throws IOException
    {
        jw.name("fieldFreq").value(freq);
        jw.name("fieldDocs").value(docs);
    }

    /**
     * Writes a focus descriptor. Pivot forms, not internal ids, identify its members.
     * @param jw JSON writer inside a focus object
     * @param label readable query expression
     * @param pivots resolved forms in this focus
     * @throws IOException if writing fails
     */
    static void focusFields(final JsonWriter jw, final String label, final List<String> pivots) throws IOException
    {
        jw.name("label").value(label);
        jw.name("pivots").beginArray();
        for (final String form : pivots) jw.value(form);
        jw.endArray();
    }

    /**
     * Writes a resolved lexical focus, preserving its original label.
     * @param jw JSON writer inside a focus object
     * @param lexicon dictionary used to resolve the expression
     * @param node resolved lexical node
     * @throws IOException if writing fails
     */
    static void focusFields(final JsonWriter jw, final TermLexicon lexicon, final LexicalQuery.Node node)
            throws IOException
    {
        final List<String> pivots = new ArrayList<>();
        for (final int id : node.termIds()) pivots.add(lexicon.form(id));
        focusFields(jw, node.label(), pivots);
    }

    /**
     * Writes lexical root focuses in query order, independently of any
     * statistical partition used to rank the terms.
     * @param jw JSON writer inside a data object
     * @param query resolved lexical expression, or null
     * @throws IOException if writing fails
     */
    static void focuses(final JsonWriter jw, final LexicalQuery query) throws IOException
    {
        jw.name("focuses").beginArray();
        if (query != null) {
            for (final LexicalQuery.Node node : query.root().children()) {
                jw.beginObject();
                focusFields(jw, query.lexicon(), node);
                jw.endObject();
            }
        }
        jw.endArray();
    }

    /**
     * Escapes text embedded in an HTML cell.
     * @param value cell text
     * @return escaped text
     */
    private static String escape(final String value)
    {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /**
     * Labels an exact-membership population, including the absent focuses.
     * @param terms partitioned cooccurrence terms
     * @param mask population membership mask
     * @return human-readable label
     */
    private static String label(final FocusPivots terms, final int mask)
    {
        if (terms.focuses().isEmpty()) return "All contexts";
        final StringBuilder label = new StringBuilder();
        for (int i = 0; i < terms.focuses().size(); i++) {
            if (i > 0) label.append(" ∧ ");
            if ((mask & (1 << i)) == 0) label.append("¬");
            label.append(terms.focuses().get(i));
        }
        return label.toString();
    }

    /**
     * Writes union totals and, only for a comparison, population definitions in mask order.
     * @param jw JSON writer inside data object
     * @param terms partitioned cooccurrence terms
     * @param focusKey property holding the labels in population-mask bit order
     * @throws IOException if writing fails
     */
    static void populations(final JsonWriter jw, final FocusPivots terms, final String focusKey) throws IOException
    {
        jw.name("docs").value(terms.docs());
        jw.name("contexts").value(terms.contexts());
        jw.name("tokens").value(terms.tokens());
        if (terms.populations().size() <= 1) return;
        jw.name(focusKey).beginArray();
        for (final String label : terms.focuses()) jw.value(label);
        jw.endArray();
        jw.name("populations").beginArray();
        for (final FocusPivots.Population pop : terms.populations()) {
            jw.beginObject();
            jw.name("mask").value(pop.mask());
            jw.name("label").value(label(terms, pop.mask()));
            jw.name("docs").value(pop.terms().docs());
            jw.name("contexts").value(pop.terms().contexts());
            jw.name("tokens").value(pop.terms().tokens());
            jw.endObject();
        }
        jw.endArray();
    }

    /**
     * Writes a query pivot and its counts in each population.
     * @param jw JSON writer inside a pivot object
     * @param terms partitioned cooccurrence terms
     * @param id dense term id
     * @throws IOException if writing fails
     */
    static void pivotFields(final JsonWriter jw, final FocusPivots terms, final int id) throws IOException
    {
        pivotFields(jw, terms.aggregate(), id, true);
    }

    /**
     * Writes a graph pivot with its population membership.
     * @param jw JSON writer inside a graph node
     * @param terms partitioned terms
     * @param id dense term id
     * @throws IOException if writing fails
     */
    static void graphPivotFields(final JsonWriter jw, final FocusPivots terms, final int id) throws IOException
    {
        pivotFields(jw, terms, id);
        if (terms.populations().size() > 1) {
            jw.name("mask").value(terms.pivotMask(id));
            termPopulations(jw, terms, id, false);
        }
    }

    /**
     * Writes a pivot from a term population without a rank or score.
     * @param jw JSON writer inside a pivot object
     * @param terms population holding the counts
     * @param id dense term id
     * @param hasContexts whether contexts are meaningful in this response
     * @throws IOException if writing fails
     */
    static void pivotFields(final JsonWriter jw, final TopTerms terms, final int id,
            final boolean hasContexts) throws IOException
    {
        jw.name("form").value(terms.lexicon().form(id));
        jw.name("freq").value(terms.termFreq(id));
        jw.name("docs").value(terms.docs(id));
        if (hasContexts) jw.name("contexts").value(terms.contexts(id));
        fieldCounts(jw, terms.termStats().termFreq(id), terms.termStats().termDocs(id));
    }

    /**
     * Writes one ranked term and its statistics, without opening or closing the
     * term object, so callers may append vector coordinates or other fields.
     * @param jw JSON writer inside a term object
     * @param term ranked term entry
     * @param rank zero-based rank
     * @param hasContexts whether to include context counts
     * @throws IOException if writing fails
     */
    static void termFields(final JsonWriter jw, final TermEntry term, final int rank,
            final boolean hasContexts) throws IOException
    {
        jw.name("rank").value(rank + 1);
        jw.name("form").value(term.form());
        if (term.hilite() != null) jw.name("html").value(term.hilite());
        jw.name("freq").value(term.freq());
        jw.name("docs").value(term.docs());
        if (hasContexts) jw.name("contexts").value(term.contexts());
        fieldCounts(jw, term.fieldFreq(), term.fieldDocs());
        number(jw.name("score"), term.score()); // for terms
    }

    /**
     * Writes one selected term and its counts, scores and ranks by population.
     * @param jw JSON writer inside a term object
     * @param terms partitioned cooccurrence terms
     * @param rank zero-based final rank
     * @throws IOException if writing fails
     */
    static void termFields(final JsonWriter jw, final FocusPivots terms, final int rank) throws IOException
    {
        termFields(jw, terms.aggregate().entry(rank), rank, true);
    }

    /**
     * Writes a graph term with its population statistics.
     * @param jw JSON writer inside a graph node
     * @param terms partitioned terms
     * @param rank zero-based rank
     * @throws IOException if writing fails
     */
    static void graphTermFields(final JsonWriter jw, final FocusPivots terms, final int rank) throws IOException
    {
        final TopTerms aggregate = terms.aggregate();
        final TermEntry entry = aggregate.entry(rank);
        termFields(jw, entry, rank, true);
        if (terms.populations().size() > 1) {
            number(jw.name("rrf"), terms.rrf(entry.termId()));
            termPopulations(jw, terms, entry.termId(), true);
        }
    }

    /**
     * Writes counts in the same order as the population definitions.
     * @param jw JSON writer inside a pivot or term object
     * @param terms partitioned cooccurrence terms
     * @param id dense term id
     * @param ranked whether to include ranking statistics
     * @throws IOException if writing fails
     */
    private static void termPopulations(final JsonWriter jw, final FocusPivots terms, final int id,
            final boolean ranked) throws IOException
    {
        jw.name("populations").beginArray();
        int p = 0;
        for (final FocusPivots.Population pop : terms.populations()) {
            jw.beginObject();
            jw.name("freq").value(pop.terms().termFreq(id));
            jw.name("docs").value(pop.terms().docs(id));
            jw.name("contexts").value(pop.terms().contexts(id));
            if (ranked) {
                rank(jw, terms.rank(p, id));
                number(jw.name("score"), terms.score(p, id));
            }
            jw.endObject();
            p++;
        }
        jw.endArray();
    }

    /**
     * Writes a 1-based rank as {@code "rank"}, or {@code null} for 0.
     *
     * @param jw JSON writer inside an object
     * @param rank 1-based rank, 0 when absent
     * @throws IOException if writing fails
     */
    private static void rank(final JsonWriter jw, final int rank) throws IOException
    {
        jw.name("rank");
        if (rank > 0) jw.value(rank);
        else jw.nullValue();
    }
}

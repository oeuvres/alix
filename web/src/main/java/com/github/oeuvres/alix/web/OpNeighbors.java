package com.github.oeuvres.alix.web;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.github.oeuvres.alix.lucene.LuceneIndex;
import com.github.oeuvres.alix.lucene.fluc.FlucText;
import com.github.oeuvres.alix.lucene.query.LexicalQuery;
import com.github.oeuvres.alix.lucene.terms.TermLexicon;
import com.github.oeuvres.alix.lucene.terms.TopTerms;
import com.github.oeuvres.alix.lucene.terms.TopTerms.TermEntry;
import com.github.oeuvres.alix.lucene.vecs.VecModel;
import com.github.oeuvres.alix.web.util.GsonUtil;
import com.github.oeuvres.alix.web.util.HttpPars;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import static com.github.oeuvres.alix.web.Pars.*;
import static com.github.oeuvres.alix.web.util.GsonUtil.number;

/**
 * {@code /{index}/neighbors} — the words of a vector model nearest to one or
 * more query words.
 *
 * <p>The vector model supplies the ranking. Only forms with positive indexed
 * frequency in the selected text field are published. Model-only query words
 * can contribute to the query vector but cannot appear in the word list.</p>
 *
 * <h2>Parameters</h2>
 * <ul>
 * <li>{@code q}: the query words, separated by commas, so that a form of
 * several words stays whole ({@code justice rétributive, sanction}). Each
 * item is looked up as it is in the model; an item not found is analysed like
 * a search query of the field of the model, and the resulting forms are
 * looked up.</li>
 * <li>{@code model}: file name of a model of the models root, see
 * {@link Op#modelPath}.</li>
 * <li>{@code ftext}: indexed field providing counts; defaults to the model's
 * recorded field when available, otherwise the corpus content field.</li>
 * <li>{@code terms}: number of neighbours.</li>
 * <li>{@code rank}: {@code tau} or {@code quality} ranks the neighbours by
 * cosine shrunk by the evidence of each candidate, see
 * {@link VecModel#nearestShrunk(int[], int, VecModel.Shrink)}, so that a word
 * seen once falls in the list of a frequent word; absent or any other value,
 * by cosine. Both need the vocabulary file of the model; without it the
 * ranking is by cosine, and the meta says so.</li>
 * </ul>
 *
 * <h2>Response</h2>
 * <p>The {@code meta} describes the model ({@code model}, {@code model dim},
 * {@code model words}) and names the field it was built from
 * ({@code model field}). The {@code data} object contains one collective
 * focus, its resolved {@code pivots}, and ranked neighbor {@code terms}.
 * Each row has:</p>
 * <ul>
 * <li>{@code form}: the word;</li>
 * <li>{@code distance}: {@code 1 - mean(cosine)} to the query words, see
 * {@link VecModel#nearest(int[], int)}. A single query word is at 0 from
 * itself; with several, each one is at its distance to the whole query.
 * With a shrunk {@code rank} it is still the cosine distance, so it does not
 * always grow down the list;</li>
 * <li>{@code docs}, {@code freq} (also {@code fieldDocs}, {@code fieldFreq}):
 * documents and occurrences in the selected indexed field. The ranked
 * {@code score} is cosine, optionally shrunk; the vector distance is
 * retained for diagnosis.</li>
 * </ul>
 *
 * <p>Model and Lucene identifiers are different namespaces. Only lexical
 * forms are published.</p>
 */
public class OpNeighbors extends Op
{
    /** Parameter choosing the ranking of the neighbours. */
    private static final String RANK = "rank";

    /**
     * Returns the indexed forms an item resolves to through the shared lexical
     * parser, without constructing or rewriting a span query.
     * @param fluc field the model was built from, or null
     * @param item one item of the query not found directly in the model
     * @param meta response metadata for reporting bounded expansions
     * @return indexed forms, empty without a field or without a match
     * @throws IOException if query parsing or index access fails
     */
    private static String[] analysed(final FlucText fluc, final String item,
            final MetaUtil meta) throws IOException
    {
        if (fluc == null) return new String[0];
        final LexicalQuery query = fluc.lexicalQueryParser().parse(item);
        if (query.truncated()) meta.put("queryTruncated", true);
        final int[] termIds = query.termIds();
        final String[] forms = new String[termIds.length];
        for (int i = 0; i < termIds.length; i++) {
            forms[i] = query.lexicon().form(termIds[i]);
        }
        return forms;
    }

    /**
     * Answers a request that cannot be served: status 400, the reason logged
     * in the meta, the JSON error document.
     *
     * @param request HTTP request
     * @param response HTTP response
     * @param meta meta of the request
     * @param message reason, shown to the client
     * @throws IOException if response writing fails
     * @throws ServletException if the error document cannot be produced
     */
    private static void badRequest(
        final HttpServletRequest request,
        final HttpServletResponse response,
        final MetaUtil meta,
        final String message
    ) throws IOException, ServletException {
        response.setStatus(400);
        meta.log(message);
        AlixServlet.jsonError(request, response);
    }

    /**
     * Writes the query words found in the model, then their nearest neighbours.
     * @param index Lucene index
     * @param request HTTP request
     * @param response HTTP response
     * @throws IOException if index access, model loading, or response writing fails
     * @throws ServletException if the error document cannot be produced
     */
    @Override
    protected void json(
        final LuceneIndex index,
        final HttpServletRequest request,
        final HttpServletResponse response
    ) throws IOException, ServletException {
        final HttpPars pars = (HttpPars) request.getAttribute(ALIX_PARS);
        final MetaUtil meta = (MetaUtil) request.getAttribute(ALIX_META);

        final Path modelPath = modelPath(index, request, pars, meta);
        if (modelPath == null) {
            AlixServlet.jsonError(request, response);
            return;
        }
        final VecModel model = vecModel(modelPath, meta);

        // A model's training vocabulary and the indexed vocabulary need not match.
        final String trainingField = modelField(modelPath);
        if (trainingField != null) meta.put("model field", trainingField);
        final String fallback = trainingField != null && index.flucText(trainingField) != null
            ? trainingField : index.content();
        final String field = pars.getString(FTEXT, fallback);
        final FlucText fluc = index.flucText(field);
        if (fluc == null) {
            response.setStatus(404);
            meta.put("error", "field '" + field + "' not found or not a text field");
            AlixServlet.jsonError(request, response);
            return;
        }
        meta.put("textField", field);
        if (trainingField == null) meta.log("[model field unknown; counts from " + field + "]");
        else if (!trainingField.equals(field)) meta.log("[counts from " + field + ", not model field " + trainingField + "]");
        final TermLexicon lexicon = fluc.termLexicon();
        final TopTerms terms = fluc.topTerms();

        final String q = pars.getString(Q, null);
        if (q == null || q.isBlank()) {
            badRequest(request, response, meta, "[no query word]");
            return;
        }
        final Set<Integer> pivotSet = new LinkedHashSet<>();
        for (String item : q.split(",")) {
            item = item.strip();
            if (item.isEmpty()) continue;
            final int id = model.id(item);
            if (id >= 0) {
                pivotSet.add(id);
                continue;
            }
            boolean found = false;
            for (final String form : analysed(fluc, item, meta)) {
                final int formId = model.id(form);
                if (formId >= 0) {
                    pivotSet.add(formId);
                    found = true;
                }
            }
            if (!found) meta.log("[not in vector model: " + item + "]");
        }
        if (pivotSet.isEmpty()) {
            badRequest(request, response, meta, "[no query word found in vector model]");
            return;
        }
        final int[] pivotIds = pivotSet.stream().mapToInt(Integer::intValue).toArray();
        final List<String> pivotForms = pivotSet.stream().map(model::word)
            .filter(form -> {
                final int termId = lexicon.id(form);
                return termId > 0 && terms.termFreq(termId) > 0;
            }).toList();
        if (pivotForms.size() < pivotIds.length) {
            meta.log("[vector-only pivots participate in ranking but have no indexed counts]");
        }
        meta.put("freqScope", "field");

        final int limit = pars.getInt(TERMS, TERMS_RANGE, TERMS_DEFAULT);
        final String rankName = pars.getString(RANK, null);
        VecModel.Shrink shrink = null;
        for (final VecModel.Shrink value : VecModel.Shrink.values()) {
            if (value.name().equalsIgnoreCase(rankName)) shrink = value;
        }
        if (shrink != null && !model.canShrink(shrink)) {
            meta.log("[rank " + rankName + " needs the vocabulary file of the model, ranked by cosine]");
            shrink = null;
        }
        if (shrink != null) meta.put("rank", shrink.name().toLowerCase());
        meta.put("metric", shrink == null ? "cosine" : "cosine-" + shrink.name().toLowerCase(java.util.Locale.ROOT));
        model.nearest(pivotIds, limit, terms, shrink);

        try (JsonWriter json = GsonUtil.GSON.newJsonWriter(response.getWriter()) ) {
            json.beginObject();
            json.name("meta");
            json.beginObject();
            meta.toJson(json, pars);
            json.endObject();

            json.name("data").beginObject();
            json.name("focuses").beginArray();
            json.beginObject();
            TermsUtil.focusFields(json, q, pivotForms);
            json.endObject();
            json.endArray();
            json.name("pivots").beginArray();
            for (final String form : pivotForms) {
                json.beginObject();
                TermsUtil.pivotFields(json, terms, lexicon.id(form), false);
                number(json.name("distance"), meanDistance(model, pivotIds, model.id(form)), 4);
                json.endObject();
            }
            json.endArray();
            json.name("terms").beginArray();
            int rank = 0;
            for (final TermEntry term : terms) {
                json.beginObject();
                TermsUtil.termFields(json, term, rank++, false);
                number(json.name("distance"), meanDistance(model, pivotIds, model.id(term.form())), 4);
                json.endObject();
            }
            json.endArray();
            json.endObject(); // data
            json.endObject();
        }
    }

    /**
     * Reads the field a model was built from, in the diagnosis file written
     * beside it by {@code Coocs2vec}: {@code <name>.json}, where {@code args}
     * holds the command line, the field being its second argument.
     * @param modelPath model file, {@code <name>.bin}
     * @return field name, or null without a readable diagnosis file
     */
    private static String modelField(final Path modelPath)
    {
        final String fileName = modelPath.getFileName().toString();
        final int dot = fileName.lastIndexOf('.');
        final String name = (dot < 0) ? fileName : fileName.substring(0, dot);
        final Path diagnosis = modelPath.resolveSibling(name + ".json");
        if (!Files.isRegularFile(diagnosis)) return null;
        try (
            Reader reader = Files.newBufferedReader(diagnosis, StandardCharsets.UTF_8);
            JsonReader json = new JsonReader(reader)
        ) {
            json.beginObject();
            while (json.hasNext()) {
                if (!"args".equals(json.nextName()) || json.peek() != JsonToken.BEGIN_ARRAY) {
                    json.skipValue();
                    continue;
                }
                json.beginArray();
                if (!json.hasNext()) return null;
                json.skipValue(); // index directory
                if (!json.hasNext() || json.peek() != JsonToken.STRING) return null;
                return json.nextString();
            }
            return null;
        }
        catch (IOException | IllegalStateException e) {
            return null;
        }
    }

    /**
     * Returns the cosine distance of a word to the query pivots, using
     * {@code 1 - mean(cosine)}. A query word is compared with itself as well.
     * @param model vector model
     * @param pivotIds vector ids of the query words
     * @param candidateId vector id of the word being compared
     * @return mean cosine distance
     */
    private static double meanDistance(final VecModel model, final int[] pivotIds,
            final int candidateId)
    {
        double sum = 0d;
        for (final int other : pivotIds) sum += model.cosine(candidateId, other);
        return 1d - sum / pivotIds.length;
    }
}

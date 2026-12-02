package com.github.oeuvres.alix.web;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Set;
import java.util.logging.Logger;

import org.apache.lucene.document.IntField;
import org.apache.lucene.index.Term;
import org.apache.lucene.queries.spans.SpanQuery;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.BooleanQuery.Builder;
import org.apache.lucene.search.MatchNoDocsQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.TermQuery;

import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import com.github.oeuvres.alix.lucene.LuceneIndex;
import com.github.oeuvres.alix.lucene.fluc.Fluc;
import com.github.oeuvres.alix.lucene.fluc.FlucFacet;
import com.github.oeuvres.alix.lucene.fluc.FlucNum;
import com.github.oeuvres.alix.lucene.fluc.FlucText;
import com.github.oeuvres.alix.lucene.snippets.SpanQueryParser;
import com.github.oeuvres.alix.lucene.snippets.SpanQueryParser.ParseResult;
import com.github.oeuvres.alix.lucene.terms.KeynessScorer;
import com.github.oeuvres.alix.lucene.vecs.VecModel;
import com.github.oeuvres.alix.util.Dir;
import com.github.oeuvres.alix.util.fr.FrenchCliticTokenizer;
import com.github.oeuvres.alix.web.util.HttpPars;

import static com.github.oeuvres.alix.web.Pars.*;
import static com.github.oeuvres.alix.common.Names.*;

/**
 * Base class for all search operations exposed by {@code AlixServlet}.
 *
 * <p>
 * Each subclass implements one operation (results, terms, chrono, doc, …)
 * and overrides only the format methods it supports. Unsupported formats
 * return {@code 406 Not Acceptable} carrying a JSON error envelope produced
 * by {@link AlixServlet#jsonError(HttpServletResponse, int, String)}.
 * </p>
 *
 * <h2>Adding a new operation</h2>
 * <ol>
 *   <li>Create a subclass and override the format hooks it supports
 *       ({@link #page}, {@link #json}, {@link #html}, {@link #jsonl},
 *       {@link #csv}).</li>
 *   <li>Register the instance in {@code AlixServlet.registerOps()} under
 *       its URL name. URL routing is centralized there; subclasses do not
 *       declare their own name.</li>
 * </ol>
 *
 * <h2>Parameter resolution</h2>
 * <p>
 * Subclasses access request parameters through {@link HttpPars}, which
 * provides typed getters with HTTP → attribute → cookie → fallback
 * resolution, source tracking, and optional cookie persistence. Raw
 * {@code request.getParameter} should not be used directly.
 * </p>
 *
 * <h2>JSON envelope</h2>
 * <p>
 * JSON responses use {@link MetaUtil} to emit a {@code meta} block carrying
 * the HTTP status, the echo of resolved parameters with their
 * {@link HttpPars.Source}, any extra entries put by the operation, and
 * {@code timeMs}. The caller is responsible for the surrounding
 * {@code beginObject()} / {@code endObject()}.
 * </p>
 *
 * <h2>Filters</h2>
 * <p>
 * The package-private helpers {@link #yearQuery}, {@link #typeQuery},
 * {@link #tagQuery} and {@link #filterQuery} build the corpus-level
 * filters common to every operation from a shared set of parameters
 * ({@code fyear}, {@code start}, {@code end}, {@code type}, {@code t}).
 * </p>
 */
public abstract class Op
{
    protected static final Logger LOG = Logger.getLogger(Op.class.getName());
    /** Context attribute: file name of the default vector model, set by {@link #modelsRoot}. */
    static final String ALIX_MODEL_DEFAULT = "alix.model.default";
    /** Init parameter, then context attribute: directory of the vector models. */
    static final String ALIX_MODELS_ROOT = "alix.models.root";

    /**
     * Dispatches a request to the format method matching the requested
     * output. {@code format == null} routes to {@link #page} (the default
     * full HTML page); the four extensions {@code csv}, {@code html},
     * {@code json} and {@code jsonl} route to the corresponding hook,
     * after the matching response content type has been set via
     * {@code AlixServlet.prepare*}. Any other value yields a 406 JSON
     * error.
     *
     * <p>
     * The method is {@code final}: subclasses customize behavior by
     * overriding the format hooks, not by overriding dispatch.
     * </p>
     *
     * @param index    target Lucene index
     * @param format   requested output format extension without dot, or
     *                 {@code null} for the default full page
     * @param request  servlet request
     * @param response servlet response
     * @throws IOException if response writing fails
     * @throws ServletException 
     */
    public final void dispatch(
        final LuceneIndex index,
        final String format,
        final HttpServletRequest request,
        final HttpServletResponse response) throws IOException, ServletException
    {
        if (format == null) {
            AlixServlet.prepareHtml(response);
            page(index, request, response);
        }
        else
            switch (format) {
                case "csv" -> {
                    AlixServlet.prepareCsv(response);
                    csv(index, request, response);
                }
                case "docx" -> {
                    AlixServlet.prepareDocx(response);
                    docx(index, request, response);
                }
                case "html" -> {
                    AlixServlet.prepareHtml(response);
                    html(index, request, response);
                }
                case "json" -> {
                    AlixServlet.prepareJson(response);
                    json(index, request, response);
                }
                case "jsonl" -> {
                    AlixServlet.prepareJsonl(response);
                    jsonl(index, request, response);
                }
                case "txt" -> {
                    AlixServlet.prepareTxt(response);
                    txt(index, request, response);
                }
                default -> {
                    response.setStatus(406);
                    ((MetaUtil)request.getAttribute(ALIX_META)).log(getClass().getSimpleName() + ": unsupported format: " + format);
                }
            }
    }

    /**
     * Hook for subclasses to claim an unmatched path segment as a
     * resource (typically a document slug). The default implementation
     * accepts every segment by returning {@code true}; subclasses that
     * implement segment matching should return {@code false} when the
     * segment is not theirs, leaving 404 responsibility to the router.
     *
     * @param index    target Lucene index
     * @param segment  raw path segment after the operation name
     * @param format   requested output format extension without dot, or
     *                 {@code null}
     * @param req      servlet request
     * @param resp     servlet response
     * @return         {@code true} if the segment was handled and the
     *                 response written; {@code false} otherwise
     * @throws IOException if response writing fails
     */
    public boolean offer(
        LuceneIndex index,
        String segment,
        String format,
        HttpServletRequest req,
        HttpServletResponse resp) throws IOException
    {
        return true;
    }
    
    /**
     * DOCX  hook. The default implementation emits a 406
     *
     * @param index     target Lucene index
     * @param request   servlet request
     * @param response  servlet response
     * @throws IOException if response writing fails
     * @throws ServletException
     */
    protected void docx(
        LuceneIndex index,
        HttpServletRequest request,
        HttpServletResponse response) throws IOException, ServletException
    {
        response.setStatus(406);
        ((MetaUtil)request.getAttribute(ALIX_META)).log(getClass().getSimpleName() + ": docx not implemented");
        AlixServlet.jsonError(request, response);
    }

    /**
     * CSV tabular export hook. The default implementation emits a 406
     * JSON error; subclasses override to write CSV to the response.
     *
     * @param index    target Lucene index
     * @param req      servlet request
     * @param resp     servlet response (Content-Type already set to CSV)
     * @throws IOException if response writing fails
     * @throws ServletException
     */
    protected void csv(
        LuceneIndex index,
        HttpServletRequest request,
        HttpServletResponse response) throws IOException, ServletException
    {
        response.setStatus(406);
        ((MetaUtil)request.getAttribute(ALIX_META)).log(getClass().getSimpleName() + ": csv not implemented");
        AlixServlet.jsonError(request, response);
    }

    /**
     * HTML fragment hook, intended for streamed insertion into an
     * existing page (no surrounding {@code <html>}/{@code <body>}). The
     * default implementation emits a 406 JSON error; subclasses override
     * to write an HTML fragment to the response.
     *
     * @param index    target Lucene index
     * @param req      servlet request
     * @param resp     servlet response (Content-Type already set to HTML)
     * @throws IOException if response writing fails
     * @throws ServletException
     */
    protected void html(
        LuceneIndex index,
        HttpServletRequest request,
        HttpServletResponse response) throws IOException, ServletException
    {
        response.setStatus(406);
        ((MetaUtil)request.getAttribute(ALIX_META)).log(getClass().getSimpleName() + ": html fragment not implemented");
        AlixServlet.jsonError(request, response);
    }

    /**
     * Structured JSON hook. The default implementation emits a 406 JSON
     * error; subclasses override to write a JSON document to the
     * response.
     *
     * @param index    target Lucene index
     * @param req      servlet request
     * @param resp     servlet response (Content-Type already set to JSON)
     * @throws IOException if response writing fails
     * @throws ServletException
     */
    protected void json(
        LuceneIndex index,
        HttpServletRequest request,
        HttpServletResponse response) throws IOException, ServletException
    {
        response.setStatus(406);
        ((MetaUtil)request.getAttribute(ALIX_META)).log(getClass().getSimpleName() + ": json not implemented");
        AlixServlet.jsonError(request, response);
    }

    /**
     * JSON Lines hook: one JSON object per line, suitable for streaming
     * consumers. The default implementation emits a 406 JSON error;
     * subclasses override to write NDJSON to the response.
     *
     * @param index    target Lucene index
     * @param req      servlet request
     * @param resp     servlet response (Content-Type already set to NDJSON)
     * @throws IOException if response writing fails
     * @throws ServletException
     */
    protected void jsonl(
        LuceneIndex index,
        HttpServletRequest request,
        HttpServletResponse response) throws IOException, ServletException
    {
        response.setStatus(406);
        ((MetaUtil)request.getAttribute(ALIX_META)).log(getClass().getSimpleName() + ": csv not implemented");
        AlixServlet.jsonError(request, response);
    }

    /**
     * Full HTML page hook, with form scaffolding and embedded results.
     * Reached when no format extension is present in the URL. The
     * default implementation emits a 406 JSON error; subclasses override
     * to write a complete HTML document to the response.
     *
     * @param index    target Lucene index
     * @param req      servlet request
     * @param resp     servlet response (Content-Type already set to HTML)
     * @throws IOException if response writing fails
     * @throws ServletException
     */
    protected void page(
        LuceneIndex index,
        HttpServletRequest request,
        HttpServletResponse response) throws IOException, ServletException
    {
        response.setStatus(406);
        ((MetaUtil)request.getAttribute(ALIX_META)).log(getClass().getSimpleName() + ": html not implemented");
        AlixServlet.jsonError(request, response);
    }

    /**
     * Free plain. The default implementation emits a 406
     * JSON error; subclasses override to write CSV to the response.
     *
     * @param index    target Lucene index
     * @param req      servlet request
     * @param resp     servlet response (Content-Type already set to CSV)
     * @throws IOException if response writing fails
     * @throws ServletException
     */
    protected void txt(
        LuceneIndex index,
        HttpServletRequest request,
        HttpServletResponse response) throws IOException, ServletException
    {
        response.setStatus(406);
        ((MetaUtil)request.getAttribute(ALIX_META)).log(getClass().getSimpleName() + ": txt not implemented");
        AlixServlet.jsonError(request, response);
    }

    /**
     * Builds the corpus-level filter as a single Query, composed of
     * {@link #yearQuery}, {@link #typeQuery} and {@link #tagQuery} joined
     * with {@link BooleanClause.Occur#MUST}. The result collapses to its
     * single clause when only one applies, and is {@code null} when
     * none does — letting callers branch on absence without
     * wrapping every search in an empty boolean.
     *
     * @param index target Lucene index
     * @param pars  resolved parameters
     * @return a filter query, or {@code null} if no parameter narrows the corpus
     * @throws IOException if reading field metadata fails
     */
    static Query filterQuery(LuceneIndex index, HttpPars pars, MetaUtil meta) throws IOException
    {
        return filterQuery(index, pars, meta, true);
    }

    /**
     * Combines metadata filters, optionally omitting the chronological filter.
     *
     * @param index target index
     * @param pars resolved parameters
     * @param meta response metadata
     * @param withYear whether to include the year interval
     * @return combined query, or {@code null} if no filter applies
     * @throws IOException if reading metadata fails
     */
    static Query filterQuery(LuceneIndex index, HttpPars pars, MetaUtil meta, boolean withYear) throws IOException
    {
        Builder builder = new BooleanQuery.Builder();
        Query q = withYear ? yearQuery(index, pars) : null;
        if (q != null)
            builder.add(q, BooleanClause.Occur.MUST);
        q = typeQuery(index, pars);
        if (q != null)
            builder.add(q, BooleanClause.Occur.MUST);
        q = tagQuery(index, pars, meta);
        if (q != null)
            builder.add(q, BooleanClause.Occur.MUST);
        BooleanQuery filterQuery = builder.build();
        if (filterQuery.clauses().size() == 0)
            return null;
        else if (filterQuery.clauses().size() == 1)
            return filterQuery.clauses().get(0).query();
        else
            return filterQuery;
    }

    /**
     * Parses the {@code q} parameter into a {@link SpanQuery} on the
     * text field given by {@code ftext} (defaulting to
     * {@link LuceneIndex#content()}), using the configured slop. The
     * analyzer is currently fixed to {@link FrenchCliticTokenizer};
     * making it configurable is pending.
     *
     * @param index target Lucene index
     * @param pars  resolved parameters
     * @return the parsed query, or {@code null} when no {@code q} is given
     * @throws IOException if query parsing fails
     */
    static SpanQuery spanQuery(LuceneIndex index, HttpPars pars, MetaUtil meta) throws IOException
    {
        final String q = pars.getString(Q, null);
        if (q == null)
            return null;
        final FlucText fluc = contentFluc(index, pars, meta);
        if (fluc == null) return null; // logged upper
        final int slop = pars.getInt(SLOP, SLOP_RANGE, SLOP_DEFAULT, SLOP);
        SpanQueryParser parser = fluc.spanQueryParser();
        if (parser == null) return null; // should not arrive, except for IOException?
        ParseResult res = parser.parse(q, slop);
        if (res.spanQuery() == null) return null;
        // rewrite to have multiple terms
        SpanQuery spanQuery = (SpanQuery) index.searcher().rewrite(res.spanQuery());
        meta.put("spanQuery", spanQuery.toString(fluc.name()));
        meta.put("queryString", res.queryString());
        return spanQuery;
    }

    /**
     * Builds a tag filter from the repeated {@code t} parameter against the
     * {@code tag} facet. Multiple tags are joined with
     * {@link BooleanClause.Occur#SHOULD}, so a document matches when it carries
     * at least one selected tag.
     *
     * <p>Unknown tag values are left in the query rather than silently dropped:
     * a request containing only unknown tags therefore matches no document,
     * instead of accidentally removing the filter.</p>
     *
     * @param index target Lucene index
     * @param pars  resolved parameters
     * @param meta  response metadata collector
     * @return a tag query, or {@code null} if no tag is selected or the index
     *         has no {@code tag} facet
     * @throws IOException reserved for symmetry with the other filter helpers
     */
    static Query tagQuery(final LuceneIndex index, final HttpPars pars, final MetaUtil meta) throws IOException
    {
        final String[] tags = pars.getStringSet("t");
        if (tags.length == 0)
            return null;

        final FlucFacet facet = index.flucFacet("tag");
        if (facet == null) {
            meta.log("tag filter ignored: facet field 'tag' not found");
            return null;
        }

        if (tags.length == 1) {
            final Query query = new TermQuery(new Term(facet.name(), tags[0]));
            meta.put("tagQuery", query.toString(facet.name()));
            return query;
        }

        final Builder builder = new BooleanQuery.Builder();
        for (final String tag : tags) {
            builder.add(new TermQuery(new Term(facet.name(), tag)), BooleanClause.Occur.SHOULD);
        }
        final Query query = builder.build();
        meta.put("tagQuery", query.toString(facet.name()));
        return query;
    }

    /**
     * Builds a term query on {@link com.github.oeuvres.alix.common.Names#ALIX_TYPE}
     * from the {@code type} parameter. Accepted values are
     * {@link com.github.oeuvres.alix.common.Names#ARTICLE} and
     * {@link com.github.oeuvres.alix.common.Names#CHAPTER}; any other
     * value is treated as absent.
     *
     * @param index target Lucene index
     * @param pars  resolved parameters
     * @return the term query, or {@code null} if the parameter is absent
     *         or not in the allowed set
     * @throws IOException reserved for symmetry with the other filter helpers
     */
    static Query typeQuery(LuceneIndex index, HttpPars pars) throws IOException
    {
        final String type = pars.getString(TYPE, null, Set.of(ARTICLE, CHAPTER));
        if (type == null)
            return null;
        return new TermQuery(new Term(ALIX_TYPE, type));
    }

    /**
     * Builds a year range query from the {@code fyear}, {@code start}
     * and {@code end} parameters. The field name comes from
     * {@code fyear} (defaulting to {@link LuceneIndex#year()}); bounds
     * are read from {@code start} and {@code end}.
     *
     * <p>Behavior is permissive by design, since this filter is shared
     * across the whole app and is exposed to user-built URLs:</p>
     * <ul>
     *   <li>{@code null} is returned if the requested field is absent
     *       from the index (the operation likely targets a different
     *       index that has no year), so a generic UI does not break;</li>
     *   <li>inverted bounds are silently swapped;</li>
     *   <li>open bounds are resolved to the corpus min and max;</li>
     *   <li>bounds are clamped to the corpus range; if clamping
     *       collapses the range out of the corpus, a query matching no
     *       documents is returned;</li>
     *   <li>if the requested range covers the whole corpus, {@code null}
     *       is returned so the caller can skip filtering entirely;</li>
     *   <li>if both bounds collapse to the same value, an exact-match
     *       query is returned rather than a range.</li>
     * </ul>
     *
     * @param index target Lucene index
     * @param pars  resolved parameters
     * @return an integer range query, a match-none query, or {@code null}
     *         if no filter applies
     * @throws IOException if reading field metadata fails
     */
    static Query yearQuery(LuceneIndex index, HttpPars pars) throws IOException
    {
        final FlucNum flucYear = index.flucNum(pars.getString(FYEAR, index.year()));
        final int[] bounds = yearBounds(flucYear, pars);
        if (bounds == null) return null;
        if (bounds[0] > bounds[1]) return new MatchNoDocsQuery("Year interval outside corpus");
        return IntField.newRangeQuery(flucYear.name(), bounds[0], bounds[1]);
    }

    /**
     * Resolves the inclusive date bounds consistently for filtering and partitioning.
     *
     * @param flucYear numeric date field, or {@code null}
     * @param pars resolved request parameters
     * @return normalized bounds, or {@code null} if no date filter applies;
     *         an inverted result denotes a disjoint interval
     * @throws IOException if reading numeric metadata fails
     */
    static int[] yearBounds(final FlucNum flucYear, final HttpPars pars) throws IOException
    {
        if (flucYear == null) return null;
        int start = pars.getInt(START, Integer.MIN_VALUE);
        int end = pars.getInt(END, Integer.MAX_VALUE);
        if (start == Integer.MIN_VALUE && end == Integer.MAX_VALUE)
            return null;
        // swap if inverted — be lenient with the UI
        if (start != Integer.MIN_VALUE && end != Integer.MAX_VALUE && start > end) {
            final int tmp = end;
            end = start;
            start = tmp;
        }
        final int min = (int) flucYear.min();
        final int max = (int) flucYear.max();
        // resolve open bounds to corpus bounds
        if (start == Integer.MIN_VALUE)
            start = min;
        if (end == Integer.MAX_VALUE)
            end = max;
        // clamp to corpus bounds
        start = Math.max(start, min);
        end = Math.min(end, max);
        // not a filter
        if (start == min && end == max)
            return null;
        return new int[] {start, end};
    }

    static KeynessScorer tsort(final HttpPars pars)
    {
        final double specif = pars.getDouble(SPECIF, SPECIF_RANGE, SPECIF_DEFAULT, SPECIF);
        final double simplek = pars.getDouble(SIMPLEK, SIMPLEK_RANGE, Double.NaN);

        final KeynessScorer scorer = switch (pars.getString(TSORT, "")) {
            case "count", "raw", "tf" -> new KeynessScorer.Tf();
            case "g2" -> new KeynessScorer.G2Alpha();
            case "tfidf" -> new KeynessScorer.TfIdfAlpha();
            case "fisher" -> new KeynessScorer.FisherAlpha();
            case "chi2" -> new KeynessScorer.Chi2Alpha();
            case "bm25a" -> new KeynessScorer.BM25Alpha(150, 0.75f);
            case "simple" -> new KeynessScorer.SimpleMaths(simplek);
            case "simpleridf" -> new KeynessScorer.SimpleRidf(simplek);
            case "simpledisp" -> new KeynessScorer.SimpleDispersion(simplek);
            default -> new KeynessScorer.SimpleRidf(simplek);
        };
        return scorer.specif(specif);
    }
    
    static FlucText contentFluc(final LuceneIndex index, final HttpPars pars, final MetaUtil meta)
    {
        String textField = pars.getString(FTEXT, index.content());
        meta.put("textField", textField);
        final FlucText flucText = index.flucText(textField);
        if (flucText != null) {
            meta.put(textField + " width", flucText.termStats().fieldWidth());
            meta.put(textField + " tokens", flucText.termStats().fieldTokens());
            meta.put(textField + " docs", flucText.termStats().fieldDocs());
            return flucText;
        }
        pars.response().setStatus(404);
        meta.put("error", "field '" + textField + "' not found or not a text field");
        Fluc ofluc = index.fluc(textField);
        if (ofluc == null) {
            meta.log("“" + textField + "” doesn’t exist.");
        }
        else {
            meta.log(ofluc.toString());
        }
        for (Fluc f : index.flucs().values()) {
            if (!(f instanceof FlucText))
                continue;
            meta.log(f.toString());
        }
        return null;
    }
    
    /**
     * CSV-escapes a field per RFC 4180: quoted only when it contains a comma,
     * double quote, CR or LF, with internal quotes doubled.
     *
     * @param s field value
     * @return the field, quoted if it needs to be
     */
    static String csvEscape(final String s) {
        if (s.indexOf(',') < 0 && s.indexOf(';') < 0 && s.indexOf('"') < 0 && s.indexOf('\n') < 0 && s.indexOf('\r') < 0) return s;
        return '"' + s.replace("\"", "\"\"") + '"';
    }

    /**
     * Resolves the {@code model} parameter to a model file of the models
     * root, the first {@code *.bin} of the root by default. The value is a
     * file name: a path leaving the root is refused like an unknown model.
     *
     * @param request HTTP request
     * @param pars resolved parameters
     * @param meta meta of the request
     * @return the model file, or {@code null} with status 404 and the reason
     *         logged in the meta; the caller writes the error document
     * @throws IOException if the models root is not a directory or holds no model
     * @throws ServletException if the models root is not configured
     */
    static Path modelPath(
        final HttpServletRequest request,
        final HttpPars pars,
        final MetaUtil meta
    ) throws IOException, ServletException {
        final Path root = modelsRoot(request);
        final String fallback = (String) request.getServletContext().getAttribute(ALIX_MODEL_DEFAULT);
        final String name = pars.getString("model", fallback);
        Path path = null;
        try {
            path = root.resolve(name).normalize();
        }
        catch (InvalidPathException e) {
            // answered below as a model not found
        }
        if (path == null || !root.equals(path.getParent()) || !Files.isRegularFile(path)) {
            pars.response().setStatus(404);
            meta.log("[vector model not found: " + name + "]");
            return null;
        }
        return path;
    }

    /**
     * Returns the configured models root directory. The first call checks the
     * directory and records its first {@code *.bin} as the default model, in
     * the servlet context.
     *
     * @param request HTTP request
     * @return models root directory
     * @throws IOException if the parameter does not designate a directory, or
     *         the directory holds no model
     * @throws ServletException if the parameter is missing
     */
    static Path modelsRoot(final HttpServletRequest request) throws IOException, ServletException
    {
        final ServletContext context = request.getServletContext();

        final Object cached = context.getAttribute(ALIX_MODELS_ROOT);
        if (cached instanceof Path path) {
            return path;
        }
        final String value = HttpPars.requiresInitParameter(context, ALIX_MODELS_ROOT);
        final Path path = Path.of(value).toAbsolutePath().normalize();
        if (!Files.isDirectory(path)) {
            throw new IOException(ALIX_MODELS_ROOT + " is not a directory: " + path);
        }
        final Path model = Dir.firstFile(path, "*.bin");
        if (model == null) {
            throw new IOException(ALIX_MODELS_ROOT + ": no model *.bin found");
        }
        // the default before the root: a request finding the root finds the default
        context.setAttribute(ALIX_MODEL_DEFAULT, model.getFileName().toString());
        context.setAttribute(ALIX_MODELS_ROOT, path);
        return path;
    }

    /**
     * Rounds to {@code decimals} fractional digits, to keep serialised
     * numbers short.
     *
     * @param v        value
     * @param decimals number of fractional digits
     * @return the rounded value
     */
    static double round(final double v, final int decimals) {
        final double f = Math.pow(10, decimals);
        return Math.round(v * f) / f;
    }

    /**
     * Loads a vector model, cached by {@link VecModel#get(Path)}, and
     * describes it in the meta: {@code model}, {@code model dim},
     * {@code model words}.
     *
     * @param modelPath model file, see {@link #modelPath}
     * @param meta meta of the request
     * @return the model
     * @throws IOException if the model cannot be loaded
     */
    static VecModel vecModel(final Path modelPath, final MetaUtil meta) throws IOException
    {
        final VecModel model = VecModel.get(modelPath);
        meta.put("model", modelPath.getFileName().toString());
        meta.put("model dim", model.dim());
        meta.put("model words", model.size());
        return model;
    }
}

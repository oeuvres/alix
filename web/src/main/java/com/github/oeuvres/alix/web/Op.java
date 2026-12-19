package com.github.oeuvres.alix.web;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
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
import com.github.oeuvres.alix.lucene.query.LexicalQuery;
import com.github.oeuvres.alix.lucene.query.SpanQueryBuilder;
import com.github.oeuvres.alix.lucene.terms.KeynessScorer;
import com.github.oeuvres.alix.lucene.vecs.VecModel;
import com.github.oeuvres.alix.util.Dir;
import com.github.oeuvres.alix.web.util.HttpPars;

import static com.github.oeuvres.alix.web.Pars.*;
import static com.github.oeuvres.alix.common.Names.*;

/**
 * Base class for all search operations exposed by {@code AlixServlet}.
 *
 * <p>Each subclass implements one operation (results, terms, chrono, doc, …)
 * and overrides only the format methods it supports. Unsupported formats
 * return {@code 406 Not Acceptable} carrying a JSON error envelope.</p>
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
 * <p>Subclasses access request parameters through {@link HttpPars}, which
 * provides typed getters with HTTP → attribute → cookie → fallback
 * resolution, source tracking, and optional cookie persistence.</p>
 *
 * <h2>JSON envelope</h2>
 * <p>JSON responses use {@link MetaUtil} to emit a {@code meta} block carrying
 * the HTTP status, the echo of resolved parameters with their
 * {@link HttpPars.Source}, any extra entries put by the operation, and
 * {@code timeMs}. The caller writes the surrounding object.</p>
 *
 * <h2>Filters</h2>
 * <p>The helpers {@link #yearQuery}, {@link #typeQuery}, {@link #tagQuery}
 * and {@link #filterQuery} build corpus-level filters from a shared set of
 * parameters ({@code fyear}, {@code start}, {@code end}, {@code type},
 * {@code t}). {@link #lexicalQuery} provides the common resolved lexical
 * expression for all text-query operations.</p>
 */
public abstract class Op
{
    protected static final Logger LOG = Logger.getLogger(Op.class.getName());
    /** Optional init parameter: directory containing corpus-prefixed vector models. */
    static final String ALIX_MODELS_ROOT = "alix.models.root";

    /**
     * Dispatches a request to the supported format hook, setting the matching
     * content type. With no extension, serves the full HTML page. Subclasses
     * customize the hooks, not dispatch itself.
     * @param index target Lucene index
     * @param format requested output extension without dot, or null
     * @param request servlet request
     * @param response servlet response
     * @throws IOException if response writing fails
     * @throws ServletException if a format hook fails
     */
    public final void dispatch(final LuceneIndex index, final String format,
            final HttpServletRequest request, final HttpServletResponse response) throws IOException, ServletException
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
     * Hook for subclasses to claim an unmatched path segment as a resource.
     * The default implementation accepts every segment.
     * @param index target Lucene index
     * @param segment raw path segment after the operation name
     * @param format requested extension without dot, or null
     * @param req servlet request
     * @param resp servlet response
     * @return true if handled, false to leave responsibility to the router
     * @throws IOException if response writing fails
     */
    public boolean offer(LuceneIndex index, String segment, String format,
            HttpServletRequest req, HttpServletResponse resp) throws IOException
    {
        return true;
    }

    /**
     * Resolves the text field and describes its reference population.
     * @param index target index
     * @param pars resolved parameters
     * @param meta response metadata
     * @return text-field handle, or null with an error recorded
     */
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
     * CSV tabular export hook. The default emits a 406 JSON error.
     * @param index target Lucene index
     * @param request servlet request
     * @param response servlet response
     * @throws IOException if response writing fails
     * @throws ServletException if the error document cannot be produced
     */
    protected void csv(LuceneIndex index, HttpServletRequest request,
            HttpServletResponse response) throws IOException, ServletException
    {
        response.setStatus(406);
        ((MetaUtil)request.getAttribute(ALIX_META)).log(getClass().getSimpleName() + ": csv not implemented");
        AlixServlet.jsonError(request, response);
    }

    /**
     * CSV-escapes a field, quoting delimiters, quotes and line breaks.
     * @param s field value
     * @return escaped value
     */
    static String csvEscape(final String s) {
        if (s.indexOf(',') < 0 && s.indexOf(';') < 0 && s.indexOf('"') < 0 && s.indexOf('\n') < 0 && s.indexOf('\r') < 0) return s;
        return '"' + s.replace("\"", "\"\"") + '"';
    }

    /**
     * DOCX hook. The default emits a 406 JSON error.
     * @param index target Lucene index
     * @param request servlet request
     * @param response servlet response
     * @throws IOException if response writing fails
     * @throws ServletException if the error document cannot be produced
     */
    protected void docx(LuceneIndex index, HttpServletRequest request,
            HttpServletResponse response) throws IOException, ServletException
    {
        response.setStatus(406);
        ((MetaUtil)request.getAttribute(ALIX_META)).log(getClass().getSimpleName() + ": docx not implemented");
        AlixServlet.jsonError(request, response);
    }

    /**
     * Combines year, type and tag filters into a corpus-level query.
     * @param index target index
     * @param pars resolved parameters
     * @param meta response metadata
     * @return combined query, or null if no filter applies
     * @throws IOException if reading metadata fails
     */
    static Query filterQuery(LuceneIndex index, HttpPars pars, MetaUtil meta) throws IOException
    {
        return filterQuery(index, pars, meta, true);
    }

    /**
     * Combines metadata filters, optionally omitting the chronological filter.
     * @param index target index
     * @param pars resolved parameters
     * @param meta response metadata
     * @param withYear whether to include the year interval
     * @return combined query, or null if no filter applies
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
     * HTML fragment hook. The default emits a 406 JSON error.
     * @param index target Lucene index
     * @param request servlet request
     * @param response servlet response
     * @throws IOException if response writing fails
     * @throws ServletException if the error document cannot be produced
     */
    protected void html(LuceneIndex index, HttpServletRequest request,
            HttpServletResponse response) throws IOException, ServletException
    {
        response.setStatus(406);
        ((MetaUtil)request.getAttribute(ALIX_META)).log(getClass().getSimpleName() + ": html fragment not implemented");
        AlixServlet.jsonError(request, response);
    }

    /**
     * Structured JSON hook. The default emits a 406 JSON error.
     * @param index target Lucene index
     * @param request servlet request
     * @param response servlet response
     * @throws IOException if response writing fails
     * @throws ServletException if the error document cannot be produced
     */
    protected void json(LuceneIndex index, HttpServletRequest request,
            HttpServletResponse response) throws IOException, ServletException
    {
        response.setStatus(406);
        ((MetaUtil)request.getAttribute(ALIX_META)).log(getClass().getSimpleName() + ": json not implemented");
        AlixServlet.jsonError(request, response);
    }

    /**
     * JSON Lines hook. The default emits a 406 JSON error.
     * @param index target Lucene index
     * @param request servlet request
     * @param response servlet response
     * @throws IOException if response writing fails
     * @throws ServletException if the error document cannot be produced
     */
    protected void jsonl(LuceneIndex index, HttpServletRequest request,
            HttpServletResponse response) throws IOException, ServletException
    {
        response.setStatus(406);
        ((MetaUtil)request.getAttribute(ALIX_META)).log(getClass().getSimpleName() + ": csv not implemented");
        AlixServlet.jsonError(request, response);
    }

    /**
     * Resolves the user's lexical expression on an already selected text field.
     * Keeps the same canonical query metadata for all explorers and explicitly
     * signals bounded wildcard expansions.
     * @param fluc selected text field
     * @param pars request parameters
     * @param meta response metadata
     * @return resolved lexical tree, or null when no text query was supplied
     * @throws IOException if lexical resolution fails
     */
    static LexicalQuery lexicalQuery(final FlucText fluc, final HttpPars pars, final MetaUtil meta) throws IOException
    {
        final String q = pars.getString(Q, null);
        if (fluc == null || q == null || q.isBlank()) return null;
        final LexicalQuery query = fluc.lexicalQueryParser().parse(q);
        meta.put("queryString", query.queryString());
        if (query.truncated()) meta.put("queryTruncated", true);
        return query;
    }

    /**
     * Resolves the selected model within the current corpus's model list.
     * @param index target Lucene index
     * @param request servlet request
     * @param pars resolved parameters
     * @param meta response metadata
     * @return model path, or null with a 404 status
     * @throws IOException if model discovery fails
     */
    static Path modelPath(final LuceneIndex index, final HttpServletRequest request,
            final HttpPars pars, final MetaUtil meta) throws IOException
    {
        final List<Path> models = modelPaths(request.getServletContext(), index.name());
        final String fallback = models.isEmpty() ? null : models.getFirst().getFileName().toString();
        final String name = pars.getString("model", fallback);
        for (final Path model : models) {
            if (model.getFileName().toString().equals(name)) {
                return model;
            }
        }
        pars.response().setStatus(404);
        meta.log(name == null ? "[no vector model for " + index.name() + "]"
            : "[vector model not found: " + name + "]");
        return null;
    }

    /**
     * Discovers corpus-prefixed .bin files in the configured models directory.
     * The exact corpus filename is preferred, otherwise alphabetical order applies.
     * A missing models root disables vector tools.
     * @param context servlet context
     * @param base corpus name
     * @return model paths, default first
     * @throws IOException if model discovery fails or the root path is invalid
     */
    static List<Path> modelPaths(final ServletContext context, final String base)
            throws IOException
    {
        String value = System.getProperty(ALIX_MODELS_ROOT);
        if (value == null || value.isBlank()) {
            value = context.getInitParameter(ALIX_MODELS_ROOT);
        }
        if (value == null || value.isBlank()) return List.of();
        try {
            final Path root = Path.of(value.trim()).toAbsolutePath().normalize();
            if (!Files.isDirectory(root)) return List.of();
            if (base == null || base.isBlank() || base.equals(".") || base.equals("..")
                    || base.chars().anyMatch(c -> "/\\*?[]{}".indexOf(c) >= 0)) {
                return List.of();
            }
            final List<Path> models = Dir.ls(Dir.globNorm(base + "*.bin", root));
            models.removeIf(path -> !root.equals(path.getParent())
                || !Files.isRegularFile(path));
            final Path preferred = root.resolve(base + ".bin");
            if (models.remove(preferred)) models.add(0, preferred);
            return models;
        }
        catch (InvalidPathException e) {
            throw new IOException("Invalid " + ALIX_MODELS_ROOT, e);
        }
    }

    /**
     * Full HTML page hook. The default emits a 406 JSON error.
     * @param index target Lucene index
     * @param request servlet request
     * @param response servlet response
     * @throws IOException if response writing fails
     * @throws ServletException if the error document cannot be produced
     */
    protected void page(LuceneIndex index, HttpServletRequest request,
            HttpServletResponse response) throws IOException, ServletException
    {
        response.setStatus(406);
        ((MetaUtil)request.getAttribute(ALIX_META)).log(getClass().getSimpleName() + ": html not implemented");
        AlixServlet.jsonError(request, response);
    }

    /**
     * Rounds a serializable number to the requested fractional precision.
     * @param v value
     * @param decimals number of fractional digits
     * @return rounded value
     */
    static double round(final double v, final int decimals) {
        final double f = Math.pow(10, decimals);
        return Math.round(v * f) / f;
    }

    /**
     * Parses the request's lexical expression and builds the positional query
     * with the same slop and metadata as the other span-based operations.
     * @param index target index
     * @param pars resolved parameters
     * @param meta response metadata
     * @return positional query, or null when no usable lexical clause remains
     * @throws IOException if resolving the indexed expression fails
     */
    static SpanQuery spanQuery(final LuceneIndex index, final HttpPars pars, final MetaUtil meta) throws IOException
    {
        if (pars.getString(Q, null) == null) return null;
        final FlucText fluc = contentFluc(index, pars, meta);
        final LexicalQuery query = lexicalQuery(fluc, pars, meta);
        return spanQuery(query, pars, meta);
    }

    /**
     * Builds a positional query from an already resolved lexical expression.
     * @param query resolved tree, or null
     * @param pars resolved request parameters
     * @param meta response metadata
     * @return span query, or null when no usable clause remains
     */
    static SpanQuery spanQuery(final LexicalQuery query, final HttpPars pars, final MetaUtil meta)
    {
        if (query == null) return null;
        final int slop = pars.getInt(SLOP, SLOP_RANGE, SLOP_DEFAULT, SLOP);
        final SpanQuery span = SpanQueryBuilder.build(query, slop);
        if (span != null) meta.put("spanQuery", span.toString(query.field()));
        return span;
    }

    /**
     * Builds a union of tag filters. Unknown tags remain in the query.
     * @param index target index
     * @param pars resolved parameters
     * @param meta response metadata
     * @return tag query, or null if no tag selection or facet exists
     * @throws IOException reserved for metadata access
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
     * Selects the configured lexical keyness scorer.
     * @param pars resolved parameters
     * @return configured scorer
     */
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

    /**
     * Plain-text hook. The default emits a 406 JSON error.
     * @param index target Lucene index
     * @param request servlet request
     * @param response servlet response
     * @throws IOException if response writing fails
     * @throws ServletException if the error document cannot be produced
     */
    protected void txt(LuceneIndex index, HttpServletRequest request,
            HttpServletResponse response) throws IOException, ServletException
    {
        response.setStatus(406);
        ((MetaUtil)request.getAttribute(ALIX_META)).log(getClass().getSimpleName() + ": txt not implemented");
        AlixServlet.jsonError(request, response);
    }

    /**
     * Builds an article/chapter type filter.
     * @param index target index
     * @param pars resolved parameters
     * @return term query, or null for an absent or unsupported type
     * @throws IOException reserved for metadata access
     */
    static Query typeQuery(LuceneIndex index, HttpPars pars) throws IOException
    {
        final String type = pars.getString(TYPE, null, Set.of(ARTICLE, CHAPTER));
        if (type == null)
            return null;
        return new TermQuery(new Term(ALIX_TYPE, type));
    }

    /**
     * Loads a cached vector model and records its description.
     * @param modelPath model file
     * @param meta response metadata
     * @return vector model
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

    /**
     * Resolves the inclusive date bounds consistently for filtering and partitioning.
     * @param flucYear numeric date field, or null
     * @param pars resolved request parameters
     * @return normalized bounds, or null if no date filter applies;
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
        if (start != Integer.MIN_VALUE && end != Integer.MAX_VALUE && start > end) {
            final int tmp = end;
            end = start;
            start = tmp;
        }
        final int min = (int) flucYear.min();
        final int max = (int) flucYear.max();
        if (start == Integer.MIN_VALUE)
            start = min;
        if (end == Integer.MAX_VALUE)
            end = max;
        start = Math.max(start, min);
        end = Math.min(end, max);
        if (start == min && end == max)
            return null;
        return new int[] {start, end};
    }

    /**
     * Builds an inclusive year range query; disjoint ranges match no documents.
     * @param index target index
     * @param pars resolved parameters
     * @return range query, match-none query, or null if no filter applies
     * @throws IOException if reading numeric metadata fails
     */
    static Query yearQuery(LuceneIndex index, HttpPars pars) throws IOException
    {
        final FlucNum flucYear = index.flucNum(pars.getString(FYEAR, index.year()));
        final int[] bounds = yearBounds(flucYear, pars);
        if (bounds == null) return null;
        if (bounds[0] > bounds[1]) return new MatchNoDocsQuery("Year interval outside corpus");
        return IntField.newRangeQuery(flucYear.name(), bounds[0], bounds[1]);
    }
}

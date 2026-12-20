package com.github.oeuvres.alix.web;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.WeakHashMap;
import java.util.logging.Logger;

import org.apache.lucene.index.Term;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TopDocs;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonWriter;

import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import com.github.oeuvres.alix.lucene.LuceneIndex;
import com.github.oeuvres.alix.lucene.fluc.Fluc;
import com.github.oeuvres.alix.web.util.HttpPars;

import static com.github.oeuvres.alix.common.Names.*;
import static com.github.oeuvres.alix.web.Pars.*;

/**
 * Front controller servlet for the Alix search web API.
 *
 * <p>
 * The servlet routes requests by the first path segment after the servlet
 * mapping. The segment identifies a configured Lucene index. The optional next
 * segment identifies an operation and, optionally, an output format extension.
 * </p>
 *
 * <h2>URL forms</h2>
 * <pre>{@code
 * /                     -> list available indices
 * /{index}              -> describe one index
 * /{index}/{op}         -> operation default page
 * /{index}/{op}.csv     -> operation CSV output
 * /{index}/{op}.docx    -> operation DOCX output
 * /{index}/{op}.json    -> operation JSON output
 * /{index}/{op}.jsonl   -> operation JSON Lines output
 * /{index}/{op}.html    -> operation HTML fragment
 * }</pre>
 *
 * <h2>Index configuration</h2>
 * <p>
 * Each index may contain an {@code alix.xml} properties file, loaded at index
 * opening by {@link LuceneIndex}. Public configuration entries are exposed in
 * the root index list and individual index description. Indexing inputs and
 * private entries are excluded; computed index metadata remains authoritative.
 * </p>
 */
public class AlixServlet extends HttpServlet
{
    protected static final Gson GSON = new GsonBuilder()
        .disableHtmlEscaping()
        .serializeNulls()
        .setPrettyPrinting()
        .create();
    private static final String CONTENT_TXT = "text/plain";
    private static final String CONTENT_CSV = "text/plain";
    private static final String CONTENT_HTML = "text/html";
    private static final String CONTENT_JSON = "application/json";
    private static final String CONTENT_JSONL = "application/x-ndjson";
    private static final String ALIX_LUCENE_ROOT = "alix.lucene.root";
    private static final long POLL_MILLIS = 10_000L;
    private static final long GRACE_MILLIS = 120_000L;
    private static final Logger LOG = Logger.getLogger(AlixServlet.class.getName());
    private static final Type MAP_TYPE = new TypeToken<Map<String, Object>>(){}.getType();
    private static final long serialVersionUID = 1L;
    /** Search-time keys excluded from public metadata. */
    private static final Set<String> CONFIG_EXCLUDE = Set.of(
        "tei", "exclude", "normalizations", "expressions", "luceneroot"
    );
    /** Keys written from validated index metadata rather than raw configuration. */
    private static final Set<String> CONFIG_RESERVED = Set.of(
        "name", "label", "numDocs", "content", "docline",
        "fields", "models", "generatedAt", "servletStarted", "indexModified"
    );

    /** Resolved root directory holding one subdirectory per corpus. */
    private Path luceneRoot;
    /** Live index registry; owns loading, reload-on-swap, and unloading. */
    private IndexRegistry registry;
    /** Registered operations, keyed by URL operation name. */
    private final Map<String, Op> ops = new LinkedHashMap<>();
    /** Filtered XML properties, cached for the lifetime of each opened index. */
    private final Map<LuceneIndex, Map<String, String>> publicConfigCache = new WeakHashMap<>();
    /** Time at which this servlet instance was initialized, in epoch milliseconds. */
    private volatile long servletStartedMillis;

    /**
     * Stops the index registry, which stops scanning and closes every
     * loaded index.
     */
    @Override
    public void destroy()
    {
        if (registry != null) {
            registry.stop();
            registry = null;
        }
        synchronized (publicConfigCache) {
            publicConfigCache.clear();
        }
    }

    /**
     * Handles HTTP {@code GET} requests.
     *
     * <p>
     * Routing is performed from {@link HttpServletRequest#getPathInfo()}:
     * </p>
     *
     * <ol>
     *   <li>empty path: list all indices;</li>
     *   <li>{@code /{index}}: describe one index;</li>
     *   <li>{@code /{index}/{op}[.{format}]}: dispatch to an operation;</li>
     *   <li>unknown operation: offer the segment to the document operation;</li>
     *   <li>otherwise return a JSON 404 error.</li>
     * </ol>
     *
     * @param request HTTP request
     * @param response HTTP response
     * @throws IOException if writing the response or an operation fails
     * @throws ServletException 
     */
    @Override
    protected void doGet(
        final HttpServletRequest request,
        final HttpServletResponse response
    ) throws IOException, ServletException {
        response.setHeader("Access-Control-Allow-Origin", "*");
        response.setCharacterEncoding("UTF-8");
        response.setHeader("Cache-Control", "no-cache");
        final String generatedAt = Instant.now().toString();
        MetaUtil meta = new MetaUtil();
        meta.put("generatedAt", generatedAt);
        meta.put("servletStarted", Instant.ofEpochMilli(servletStartedMillis).toString());
        request.setAttribute(ALIX_META, meta);
        HttpPars pars = new HttpPars(request, response);
        request.setAttribute(ALIX_PARS, pars);

        final String pathInfo = pathInfo(request);
        final String[] segments = pathInfo.split("/");

        if (segments.length <= 1 || segments[1].isEmpty()) {
            listIndices(response, generatedAt);
            return;
        }

        final String indexName = segments[1];
        final LuceneIndex index = registry.get(indexName);

        if (index == null) {
            response.setStatus(404);
            meta.log("[Index not found]: " + indexName);
            jsonError(request, response);
            return;
        }
        meta.put("corpus", index.label());
        meta.put("indexModified", Instant.ofEpochMilli(index.lastModified()).toString());
        final long lastModified = Math.max(servletStartedMillis, index.lastModified());
        if (notModified(request, response, lastModified)) {
            return;
        }

        if (segments.length <= 2 || segments[2].isEmpty()) {
            describeIndex(index, response, generatedAt);
            return;
        }

        dispatchOperation(index, segments[2], request, response);
    }

    /**
     * Resolves a document by its public identifier to its current Lucene docId.
     *
     * @param index target index
     * @param docName public document identifier stored in the {@code ALIX_ID} field
     * @return the Lucene docId, or {@code -1} if no document matches
     * @throws IOException if the underlying search fails
     */
    static public int docIdByName(final LuceneIndex index, final String docName) throws IOException
    {
        if (docName == null || docName.isBlank()) return -1;
        final TopDocs topDocs = index.searcher().search(
            new TermQuery(new Term(ALIX_ID, docName)), 2);
        final ScoreDoc[] docs = topDocs.scoreDocs;
        if (docs.length < 1) {
            return -1;
        }
        if (docs.length > 1) {
            LOG.warning(docName + ": more than one document with this id in index " + index.name());
        }
        return docs[0].doc;
    }

    /**
     * Initializes the servlet.
     *
     * <p>
     * The method resolves the index root directory, starts the polling
     * {@link IndexRegistry} (which performs the initial synchronous scan),
     * registers operations, and logs the resulting index inventory.
     * </p>
     *
     * @param config servlet configuration
     * @throws ServletException if configuration resolution fails
     */
    @Override
    public void init(final ServletConfig config) throws ServletException
    {
        super.init(config);
        

        servletStartedMillis = System.currentTimeMillis();
        String dir = HttpPars.requiresInitParameter(config.getServletContext(), ALIX_LUCENE_ROOT);
        luceneRoot = Path.of(dir);
        if (!Files.isDirectory(luceneRoot)) {
            throw new ServletException(ALIX_LUCENE_ROOT + " is not a directory: " + luceneRoot);
        }
        registry = new IndexRegistry(luceneRoot, POLL_MILLIS, GRACE_MILLIS);
        registry.start();

        registerOps();

        LOG.info("Alix started: " + registry.all().size() + " index(es) from " + luceneRoot);
        for (LuceneIndex index : registry.all()) {
            LOG.info("  " + index);
        }
    }

    /**
     * Applies HTTP {@code If-Modified-Since} / {@code Last-Modified} handling.
     *
     * <p>
     * HTTP date headers have second precision. The supplied timestamp is
     * therefore rounded down to the previous second before comparison.
     * </p>
     *
     * @param request HTTP request
     * @param response HTTP response
     * @param lastModifiedMillis last modification time in milliseconds
     * @return {@code true} if the response was set to {@code 304 Not Modified}
     * @throws IOException if response header writing fails
     */
    public static boolean notModified(
        final HttpServletRequest request,
        final HttpServletResponse response,
        final long lastModifiedMillis
    ) throws IOException {
        final long lastModified = (lastModifiedMillis / 1000L) * 1000L;
        final long ifModifiedSince = request.getDateHeader("If-Modified-Since");

        if (ifModifiedSince != -1L && lastModified <= ifModifiedSince) {
            response.setStatus(HttpServletResponse.SC_NOT_MODIFIED);
            return true;
        }

        response.setDateHeader("Last-Modified", lastModified);
        return false;
    }

    /**
     * Writes the request metadata as a JSON error response.
     *
     * @param request HTTP request containing metadata and parameters
     * @param response HTTP response
     * @throws IOException if writing the response fails
     */
    static void jsonError(
        final HttpServletRequest request,
        final HttpServletResponse response
    ) throws IOException {
        response.setContentType(CONTENT_JSON);
        response.setCharacterEncoding("UTF-8");
    
        try (JsonWriter jw = AlixServlet.GSON.newJsonWriter(response.getWriter())) {
            jw.beginObject();
            jw.name("meta");
            jw.beginObject();
            MetaUtil meta = (MetaUtil)request.getAttribute(ALIX_META);
            meta.toJson(jw, (HttpPars)request.getAttribute(ALIX_PARS));
            jw.endObject();
            // error as a block better?
            jw.endObject();
        }
    }

    /**
     * Splits an operation segment into operation name and format extension.
     *
     * <p>
     * Known extensions are {@code json}, {@code jsonl}, {@code html}, and
     * {@code csv}. Unknown extensions are considered part of the operation name.
     * </p>
     *
     * @param segment raw path segment, for example {@code terms.json}
     * @return a two-element array: operation name and format, where format may
     *         be {@code null}
     */
    static String[] splitOpFormat(final String segment)
    {
        final int dot = segment.lastIndexOf('.');

        if (dot <= 0 || dot >= segment.length() - 1) {
            return new String[] { segment, null };
        }

        final String format = segment.substring(dot + 1);

        return new String[] { segment.substring(0, dot), format };
    }



    /**
     * Describes one index as JSON.
     *
     * <p>
     * Adds public XML properties to the authoritative index metadata and
     * includes the Lucene field inventory.
     * </p>
     *
     * @param index index to describe
     * @param response HTTP response
     * @param generatedAt UTC request generation timestamp
     * @throws IOException if configuration or response writing fails
     */
    private void describeIndex(
        final LuceneIndex index,
        final HttpServletResponse response,
        final String generatedAt
    ) throws IOException {
        prepareJson(response);

        try (JsonWriter jw = AlixServlet.GSON.newJsonWriter(response.getWriter())) {
            jw.setIndent("  ");
            jw.beginObject();

            jw.name("name").value(index.name());
            writePublicMetadata(jw, index, generatedAt);

            jw.name("fields");
            jw.beginObject();
            for (Fluc field : index.flucs().values()) {
                jw.name(field.name());
                GSON.toJson(field.description, MAP_TYPE, jw);
            }
            jw.endObject();

            jw.endObject();
        }
    }

    /**
     * Dispatches a routed operation.
     *
     * <p>
     * If the operation name is registered, the corresponding operation handles
     * the request. Otherwise, the document operation is offered the same segment
     * as a possible document identifier.
     * </p>
     *
     * @param index target index
     * @param segment raw operation segment
     * @param request HTTP request
     * @param response HTTP response
     * @throws IOException if dispatching or writing fails
     */
    private void dispatchOperation(
        final LuceneIndex index,
        final String segment,
        final HttpServletRequest request,
        final HttpServletResponse response
    ) throws IOException, ServletException {

        final String[] opFormat = splitOpFormat(segment);
        final String opName = opFormat[0];
        final String format = opFormat[1];

        final Op op = ops.get(opName);
        if (op != null) {
            op.dispatch(index, format, request, response);
            return;
        }
        // maybe a direct call for a document slug
        final int docId = docIdByName(index, opName);
        if (docId >= 0) {
            final Op doc = ops.get("doc");
            // transmit docid as request attribute
            request.setAttribute(DOCID, docId);
            doc.dispatch(index, format, request, response);
            return;
        }
        response.setStatus(404);
        ((MetaUtil)request.getAttribute(ALIX_META)).log("[NotFound] action unknown");
        jsonError(request, response);
    }
    
    /**
     * Lists configured indices as JSON.
     *
     * <p>
     * Each entry contains validated public metadata and all XML properties
     * not excluded by {@link #CONFIG_EXCLUDE}, {@link #CONFIG_RESERVED}, or
     * the {@code private.} prefix. The full field inventory is intentionally
     * reserved for the individual index description.
     * </p>
     *
     * @param response HTTP response
     * @param generatedAt UTC request generation timestamp
     * @throws IOException if configuration or response writing fails
     */
    private void listIndices(final HttpServletResponse response, final String generatedAt) throws IOException
    {
        prepareJson(response);

        try (JsonWriter jw = AlixServlet.GSON.newJsonWriter(response.getWriter())) {
            jw.setIndent("  ");
            jw.beginObject();

            for (LuceneIndex index : registry.all()) {
                jw.name(index.name());
                jw.beginObject();
                writePublicMetadata(jw, index, generatedAt);
                jw.endObject();
            }

            jw.endObject();
        }
    }

    /**
     * Loads and caches the public properties of one opened index.
     *
     * <p>
     * The cache uses weak keys so replaced index handles do not remain
     * referenced. Changes to {@code alix.xml} take effect when the index is
     * reopened, consistent with {@link LuceneIndex#open(Path)}.
     * </p>
     *
     * @param index opened Lucene index
     * @return immutable, alphabetically sorted public properties
     * @throws IOException if the XML configuration cannot be read
     */
    private Map<String, String> publicConfig(final LuceneIndex index) throws IOException
    {
        synchronized (publicConfigCache) {
            final Map<String, String> cached = publicConfigCache.get(index);
            if (cached != null) return cached;

            final Properties props = new Properties();
            final Path file = index.indexDir().resolve(LuceneIndex.CONFIG_NAME);
            if (Files.isRegularFile(file)) {
                try (InputStream in = Files.newInputStream(file)) {
                    props.loadFromXML(in);
                }
            }

            final Map<String, String> entries = new TreeMap<>();
            for (String key : props.stringPropertyNames()) {
                if (CONFIG_EXCLUDE.contains(key)
                    || CONFIG_RESERVED.contains(key)
                    || key.startsWith("private.")) continue;
                entries.put(key, props.getProperty(key));
            }
            final Map<String, String> result = Collections.unmodifiableMap(entries);
            publicConfigCache.put(index, result);
            return result;
        }
    }

    /**
     * Writes validated metadata followed by optional public XML properties.
     *
     * @param jw open JSON object writer
     * @param index opened Lucene index
     * @param generatedAt UTC request generation timestamp
     * @throws IOException if configuration or JSON writing fails
     */
    private void writePublicMetadata(final JsonWriter jw, final LuceneIndex index,
            final String generatedAt) throws IOException
    {
        jw.name("label").value(index.label());
        jw.name("numDocs").value(index.numDocs());
        if (index.content() != null) {
            jw.name("content").value(index.content());
        }
        if (index.docline() != null) {
            jw.name("docline").value(index.docline());
        }
        for (Map.Entry<String, String> entry : publicConfig(index).entrySet()) {
            jw.name(entry.getKey()).value(entry.getValue());
        }
        List<Path> models = List.of();
        try {
            models = Op.modelPaths(getServletContext(), index.name());
        }
        catch (IOException e) {
            LOG.warning("Cannot discover models for " + index.name() + ": " + e.getMessage());
        }
        jw.name("models").beginArray();
        for (final Path model : models) {
            jw.value(model.getFileName().toString());
        }
        jw.endArray();
        jw.name("generatedAt").value(generatedAt);
        jw.name("servletStarted").value(Instant.ofEpochMilli(servletStartedMillis).toString());
        jw.name("indexModified").value(Instant.ofEpochMilli(index.lastModified()).toString());
    }

    /**
     * Returns normalized path info.
     *
     * @param request HTTP request
     * @return request path info, or {@code "/"} when absent
     */
    private static String pathInfo(final HttpServletRequest request)
    {
        final String pathInfo = request.getPathInfo();
        return pathInfo == null ? "/" : pathInfo;
    }
    
    /**
     * Sets response headers for CSV output.
     *
     * @param response HTTP response
     */
    protected static void prepareCsv(final HttpServletResponse response)
    {
        response.setContentType(CONTENT_CSV);
        response.setCharacterEncoding("UTF-8");
    }

    /**
     * Sets response headers for docx output.
     *
     * @param response HTTP response
     */
    protected static void prepareDocx(final HttpServletResponse response)
    {
        response.setContentType(
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
    }
    
    /**
     * Sets response headers for HTML output.
     *
     * @param response HTTP response
     */
    protected static void prepareHtml(final HttpServletResponse response)
    {
        response.setContentType(CONTENT_HTML);
        response.setCharacterEncoding("UTF-8");
    }

    /**
     * Sets response headers for JSON output.
     *
     * @param response HTTP response
     */
    protected static void prepareJson(final HttpServletResponse response)
    {
        response.setContentType(CONTENT_JSON);
        response.setCharacterEncoding("UTF-8");
    }
    
    /**
     * Sets response headers for JSONL output.
     *
     * @param response HTTP response
     */
    protected static void prepareJsonl(final HttpServletResponse response)
    {
        response.setContentType(CONTENT_JSONL);
        response.setCharacterEncoding("UTF-8");
    }
    
    /**
     * Sets response headers for HTML output.
     *
     * @param response HTTP response
     */
    protected static void prepareTxt(final HttpServletResponse response)
    {
        response.setContentType(CONTENT_TXT);
        response.setCharacterEncoding("UTF-8");
    }

    /**
     * Registers all available operations.
     *
     * <p>
     * New operation classes should be added here. The map key is the URL
     * operation name.
     * </p>
     */
    private void registerOps()
    {
        ops.put("biblio", new OpBiblio());
        ops.put("chronosnips", new OpChronosnips());
        ops.put("chronoterms", new OpChronoterms());
        ops.put("cooc-profile", new OpCoocProfile());
        ops.put("doc", new OpDoc());
        ops.put("freqlist", new OpFreqlist());
        ops.put("map", new OpMap());
        ops.put("neighbors", new OpNeighbors());
        ops.put("results", new OpResults());
        ops.put("snippets", new OpSnippets());
        ops.put("suggest", new OpSuggest());
        ops.put("terms", new OpTerms());
    }


}

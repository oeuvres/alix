package com.github.oeuvres.alix.ingest;

import com.github.oeuvres.alix.util.Dir;
import com.github.oeuvres.alix.util.Report;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Flat ingest configuration loaded from an XML {@link Properties} file.
 * Relative paths and glob patterns are resolved against the configuration file.
 * The required {@code tei} property selects source files; optional {@code tei-exclude}
 * and its legacy alias {@code exclude} remove matching files before duplicate checks.
 * The required {@code luceneroot} property specifies the index root.
 * Optional properties include {@code name}, {@code label}, {@code prexslt},
 * and dictionary lists defined by {@link KeyGlob}.
 * Source order is preserved and file stems must be unique.
 */
public final class IngestConfig
{
    /** Dictionary file lists resolved relative to the configuration file. */
    public enum KeyGlob
    {
        BREVIDOTS,
        EXPRESSIONS,
        GRAMWORDS,
        HUNSPELL,
        NOISETOKENS,
        NORMALIZATIONS,
        REDUCTIONS,
        STOPWORDS,
        UCWORDS;

        /**
         * Returns the XML property key for this dictionary list.
         * @return lowercase constant name
         */
        public String key()
        {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** Required, name of the Lucene index. */
    public final String name;
    /** Required, absolute normalized index root. */
    public final Path luceneRoot;
    /** Optional preprocessing stylesheet. */
    public final Path prexslt;
    /** Source TEI globs, for information. */
    public final List<String> teiGlobs;
    /** Expanded TEI files after exclusions, in discovery order. */
    public final List<Path> teiFiles;
    /** Resolved dictionary lists. */
    private final EnumMap<KeyGlob, List<Path>> fileLists;
    /** Properties transmitted to the generated index folder. */
    public final Properties props;

    /**
     * Constructs a resolved configuration.
     * @param luceneRoot index root
     * @param name corpus name
     * @param teiGlobs inclusion patterns
     * @param teiFiles selected source files
     * @param prexslt optional stylesheet
     * @param fileLists resolved dictionary lists
     * @param props published properties
     */
    private IngestConfig(
        final Path luceneRoot,
        final String name,
        final List<String> teiGlobs,
        final List<Path> teiFiles,
        final Path prexslt,
        final EnumMap<KeyGlob, List<Path>> fileLists,
        final Properties props
    ){
        this.luceneRoot = luceneRoot;
        this.name = name;
        this.teiGlobs = Collections.unmodifiableList(teiGlobs);
        this.teiFiles = Collections.unmodifiableList(teiFiles);
        this.prexslt = prexslt;
        this.fileLists = fileLists;
        this.props = props;
    }

    /**
     * Returns resolved, existing dictionary files.
     * @param list dictionary list key
     * @return unmodifiable list, never null, possibly empty
     */
    public List<Path> files(KeyGlob list)
    {
        return fileLists.get(list);
    }

    /**
     * Loads and resolves configuration, applying exclusions before duplicate checks.
     * @param configXml XML properties file
     * @param report reporter, or null for a silent reporter
     * @return resolved configuration
     * @throws IOException on I/O failure
     * @throws IllegalArgumentException on missing required keys or invalid configuration
     */
    public static IngestConfig load(Path configXml, Report report) throws IOException
    {
        if (report == null)
            report = Report.ReportNull.INSTANCE;
        if (configXml == null)
            throw new IllegalArgumentException("configXml == null");

        Path cfg = configXml.toAbsolutePath().normalize();
        if (!Files.isRegularFile(cfg))
            throw new IllegalArgumentException("Config file not found: " + cfg);

        Path baseDir = cfg.getParent();
        if (baseDir == null)
            throw new IllegalArgumentException("Config file has no parent dir: " + cfg);

        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(cfg)) {
            props.loadFromXML(in);
        }
        String name = trimOrNull(props.getProperty("name"));
        if (name == null) name = Dir.stem(cfg);
        props.setProperty("name", name);

        String luceneRootStr = trimOrNull(props.getProperty("luceneroot"));
        if (luceneRootStr == null)
            throw new IllegalArgumentException("Missing required key: luceneroot in " + cfg);
        Path luceneRoot = Dir.resolve(baseDir, luceneRootStr);
        props.remove("luceneroot");

        Path prexslt = null;
        String prexsltStr = trimOrNull(props.getProperty("prexslt"));
        if (prexsltStr != null)
            prexslt = Dir.resolve(baseDir, prexsltStr);
        props.remove("prexslt");

        EnumMap<KeyGlob, List<Path>> fileLists = new EnumMap<>(KeyGlob.class);
        for (KeyGlob fl : KeyGlob.values()) {
            List<Path> resolved = resolveFiles(baseDir, fl.key(), lines(props, fl.key()), report);
            fileLists.put(fl, Collections.unmodifiableList(resolved));
            props.remove(fl.key());
        }

        List<String> teiLines = lines(props, "tei");
        if (teiLines.isEmpty())
            throw new IllegalArgumentException("Missing/empty required key: tei in " + cfg);

        List<String> teiGlobs = normalizeGlobs(cfg, teiLines);
        List<String> excludeLines = new ArrayList<>(lines(props, "tei-exclude"));
        excludeLines.addAll(lines(props, "exclude"));
        List<String> excludeGlobs = normalizeGlobs(cfg, excludeLines);
        props.remove("tei-exclude");
        props.remove("exclude");

        List<Path> teiFiles = expandTeiFiles(teiGlobs, excludeGlobs, report);

        if (teiFiles.isEmpty()) {
            throw new IllegalArgumentException("No TEI files found, tei:\n" + String.join("\n", teiGlobs)
            + "\ntei-exclude: " + String.join("\n", excludeGlobs) + "\n" + cfg);
        }

        return new IngestConfig(luceneRoot, name, teiGlobs, teiFiles, prexslt, fileLists, props);
    }

    /**
     * Returns a diagnostic summary of the resolved configuration.
     * @return configuration summary including corpus and dictionary paths
     */
    @Override
    public String toString()
    {
        StringBuilder sb = new StringBuilder(512);
        sb.append("IngestConfig{\n");
        sb.append("  luceneroot=").append(luceneRoot).append('\n');
        sb.append("  tei files (").append(teiFiles.size()).append(")\n");
        for (String glob : teiGlobs) {
            sb.append("    - ").append(glob).append('\n');
        }
        if (prexslt != null)
            sb.append("  prexslt=").append(prexslt).append('\n');
        for (KeyGlob fl : KeyGlob.values()) {
            appendList(sb, fl.key(), files(fl), 10);
        }
        sb.append(props);
        sb.append('}');
        return sb.toString();
    }

    /**
     * Appends a capped, counted list section.
     * @param sb destination buffer
     * @param key section label
     * @param list paths to display
     * @param maxItems maximum displayed items, or nonpositive for all
     */
    private static void appendList(StringBuilder sb, String key, List<Path> list, int maxItems)
    {
        if (list == null || list.isEmpty())
            return;
        sb.append("  ").append(key).append(" (").append(list.size()).append(")\n");
        int n = (maxItems <= 0) ? list.size() : Math.min(maxItems, list.size());
        for (int i = 0; i < n; i++) {
            sb.append("    - ").append(list.get(i)).append('\n');
        }
        if (list.size() > n) {
            sb.append("    ... +").append(list.size() - n).append('\n');
        }
    }

    /**
     * Expands source globs in order, applying exclusions before duplicate checks.
     * @param globs source inclusion patterns
     * @param excludes exclusion patterns
     * @param rep reporter for duplicate files and stems
     * @return selected absolute normalized TEI paths
     * @throws IOException if a source glob cannot be expanded
     */
    private static List<Path> expandTeiFiles(List<String> globs, List<String> excludes, Report rep) throws IOException
    {
        List<Path> out = new ArrayList<>();
        Set<Path> seen = new HashSet<>();
        Map<String, Path> stems = new HashMap<>();

        for (String glob : globs) {
            List<Path> matches = Dir.ls(glob);
            if (matches.isEmpty()) {
                rep.warn("tei glob matched no files: " + glob);
                continue;
            }
            for (String exclude : excludes) {
                Dir.exclude(matches, exclude);
            }
            for (Path p : matches) {
                Path abs = p.toAbsolutePath().normalize();
                if (!seen.add(abs)) {
                    rep.warn("Duplicate tei file (ignored repeat): " + abs);
                    continue;
                }
                String stem = Dir.stem(abs);
                Path first = stems.putIfAbsent(stem, abs);
                if (first != null) {
                    rep.error("Duplicate file stem, " + abs + " skipped, already used by " + first);
                    continue;
                }
                out.add(abs);
            }
        }
        return out;
    }

    /**
     * Reads trimmed, nonempty property lines, ignoring comments starting with '#'.
     * @param p properties
     * @param key property key
     * @return parsed lines
     */
    private static List<String> lines(Properties p, String key)
    {
        String v = p.getProperty(key);
        if (v == null)
            return Collections.emptyList();
        String[] parts = v.split("\\r\\n|\\r|\\n");
        List<String> out = new ArrayList<>();
        for (String s : parts) {
            if (s == null)
                continue;
            s = s.trim();
            if (s.isEmpty())
                continue;
            if (s.startsWith("#"))
                continue;
            out.add(s);
        }
        return out;
    }

    /**
     * Normalizes glob lines against the configuration file.
     * @param cfg configuration file
     * @param globs input patterns
     * @return normalized patterns
     * @throws IOException on path resolution failure
     */
    private static List<String> normalizeGlobs(Path cfg, List<String> globs) throws IOException
    {
        if (globs.isEmpty())
            return Collections.emptyList();
        List<String> out = new ArrayList<>(globs.size());
        for (String g : globs) {
            String norm = Dir.globNorm(g, cfg.toFile());
            if (norm != null)
                out.add(norm);
        }
        return out;
    }

    /**
     * Resolves dictionary paths, warning on missing files.
     * @param baseDir configuration directory
     * @param key property key
     * @param relOrAbsList dictionary paths
     * @param report reporter
     * @return existing dictionary files
     */
    private static List<Path> resolveFiles(Path baseDir, String key, List<String> relOrAbsList, Report report)
    {
        if (relOrAbsList.isEmpty())
            return Collections.emptyList();
        List<Path> out = new ArrayList<>(relOrAbsList.size());
        for (String s : relOrAbsList) {
            Path path = Dir.resolve(baseDir, s);
            if (!Files.isRegularFile(path)) {
                report.warn(path + " for " + key + " not exists");
                continue;
            }
            out.add(path);
        }
        return out;
    }

    /**
     * Trims a string, returning null for empty values.
     * @param s input string
     * @return trimmed string or null
     */
    private static String trimOrNull(String s)
    {
        if (s == null)
            return null;
        s = s.trim();
        return s.isEmpty() ? null : s;
    }
}

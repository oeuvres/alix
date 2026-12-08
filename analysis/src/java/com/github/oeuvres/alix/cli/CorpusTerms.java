package com.github.oeuvres.alix.cli;

import static com.github.oeuvres.alix.ingest.IngestConfig.KeyGlob.*;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.xml.transform.Templates;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.stream.StreamSource;

import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;

import com.github.oeuvres.alix.common.Upos;
import com.github.oeuvres.alix.ingest.IngestConfig;
import com.github.oeuvres.alix.lucene.analysis.fr.FrenchAnalyzer;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.LemmaAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;
import com.github.oeuvres.alix.util.Report;
import com.github.oeuvres.alix.util.Report.ReportConsole;

/**
 * Exports canonical term frequencies by UPOS from an XML corpus, without
 * building a Lucene index or applying alix.xsl. The configured prexslt is
 * applied with word2vec=true. Uses the tsv analyzer field, skips XML events
 * and applies the configured noise dictionary to the analyzed surface term.
 * Recognized non-lexical categories retain their existing grouped markers.
 * Frequencies include distinct input files and the subset named *_OCR.xml.
 * A companion -forms.tsv aggregates canonical forms independently of UPOS.
 * Empty terms remain visible as {@code [EMPTY]}.
 * An optional UTF-8 list of canonical terms enables bounded concordances.
 * TSV strings use backslash escaping for controls and literal backslashes.
 */
public final class CorpusTerms
{
    /** Maximum concordance rows for each requested canonical term. */
    private static final int MAX_HITS = 50;

    /** Source characters retained on each side of a concordance match. */
    private static final int CONTEXT = 80;

    /** Frequency key, retaining the actual upstream grammatical category. */
    private record TermPos(String term, Upos pos) {}

    /** Accumulates occurrences and distinct input files in traversal order. */
    private static final class Counts
    {
        private long occs;
        private long ocrOccs;
        private int files;
        private int ocrFiles;
        private int lastFile = -1;

        /**
         * Records an occurrence. Input files are processed sequentially, exactly once.
         * @param file zero-based input file identifier
         * @param ocr whether this input filename ends with _OCR.xml
         */
        private void add(final int file, final boolean ocr)
        {
            occs++;
            if (ocr) ocrOccs++;
            if (file != lastFile) {
                files++;
                if (ocr) ocrFiles++;
                lastFile = file;
            }
        }

        /**
         * Writes occurrence and file counts after the term (and optional UPOS).
         * @param out TSV writer
         * @throws IOException if writing fails
         */
        private void write(final BufferedWriter out) throws IOException
        {
            out.write('\t');
            out.write(Long.toString(occs));
            out.write('\t');
            out.write(Integer.toString(files));
            out.write('\t');
            out.write(Long.toString(ocrOccs));
            out.write('\t');
            out.write(Integer.toString(ocrFiles));
            out.write('\n');
        }
    }

    /** Prevents construction of this command-line utility. */
    private CorpusTerms() {}

    /**
     * Analyzes the configured corpus and exports occurrence and file frequencies
     * by term and UPOS, and independently by canonical term in a companion file.
     * Both exports are ordered by decreasing frequency, then term (and UPOS). Optionally writes
     * a separate concordance for a list of exact canonical terms.
     * @param args configuration XML path, optional frequency TSV path, and optional
     *        UTF-8 target list (one TSV-escaped canonical term per line)
     * @throws IOException if input, transformation, analysis or writing fails
     */
    public static void main(final String[] args) throws IOException
    {
        if (args.length < 1 || args.length > 3) {
            System.err.println("Usage: CorpusTerms config.xml [output.tsv [targets.txt]]");
            System.exit(1);
            return;
        }
        final Report report = new ReportConsole();
        final Path configPath = Path.of(args[0]).toAbsolutePath().normalize();
        final IngestConfig config = IngestConfig.load(configPath, report);
        final String field = "tsv";
        final Templates stylesheet = loadStylesheet(config);
        final Map<TermPos, Counts> frequencies = new HashMap<>();
        final Map<String, Counts> forms = new HashMap<>();
        final Set<Path> seen = new HashSet<>();
        int ocrFileCount = 0;
        final Path outPath = args.length >= 2 ? Path.of(args[1])
            : configPath.resolveSibling(config.name + "-" + field + "-terms.tsv");
        final Map<String, Integer> targets = new HashMap<>();
        if (args.length == 3) {
            for (String line : Files.readAllLines(Path.of(args[2]), StandardCharsets.UTF_8)) {
                if (!line.isEmpty()) targets.put(line, 0);
            }
        }
        final String stem = outPath.getFileName().toString().replaceFirst("\\.tsv$", "");
        final Path concordancePath = outPath.resolveSibling(stem + "-concordance.tsv");
        final Path formsPath = outPath.resolveSibling(stem + "-forms.tsv");

        try (FrenchAnalyzer analyzer = new FrenchAnalyzer(report);
             BufferedWriter concordance = targets.isEmpty() ? null
                 : Files.newBufferedWriter(concordancePath, StandardCharsets.UTF_8)) {
            analyzer.addNormalizations(config.files(NORMALIZATIONS));
            analyzer.addExpressions(config.files(EXPRESSIONS));
            analyzer.addBrevidots(config.files(BREVIDOTS));
            analyzer.addUcwords(config.files(UCWORDS));
            analyzer.addNoisetokens(config.files(NOISETOKENS));
            report.info(config.toString());
            if (concordance != null) {
                concordance.write("term\tupos\tsurface\tfilename\tstartOffset\tendOffset\tcontext\n");
            }
            for (Path tei : config.teiFiles) {
                // A source listed by several globs is still one input file.
                if (!seen.add(tei.toRealPath())) continue;
                final int file = seen.size() - 1;
                final boolean ocr = tei.getFileName().toString().toLowerCase(Locale.ROOT).endsWith("_ocr.xml");
                if (ocr) ocrFileCount++;
                report.info(tei.toString());
                try (Reader reader = openInput(tei, stylesheet)) {
                    // Only concordance mode needs the exact input text for excerpts.
                    final String source;
                    if (concordance == null) source = null;
                    else {
                        final StringWriter buffer = new StringWriter();
                        reader.transferTo(buffer);
                        source = buffer.toString();
                    }
                    try (TokenStream tokens = analyzer.tokenStream(field,
                            source == null ? reader : new StringReader(source))) {
                        final CharTermAttribute term = tokens.addAttribute(CharTermAttribute.class);
                        final LemmaAttribute lemma = tokens.addAttribute(LemmaAttribute.class);
                        final PosAttribute posAtt = tokens.addAttribute(PosAttribute.class);
                        final OffsetAttribute offsets = tokens.addAttribute(OffsetAttribute.class);
                        tokens.reset();
                        while (tokens.incrementToken()) {
                            final Upos pos = Upos.get(posAtt.getPos());
                            if (pos == null) {
                                throw new IllegalStateException("Invalid upstream POS: " + posAtt.getPos());
                            }
                            if (pos == Upos.XML) continue;
                            // keep 
                            // if (analyzer.noisetokens.contains(term)) continue;
                            
                            
                            final String canonical = canonicalTerm(term, lemma, pos);
                            frequencies.computeIfAbsent(new TermPos(canonical, pos), k -> new Counts()).add(file, ocr);
                            forms.computeIfAbsent(canonical, k -> new Counts()).add(file, ocr);
                            if (concordance == null) continue;
                            final String escaped = escapeTsv(canonical);
                            final Integer count = targets.get(escaped);
                            if (count == null || count >= MAX_HITS) continue;
                            writeConcordance(concordance, canonical, pos, term, tei, offsets, source);
                            targets.put(escaped, count + 1);
                        }
                        tokens.end();
                    }
                }
            }
        }
        try (BufferedWriter out = Files.newBufferedWriter(outPath, StandardCharsets.UTF_8)) {
            out.write("term\tupos\toccs\tfiles\tocr_occs\tocr_files\n");
            for (Map.Entry<TermPos, Counts> entry : frequencies.entrySet().stream()
                    .sorted(Comparator.<Map.Entry<TermPos, Counts>>comparingLong(e -> e.getValue().occs).reversed()
                        .thenComparing(e -> e.getKey().term())
                        .thenComparing(e -> e.getKey().pos().name()))
                    .toList()) {
                out.write(escapeTsv(entry.getKey().term()));
                out.write('\t');
                out.write(entry.getKey().pos().name());
                entry.getValue().write(out);
            }
        }
        try (BufferedWriter out = Files.newBufferedWriter(formsPath, StandardCharsets.UTF_8)) {
            out.write("term\toccs\tfiles\tocr_occs\tocr_files\n");
            for (Map.Entry<String, Counts> entry : forms.entrySet().stream()
                    .sorted(Comparator.<Map.Entry<String, Counts>>comparingLong(e -> e.getValue().occs).reversed()
                        .thenComparing(Map.Entry::getKey))
                    .toList()) {
                out.write(escapeTsv(entry.getKey()));
                entry.getValue().write(out);
            }
        }
        report.info(outPath + ": " + frequencies.size() + " term/UPOS pairs written");
        report.info(formsPath + ": " + forms.size() + " canonical forms written");
        report.info(seen.size() + " input files, including " + ocrFileCount + " OCR files");
        if (!targets.isEmpty()) {
            report.info(concordancePath + ": " + targets.values().stream().mapToInt(Integer::intValue).sum()
                + " concordance rows written (maximum " + MAX_HITS + " per term)");
        }
    }

    /**
     * Selects the diagnostic vocabulary entry without altering the token.
     * Recognized non-lexical categories are counted together; unresolved
     * lexical forms remain visible. Explicit dates, ordinals, references,
     * ages and quantities retain their upstream canonical representations.
     * @param term analyzed term
     * @param lemma upstream canonical lemma, possibly empty
     * @param pos resolved grammatical annotation
     * @return grouped marker or canonical lexical form
     */
    private static String canonicalTerm(final CharTermAttribute term,
        final LemmaAttribute lemma, final Upos pos)
    {
        if (term.length() == 0) return "[EMPTY]";
        if (pos.isA(Upos.PUNCT)) return "[PUNCT]";
        if (pos.isA(Upos.SYMmath)) return "[SYMmath]";
        if (pos.isA(Upos.SYM)) return "[SYM]";
        if (pos.isA(Upos.NUMword)) return "[nombre]";
        if (pos == Upos.NUM || pos.isA(Upos.NUMcard)) {
            return probableYear(term) ? "[année]" : "[chiffre]";
        }
        return lemma.isEmpty() ? term.toString() : lemma.value();
    }

    /**
     * Returns a bounded excerpt of the exact analyzer input. Long atomic spans
     * are abbreviated in the middle; offsets in the export remain unchanged.
     * @param source original or transformed XML supplied to the analyzer
     * @param start inclusive UTF-16 match offset
     * @param end exclusive UTF-16 match offset
     * @return source excerpt, or empty when offsets are outside the input
     */
    private static String context(final String source, final int start, final int end)
    {
        if (start < 0 || end < start || end > source.length()) return "";
        final int left = Math.max(0, start - CONTEXT);
        final int right = end + Math.min(CONTEXT, source.length() - end);
        if (end - start <= 2 * CONTEXT) return source.substring(left, right);
        return source.substring(left, start + CONTEXT) + "…" + source.substring(end - CONTEXT, right);
    }

    /**
     * Escapes literal backslashes and control characters without losing their identity.
     * Each encoded field occupies exactly one TSV cell on one physical line.
     * @param value unescaped field
     * @return TSV-safe field
     */
    private static String escapeTsv(final CharSequence value)
    {
        int first = 0;
        while (first < value.length()) {
            final char c = value.charAt(first);
            if (c == '\\' || Character.isISOControl(c) || c == '\u2028' || c == '\u2029') break;
            first++;
        }
        if (first == value.length()) return value.toString();
        final StringBuilder result = new StringBuilder(value.length());
        result.append(value, 0, first);
        for (int i = first; i < value.length(); i++) {
            final char c = value.charAt(i);
            switch (c) {
                case '\\' -> result.append("\\\\");
                case '\t' -> result.append("\\t");
                case '\r' -> result.append("\\r");
                case '\n' -> result.append("\\n");
                default -> {
                    if (Character.isISOControl(c) || c == '\u2028' || c == '\u2029') {
                        result.append(String.format("\\u%04x", (int) c));
                    }
                    else result.append(c);
                }
            }
        }
        return result.toString();
    }

    /**
     * Compiles the optional corpus stylesheet once.
     * @param config loaded corpus configuration
     * @return compiled stylesheet, or null if none is configured
     * @throws IOException if the stylesheet cannot be compiled
     */
    private static Templates loadStylesheet(final IngestConfig config) throws IOException
    {
        if (config.prexslt == null) return null;
        try {
            return TransformerFactory.newInstance()
                .newTemplates(new StreamSource(config.prexslt.toFile()));
        }
        catch (TransformerException e) {
            throw new IOException("Cannot compile stylesheet: " + config.prexslt, e);
        }
    }

    /**
     * Opens a source file, applying the optional stylesheet in memory.
     * Uses the same preprocessing parameter as Corpus4vecs for direct XML analysis.
     * @param tei source XML path
     * @param stylesheet compiled stylesheet, or null for direct reading
     * @return reader of original or transformed XML
     * @throws IOException if reading or transformation fails
     */
    private static Reader openInput(final Path tei, final Templates stylesheet) throws IOException
    {
        if (stylesheet == null) return Files.newBufferedReader(tei, StandardCharsets.UTF_8);
        final StringWriter buffer = new StringWriter();
        try {
            final Transformer transformer = stylesheet.newTransformer();
            transformer.setParameter("word2vec", true);
            transformer.transform(new StreamSource(tei.toFile()), new StreamResult(buffer));
        }
        catch (TransformerException e) {
            throw new IOException("Cannot transform input: " + tei, e);
        }
        return new StringReader(buffer.toString());
    }

    /**
     * Tests the same provisional year interval used for numerical projection.
     * Only four literal ASCII digits are eligible; recognized measurements,
     * references and other numerical categories are handled before this test.
     * @param term analyzed numerical form
     * @return true for a probable year between 1800 and 2099 inclusive
     */
    private static boolean probableYear(final CharSequence term)
    {
        if (term.length() != 4) return false;
        int year = 0;
        for (int i = 0; i < 4; i++) {
            final char c = term.charAt(i);
            if (c < '0' || c > '9') return false;
            year = 10 * year + c - '0';
        }
        return year >= 1800 && year <= 2099;
    }

    /**
     * Writes one sampled occurrence with its analyzed surface and source context.
     * Offsets refer to transformed input when preprocessing is enabled.
     * @param out concordance writer
     * @param canonical canonical diagnostic term
     * @param pos upstream grammatical category
     * @param surface analyzed surface term
     * @param tei source XML path
     * @param offsets token offsets in UTF-16 code units
     * @param source exact input supplied to the analyzer
     * @throws IOException if writing fails
     */
    private static void writeConcordance(final BufferedWriter out, final String canonical,
        final Upos pos, final CharSequence surface, final Path tei, final OffsetAttribute offsets,
        final String source) throws IOException
    {
        final int start = offsets.startOffset();
        final int end = offsets.endOffset();
        out.write(escapeTsv(canonical));
        out.write('\t');
        out.write(pos.name());
        out.write('\t');
        out.write(escapeTsv(surface));
        out.write('\t');
        out.write(escapeTsv(tei.toString()));
        out.write('\t');
        out.write(Integer.toString(start));
        out.write('\t');
        out.write(Integer.toString(end));
        out.write('\t');
        out.write(escapeTsv(context(source, start, end)));
        out.write('\n');
    }
}

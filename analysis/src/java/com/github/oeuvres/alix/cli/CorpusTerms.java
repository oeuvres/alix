package com.github.oeuvres.alix.cli;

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
import org.apache.lucene.analysis.tokenattributes.FlagsAttribute;

import com.github.oeuvres.alix.common.Upos;
import com.github.oeuvres.alix.ingest.IngestConfig;
import com.github.oeuvres.alix.lucene.analysis.fr.FrenchAnalyzer;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.LemmaAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;
import com.github.oeuvres.alix.util.Report;
import com.github.oeuvres.alix.util.Report.ReportConsole;

import static com.github.oeuvres.alix.lucene.analysis.tokenattributes.TokenFlags.NONWORD;

/**
 * Exports canonical term frequencies by UPOS from an XML corpus, without
 * building a Lucene index or applying alix.xsl. The configured prexslt is
 * applied with word2vec=true. Uses the tsv analyzer field, skips XML events
 * and excludes nonwords and configured noise tokens.
 * Frequencies count all canonical forms, preserving their case, and distinct input files.
 * A companion -forms.tsv aggregates forms independently of UPOS.
 * A companion -inflected.tsv counts case-folded noun forms by canonical term and UPOS.
 * A companion -capitalized.tsv counts case-preserving capital-initial forms by
 * canonical term, UPOS and sentence position. This diagnostic is independent
 * of the noun experiment and includes grammatical words.
 * TSV strings use backslash escaping for controls and literal backslashes.
 */
public final class CorpusTerms
{
    /** Frequency key, retaining the actual upstream grammatical category. */
    private record TermPos(String term, Upos pos) {}

    /** Frequency key for an observed surface form and its canonical analysis. */
    private record Inflected(String form, String term, Upos pos) {}

    /** Observed capitalized spelling, canonical analysis and sentence position. */
    private record Capitalized(Inflected entry, boolean initial) {}

    /** Accumulates occurrences and distinct input files in traversal order. */
    private static final class Counts
    {
        private long occs;
        private int files;
        private int lastFile = -1;

        /**
         * Records an occurrence. Input files are processed sequentially, exactly once.
         * @param file zero-based input file identifier
         */
        private void add(final int file)
        {
            occs++;
            if (file != lastFile) {
                files++;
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
            out.write('\n');
        }
    }

    /** Prevents construction of this command-line utility. */
    private CorpusTerms() {}

    /**
     * Analyzes the configured corpus and exports occurrence and file frequencies
     * by term and UPOS, and independently by canonical term in a companion file.
     * Also exports noun forms and a separate capitalized-form diagnostic.
     * All exports are ordered by decreasing frequency, then their lexical keys.
     * @param args configuration XML path and optional frequency TSV path
     * @throws IOException if input, transformation, analysis or writing fails
     */
    public static void main(final String[] args) throws IOException
    {
        if (args.length < 1 || args.length > 2 || (args.length > 1 && args[1].startsWith("--"))) {
            System.err.println("Usage: CorpusTerms config.xml [output.tsv]");
            System.exit(1);
            return;
        }
        final Report report = new ReportConsole();
        final Path configPath = Path.of(args[0]).toAbsolutePath().normalize();
        final IngestConfig config = IngestConfig.load(configPath, report);
        // Select the analyzer chain: tsv retains function words and lexical diagnostics.
        final String field = "tsv";
        final Templates stylesheet = loadStylesheet(config);
        final Map<TermPos, Counts> frequencies = new HashMap<>();
        final Map<String, Counts> forms = new HashMap<>();
        final Map<Inflected, Counts> inflected = new HashMap<>();
        final Map<Capitalized, Counts> capitalized = new HashMap<>();
        final Set<Path> seen = new HashSet<>();
        final Path outPath = args.length > 1 ? Path.of(args[1])
            : configPath.resolveSibling(config.name + "-" + field + "-terms.tsv");
        final String stem = outPath.getFileName().toString().replaceFirst("\\.tsv$", "");
        final Path formsPath = outPath.resolveSibling(stem + "-forms.tsv");
        final Path inflectedPath = outPath.resolveSibling(stem + "-inflected.tsv");
        final Path capitalizedPath = outPath.resolveSibling(stem + "-capitalized.tsv");

        try (FrenchAnalyzer analyzer = FrenchAnalyzer.build(config, report)) {
            report.info(config.toString());
            for (Path tei : config.teiFiles) {
                // A source listed by several globs is still one input file.
                if (!seen.add(tei.toRealPath())) continue;
                final int file = seen.size() - 1;
                report.info(tei.toString());
                try (Reader reader = openInput(tei, stylesheet)) {
                    try (TokenStream tokens = analyzer.tokenStream(field, reader)) {
                        // Surface spelling after upstream normalization, not raw XML.
                        final CharTermAttribute term = tokens.addAttribute(CharTermAttribute.class);
                        // Lemma after lemmatization and configured lexical reductions.
                        final LemmaAttribute lemma = tokens.addAttribute(LemmaAttribute.class);
                        final PosAttribute posAtt = tokens.addAttribute(PosAttribute.class);
                        // Shared token control flags, including lexical rejection.
                        final FlagsAttribute flagsAtt = tokens.addAttribute(FlagsAttribute.class);
                        tokens.reset();
                        boolean sentenceStart = true;
                        while (tokens.incrementToken()) {
                            final Upos pos = Upos.get(posAtt.getPos());
                            if (pos == null) {
                                throw new IllegalStateException("Invalid upstream POS: " + posAtt.getPos());
                            }
                            // Track sentence position before exclusions: a discarded word
                            // still consumes the initial position. Opening punctuation does not.
                            if (isSentenceBoundary(pos)) sentenceStart = true;
                            final boolean initial = sentenceStart;
                            if (pos != Upos.XML && !pos.isA(Upos.PUNCT) && term.length() != 0) {
                                sentenceStart = false;
                            }
                            // Global exclusions: change here to include rejected tokens in all exports.
                            if (pos == Upos.XML || (flagsAtt.getFlags() & NONWORD) != 0) continue;
                            // Choose the canonical vocabulary entry (see canonicalTerm below).
                            final String canonical = canonicalTerm(term, lemma, pos);
                            // Apply the configured noise list to the canonical spelling.
                            if (canonical.isEmpty() || analyzer.noisetokens.contains(canonical)) continue;

                            // Count canonical terms with and without grammatical distinctions.
                            frequencies.computeIfAbsent(new TermPos(canonical, pos), k -> new Counts()).add(file);
                            forms.computeIfAbsent(canonical, k -> new Counts()).add(file);
                            // Independent diagnostic: retain case and sentence position.
                            if (isCapitalizedLexical(term, pos)) {
                                final Inflected entry = new Inflected(term.toString(), canonical, pos);
                                capitalized.computeIfAbsent(new Capitalized(entry, initial),
                                    k -> new Counts()).add(file);
                            }
                            // Inflected export only: exclude non-lexical categories.
                            // Keep identity pairs and unresolved forms for vocabulary diagnostics.
                            // Fold case for frequency aggregation only; preserve proper names.
                            final String form = pos.isA(Upos.PROPN) ? term.toString()
                                : term.toString().toLowerCase(Locale.ROOT);
                            
                            if (term.length() != 0 
                                    && !pos.isA(Upos.PUNCT)
                                    && !pos.isA(Upos.SYM) 
                                    && !pos.isA(Upos.NUM)
                                    && !analyzer.gramwords.contains(canonical)
                                    && pos.isA(Upos.NOUN)
                            ) {
                                inflected.computeIfAbsent(new Inflected(form, canonical, pos),
                                    k -> new Counts()).add(file);
                            }
                        }
                        tokens.end();
                    }
                }
            }
        }
        try (BufferedWriter out = Files.newBufferedWriter(outPath, StandardCharsets.UTF_8)) {
            out.write("term\tupos\toccs\tfiles\n");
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
            out.write("term\toccs\tfiles\n");
            for (Map.Entry<String, Counts> entry : forms.entrySet().stream()
                    .sorted(Comparator.<Map.Entry<String, Counts>>comparingLong(e -> e.getValue().occs).reversed()
                        .thenComparing(Map.Entry::getKey))
                    .toList()) {
                out.write(escapeTsv(entry.getKey()));
                entry.getValue().write(out);
            }
        }
        try (BufferedWriter out = Files.newBufferedWriter(inflectedPath, StandardCharsets.UTF_8)) {
            out.write("form\tlemma\tupos\toccs\tfiles\n");
            for (Map.Entry<Inflected, Counts> entry : inflected.entrySet().stream()
                    .sorted(Comparator.<Map.Entry<Inflected, Counts>>comparingLong(e -> e.getValue().occs).reversed()
                        .thenComparing(e -> e.getKey().form())
                        .thenComparing(e -> e.getKey().term())
                        .thenComparing(e -> e.getKey().pos().name()))
                    .toList()) {
                final Inflected key = entry.getKey();
                writeInflectedKey(out, key);
                entry.getValue().write(out);
            }
        }
        try (BufferedWriter out = Files.newBufferedWriter(capitalizedPath, StandardCharsets.UTF_8)) {
            out.write("form\tlemma\tupos\tinitial\toccs\tfiles\n");
            for (Map.Entry<Capitalized, Counts> entry : capitalized.entrySet().stream()
                    .sorted(Comparator.<Map.Entry<Capitalized, Counts>>comparingLong(e -> e.getValue().occs).reversed()
                        .thenComparing(e -> e.getKey().entry().form())
                        .thenComparing(e -> e.getKey().entry().term())
                        .thenComparing(e -> e.getKey().entry().pos().name())
                        .thenComparing(e -> e.getKey().initial()))
                    .toList()) {
                final Capitalized key = entry.getKey();
                writeInflectedKey(out, key.entry());
                out.write('\t');
                out.write(Boolean.toString(key.initial()));
                entry.getValue().write(out);
            }
        }
        report.info(capitalizedPath + ": " + capitalized.size() + " capitalized analyses written");
        report.info(inflectedPath + ": " + inflected.size() + " form/term/UPOS triples written");
        report.info(outPath + ": " + frequencies.size() + " term/UPOS pairs written");
        report.info(formsPath + ": " + forms.size() + " canonical forms written");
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
        // Group non-lexical tokens under diagnostic markers instead of literal spellings.
        if (term.length() == 0) return "[EMPTY]";
        if (pos.isA(Upos.PUNCT)) return "[PUNCT]";
        // Test specific subcategories before their parent categories.
        if (pos.isA(Upos.SYMmath)) return "[SYMmath]";
        if (pos.isA(Upos.SYM)) return "[SYM]";
        if (pos.isA(Upos.NUMword)) return "[nombre]";
        if (pos == Upos.NUM || pos.isA(Upos.NUMcard)) {
            return probableYear(term) ? "[année]" : "[chiffre]";
        }
        // Preserve case; fall back to the surface form when no lemma is available.
        return lemma.isEmpty() ? term.toString() : lemma.value();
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
     * Tests for a capital-initial lexical form, including unresolved words.
     * @param term analyzed surface spelling
     * @param pos resolved grammatical category
     * @return true for a capital-initial form outside non-lexical categories
     */
    private static boolean isCapitalizedLexical(final CharSequence term, final Upos pos)
    {
        if (term.length() == 0 || pos.isA(Upos.PUNCT) || pos.isA(Upos.SYM)
                || pos.isA(Upos.NUM)) return false;
        final int first = Character.codePointAt(term, 0);
        return Character.isUpperCase(first) || Character.isTitleCase(first);
    }

    /**
     * Tests the sentence boundaries used by the POS tagging filter.
     * @param pos observed grammatical category
     * @return true at a sentence or structural boundary
     */
    private static boolean isSentenceBoundary(final Upos pos)
    {
        return pos == Upos.PUNCTsent || pos == Upos.PUNCTpara
            || pos == Upos.PUNCTsection || pos == Upos.PUNCTstruct;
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
     * Writes the common spelling, canonical term and UPOS columns.
     * @param out TSV writer
     * @param key analyzed form
     * @throws IOException if writing fails
     */
    private static void writeInflectedKey(final BufferedWriter out, final Inflected key)
        throws IOException
    {
        out.write(escapeTsv(key.form()));
        out.write('\t');
        out.write(escapeTsv(key.term()));
        out.write('\t');
        out.write(key.pos().name());
    }

}

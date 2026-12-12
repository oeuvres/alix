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
import org.apache.lucene.analysis.tokenattributes.KeywordAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;

import com.github.oeuvres.alix.common.Upos;
import com.github.oeuvres.alix.ingest.IngestConfig;
import com.github.oeuvres.alix.lucene.analysis.fr.FrenchAnalyzer;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.LemmaAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.ProbAttribute;
import com.github.oeuvres.alix.util.Char;
import com.github.oeuvres.alix.util.LemmaLexicon;
import com.github.oeuvres.alix.util.Report;
import com.github.oeuvres.alix.util.Report.ReportConsole;

import static com.github.oeuvres.alix.lucene.analysis.tokenattributes.TokenFlags.*;

/**
 * Exports canonical term frequencies by UPOS from an XML corpus, without
 * building a Lucene index or applying alix.xsl. The configured prexslt is
 * applied with word2vec=true. Uses the tsv analyzer field, skips XML events
 * and excludes nonwords and configured noise tokens.
 * Frequencies count capitalized canonical forms and distinct input files.
 * With --sentence-start, counts only analyzed capital-initial forms at
 * sentence starts whose original source spelling has a lowercase lemma mapping.
 * In this mode the original source spelling is exported, regardless of final case.
 * A companion -forms.tsv aggregates forms independently of UPOS.
 * An optional UTF-8 corpus-pivots.txt beside the configuration file enables
 * bounded concordances, including POS probabilities, regardless of capitalization.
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
     * Both exports are ordered by decreasing frequency, then term (and UPOS). Optionally writes
     * a separate concordance for exact canonical or source terms, optionally qualified by POS.
     * @param args configuration XML path, optional --sentence-start switch,
     *        optional frequency TSV path, and optional UTF-8 target list
     *        (one TSV-escaped exported or original term per line, optionally followed by a tab and UPOS);
     *        defaults to corpus-pivots.txt beside the XML configuration
     * @throws IOException if input, transformation, analysis or writing fails
     */
    public static void main(final String[] args) throws IOException
    {
        final boolean sentenceInitialOnly = args.length >= 2 && "--sentence-start".equals(args[1]);
        final int firstOptional = sentenceInitialOnly ? 2 : 1;
        if (args.length < 1 || args.length > firstOptional + 2) {
            System.err.println("Usage: CorpusTerms config.xml [--sentence-start] [output.tsv [targets.txt]]");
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
        final Path outPath = args.length > firstOptional ? Path.of(args[firstOptional])
            : configPath.resolveSibling(config.name + "-" + field + "-terms"
                + (sentenceInitialOnly ? "-sentence-start" : "") + ".tsv");
        final Map<String, Integer> targets = new HashMap<>();
        final boolean explicitPivots = args.length > firstOptional + 1;
        final Path pivotsPath = explicitPivots ? Path.of(args[firstOptional + 1])
            : configPath.resolveSibling("corpus-pivots.txt");
        if (explicitPivots || Files.isRegularFile(pivotsPath)) {
            for (String line : Files.readAllLines(pivotsPath, StandardCharsets.UTF_8)) {
                if (!line.isBlank()) targets.put(line, 0);
            }
        }
        final String stem = outPath.getFileName().toString().replaceFirst("\\.tsv$", "");
        final Path concordancePath = outPath.resolveSibling(stem + "-concordance.tsv");
        final Path formsPath = outPath.resolveSibling(stem + "-forms.tsv");

        try (FrenchAnalyzer analyzer = FrenchAnalyzer.build(config, report);
             BufferedWriter concordance = targets.isEmpty() ? null
                 : Files.newBufferedWriter(concordancePath, StandardCharsets.UTF_8)) {
            report.info(config.toString());
            if (concordance != null) {
                concordance.write("term\tupos\tprob\tsurface\tfilename\tstartOffset\tendOffset\tcontext\toriginal\tsentenceStart\tcanonical\n");
            }
            for (Path tei : config.teiFiles) {
                // A source listed by several globs is still one input file.
                if (!seen.add(tei.toRealPath())) continue;
                final int file = seen.size() - 1;
                report.info(tei.toString());
                try (Reader reader = openInput(tei, stylesheet)) {
                    // Only diagnostic modes need the exact input text.
                    final String source;
                    if (concordance == null && !sentenceInitialOnly) source = null;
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
                        final ProbAttribute probAtt = tokens.addAttribute(ProbAttribute.class);
                        final OffsetAttribute offsets = tokens.addAttribute(OffsetAttribute.class);
                        final KeywordAttribute keywordAtt = tokens.addAttribute(KeywordAttribute.class);
                        /** Shared token control flags, including lexical rejection. */
                        final FlagsAttribute flagsAtt = tokens.addAttribute(FlagsAttribute.class);
                        tokens.reset();
                        boolean sentenceStart = true;
                        while (tokens.incrementToken()) {
                            final Upos pos = Upos.get(posAtt.getPos());
                            if (pos == null) {
                                throw new IllegalStateException("Invalid upstream POS: " + posAtt.getPos());
                            }
                            // Track boundaries before any vocabulary exclusions.
                            final boolean boundary = isSentenceBoundary(pos);
                            if (boundary) sentenceStart = true;
                            final boolean lexical = !boundary && pos != Upos.XML
                                && pos.base() != Upos.PUNCT && term.length() != 0;
                            final boolean atSentenceStart = sentenceStart && lexical;
                            if (lexical) sentenceStart = false;

                            if (pos == Upos.XML) continue;
                            boolean nonword = (flagsAtt.getFlags() & NONWORD) != 0;
                            if (nonword) continue;
                            final String finalCanonical = canonicalTerm(term, lemma, pos);
                            final String canonical;
                            if (sentenceInitialOnly) {
                                if (keywordAtt.isKeyword()) continue;
                                if (!atSentenceStart) continue;
                                final String original = original(source, offsets);
                                if (!isCapitalizedLexicalForm(original, analyzer.lemmaLexicon)) {
                                    continue;
                                }
                                canonical = original;
                            }
                            else {
                                canonical = finalCanonical;
                            }
                            if (canonical.isEmpty()) continue;
                            if (analyzer.noisetokens.contains(finalCanonical)) continue;

                            if (sentenceInitialOnly || Char.isUpperCase(canonical.charAt(0))) {
                                frequencies.computeIfAbsent(new TermPos(canonical, pos), k -> new Counts()).add(file);
                                forms.computeIfAbsent(canonical, k -> new Counts()).add(file);
                            }
                            if (concordance == null) continue;
                            final String escaped = escapeTsv(canonical);
                            final String qualified = escaped + "\t" + pos.name();
                            String key = qualified;
                            if (!targets.containsKey(key)) {
                                final String raw = escapeTsv(original(source, offsets));
                                final String rawQualified = raw + "\t" + pos.name();
                                if (targets.containsKey(rawQualified)) key = rawQualified;
                                else key = targets.containsKey(escaped) ? escaped : raw;
                            }
                            final Integer count = targets.get(key);
                            if (count == null || count >= MAX_HITS) continue;
                            writeConcordance(concordance, canonical, pos, probAtt.getProb(),
                                term, tei, offsets, source, atSentenceStart, finalCanonical);
                            targets.put(key, count + 1);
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
        report.info(outPath + ": " + frequencies.size() + " term/UPOS pairs written");
        report.info(formsPath + ": " + forms.size() + " canonical forms written");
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
     * Tests an analyzed capital-initial form against the complete lemma lexicon.
     * A mapping is required: interned lemma strings alone are not evidence of
     * membership as an inflected form. Proper-name protection is not consulted.
     * @param term analyzed form
     * @param lexicon complete lemma lexicon
     * @return true if the capital-initial source spelling has a registered lowercase lemma mapping
     */
    private static boolean isCapitalizedLexicalForm(final CharSequence term,
        final LemmaLexicon lexicon)
    {
        return term.length() != 0 && Char.isUpperOrTitleCase(term.charAt(0))
            && lexicon.lemmaId(term.toString().toLowerCase(Locale.ROOT)) >= 0;
    }

    /**
     * Tests the same sentence boundary events as LemmaFilter.
     * @param pos upstream grammatical category
     * @return true if the next lexical token starts a sentence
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
     * Reads the exact source span for a token using existing UTF-16 offsets.
     * This is the analyzer input, after any configured preprocessing.
     * @param source analyzer input text
     * @param offsets existing token offsets
     * @return raw source span, or an empty string for invalid offsets
     */
    private static String original(final String source, final OffsetAttribute offsets)
    {
        final int start = offsets.startOffset();
        final int end = offsets.endOffset();
        return source == null || start < 0 || end < start || end > source.length()
            ? "" : source.substring(start, end);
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
     * @param prob POS probability carried by the analyzed token
     * @param surface analyzed surface term
     * @param tei source XML path
     * @param offsets token offsets in UTF-16 code units
     * @param source exact input supplied to the analyzer
     * @param sentenceStart whether this token begins a sentence
     * @param finalCanonical final canonical representation
     * @throws IOException if writing fails
     */
    private static void writeConcordance(final BufferedWriter out, final String canonical,
        final Upos pos, final double prob, final CharSequence surface, final Path tei,
        final OffsetAttribute offsets,
        final String source, final boolean sentenceStart, final String finalCanonical) throws IOException
    {
        final int start = offsets.startOffset();
        final int end = offsets.endOffset();
        out.write(escapeTsv(canonical));
        out.write('\t');
        out.write(pos.name());
        out.write('\t');
        out.write(Double.toString(prob));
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
        out.write('\t');
        out.write(escapeTsv(original(source, offsets)));
        out.write('\t');
        out.write(Boolean.toString(sentenceStart));
        out.write('\t');
        out.write(escapeTsv(finalCanonical));
        out.write('\n');
    }
}

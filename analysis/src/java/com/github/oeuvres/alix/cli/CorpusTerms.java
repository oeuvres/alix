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
import java.util.HashMap;
import java.util.Map;

import javax.xml.transform.Templates;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.stream.StreamSource;

import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;

import com.github.oeuvres.alix.common.Upos;
import com.github.oeuvres.alix.ingest.IngestConfig;
import com.github.oeuvres.alix.lucene.analysis.fr.FrenchAnalyzer;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.LemmaAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;
import com.github.oeuvres.alix.util.Report;
import com.github.oeuvres.alix.util.Report.ReportConsole;

/**
 * Exports the vocabulary of an XML corpus as a UTF-8 frequency list.
 * Each source file is optionally transformed by the configured prexslt and
 * analyzed directly, without building a Lucene index or applying alix.xsl.
 * Counts canonical lemmas (or terms when no lemma is available), grouping
 * recognized punctuation, symbols and cardinal numbers. No CleanupFilter or
 * lexical exclusion dictionary is applied. Empty tokens remain visible as
 * {@code [EMPTY]} for diagnosis.
 */
public final class CorpusTerms
{
    /** Prevents construction of this command-line utility. */
    private CorpusTerms() {}

    /**
     * Analyzes the configured corpus and writes a TSV with term and occurrence counts,
     * ordered by decreasing frequency and then alphabetically.
     * @param args configuration XML path, optionally followed by an output TSV path;
     *        defaults to {@code <name>-<field>-terms.tsv} beside the configuration
     * @throws IOException if input, transformation, analysis or writing fails
     */
    public static void main(final String[] args) throws IOException
    {
        if (args.length < 1 || args.length > 2) {
            System.err.println("Usage: CorpusTerms config.xml [output.tsv]");
            System.exit(1);
            return;
        }
        final Report report = new ReportConsole();
        final Path configPath = Path.of(args[0]).toAbsolutePath().normalize();
        final IngestConfig config = IngestConfig.load(configPath, report);
        final String field = "tsv";
        final Templates stylesheet = loadStylesheet(config);
        final Map<String, Long> frequencies = new HashMap<>();
        final Path outPath = args.length == 2 ? Path.of(args[1])
            : configPath.resolveSibling(config.name + "-" + field + "-terms.tsv");

        try (FrenchAnalyzer analyzer = new FrenchAnalyzer(report)) {
            analyzer.addNormalizations(config.files(NORMALIZATIONS));
            analyzer.addExpressions(config.files(EXPRESSIONS));
            analyzer.addBrevidots(config.files(BREVIDOTS));
            analyzer.addUcwords(config.files(UCWORDS));
            analyzer.addNoisetokens(config.files(NOISETOKENS));
            report.info(config.toString());

            for (Path tei : config.teiFiles) {
                report.info(tei.toString());
                try (Reader reader = openInput(tei, stylesheet);
                     TokenStream tokens = analyzer.tokenStream(field, reader)) {
                    final CharTermAttribute term = tokens.addAttribute(CharTermAttribute.class);
                    final LemmaAttribute lemma = tokens.addAttribute(LemmaAttribute.class);
                    final PosAttribute posAtt = tokens.addAttribute(PosAttribute.class);
                    tokens.reset();
                    while (tokens.incrementToken()) {
                        final Upos pos = Upos.get(posAtt.getPos());
                        if (pos == null) {
                            throw new IllegalStateException("Invalid upstream POS: " + posAtt.getPos());
                        }
                        if (pos == Upos.XML) continue;
                        // filter known noise
                        if (analyzer.noisetokens.contains(term)) continue;
                        frequencies.merge(canonicalTerm(term, lemma, pos), 1L, Long::sum);
                    }
                    tokens.end();
                }
            }
        }
        try (BufferedWriter out = Files.newBufferedWriter(outPath, StandardCharsets.UTF_8)) {
            out.write("term\toccs\n");
            for (Map.Entry<String, Long> entry : frequencies.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed()
                        .thenComparing(Map.Entry.comparingByKey()))
                    .toList()) {
                out.write(entry.getKey());
                out.write('\t');
                out.write(Long.toString(entry.getValue()));
                out.write('\n');
            }
        }
        report.info(outPath + ": " + frequencies.size() + " terms written");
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
}

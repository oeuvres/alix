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
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.ParaAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;
import com.github.oeuvres.alix.util.Report;
import com.github.oeuvres.alix.util.Report.ReportConsole;

/**
 * Exports paragraph-based Word2Vec training sequences or debug sequences
 * retaining surface forms, punctuation, symbols and source filenames.
 * The optional prexslt configuration property transforms training input only.
 */
public final class Corpus4vecs
{
    /** Minimum number of emitted tokens in a training sequence. */
    private static final int MIN_TOKENS = 5;

    /** Prevents construction of this command-line utility. */
    private Corpus4vecs() {}

    /**
     * Exports the configured corpus. Word2Vec is the default mode.
     * @param args configuration XML path, output text path, and optional
     *        {@code --debug} or {@code --word2vec}
     * @throws IOException if input, analysis or writing fails
     */
    public static void main(final String[] args) throws IOException
    {
        if (args.length < 2 || args.length > 3 || (args.length == 3
                && !"--debug".equals(args[2]) && !"--word2vec".equals(args[2]))) {
            System.err.println("Usage: Corpus4vecs config.xml output.txt [--debug|--word2vec]");
            System.exit(1);
            return;
        }
        final boolean debug = args.length == 3 && "--debug".equals(args[2]);
        final String field = debug ? "debug" : "word2vec";
        final Report report = new ReportConsole();
        final Path configPath = Path.of(args[0]).toAbsolutePath().normalize();
        final IngestConfig config = IngestConfig.load(configPath, report);
        final Templates stylesheet = debug ? null : loadStylesheet(config, report);
        if (debug) report.info("Word2Vec XSLT: skipped in debug mode");
        try (FrenchAnalyzer analyzer = new FrenchAnalyzer(report)) {
            analyzer.addNormalizations(config.files(NORMALIZATIONS));
            analyzer.addExpressions(config.files(EXPRESSIONS));
            analyzer.addGramwords(config.files(GRAMWORDS));
            analyzer.addNoisetokens(config.files(NOISETOKENS));
            analyzer.addBrevidots(config.files(BREVIDOTS));
            analyzer.addUcwords(config.files(UCWORDS));
            report.info(config.toString());
            
            Path outPath = Path.of(args[1] + field + ".txt");
            try (BufferedWriter out = Files.newBufferedWriter(outPath, StandardCharsets.UTF_8)) {
                for (Path tei : config.teiFiles) {
                    report.info(tei.toString());
                    if (debug) {
                        out.write("#" + tei.getFileName());
                        out.newLine();
                    }
                    try (Reader reader = openInput(tei, stylesheet);
                         TokenStream tokens = analyzer.tokenStream(field, reader)) {
                        writeSequences(tokens, out, debug);
                    }
                }
            }
        }
    }

    /**
     * Compiles the optional training-only stylesheet once for the corpus.
     * @param config loaded corpus configuration
     * @param report diagnostic sink
     * @return compiled stylesheet, or null if none is configured
     * @throws IOException if the stylesheet cannot be compiled
     */
    private static Templates loadStylesheet(final IngestConfig config, final Report report)
        throws IOException
    {
        final Path path = config.prexslt;
        if (path == null) {
            report.info("Word2Vec XSLT: none configured (prexslt)");
            return null;
        }
        if (!Files.isRegularFile(path)) {
            throw new IOException("Word2Vec XSLT not found: " + path);
        }
        try {
            final Templates stylesheet = TransformerFactory.newInstance().newTemplates(new StreamSource(path.toFile()));
            report.info("Word2Vec XSLT loaded: " + path);
            return stylesheet;
        }
        catch (TransformerException e) {
            throw new IOException("Cannot compile Word2Vec stylesheet: " + path, e);
        }
    }

    /**
     * Opens the source XML, applying the optional training stylesheet in memory.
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
            throw new IOException("Cannot transform Word2Vec input: " + tei, e);
        }
        return new StringReader(buffer.toString());
    }

    /**
     * Writes Word2Vec sequences, discarding short and numeric-only sequences and collapsing
     * consecutive identical numeric markers.
     * @param tokens analyzed input stream
     * @param out destination writer
     * @throws IOException if analysis or writing fails
     */
    static void writeSequences(final TokenStream tokens, final BufferedWriter out) throws IOException
    {
        writeSequences(tokens, out, false);
    }

    /**
     * Writes one sequence per eligible prose unit. Debug mode retains punctuation,
     * symbols and numeric-only sequences within prose. Training mode keeps
     * lexical sequences of at least five emitted tokens and collapses adjacent
     * identical numeric markers within the same paragraph.
     * @param tokens analyzed input stream
     * @param out destination writer
     * @param debug whether to retain diagnostic tokens and sequences
     * @throws IOException if analysis or writing fails
     */
    static void writeSequences(final TokenStream tokens, final BufferedWriter out,
        final boolean debug) throws IOException
    {
        final CharTermAttribute term = tokens.addAttribute(CharTermAttribute.class);
        if (!tokens.hasAttribute(ParaAttribute.class)) {
            throw new IllegalStateException("Analyzer does not provide ParaAttribute");
        }
        final ParaAttribute paraAtt = tokens.getAttribute(ParaAttribute.class);
        final PosAttribute posAtt = tokens.addAttribute(PosAttribute.class);
        final StringBuilder line = new StringBuilder();
        String previousNumber = null;
        boolean lexical = false;
        int count = 0;
        int previousPara = 0;
        tokens.reset();
        while (tokens.incrementToken()) {
            final Upos pos = Upos.get(posAtt.getPos());
            if (pos == null) throw new IllegalStateException("Invalid POS: " + posAtt.getPos());
            final int para = paraAtt.getPara();
            if (para != previousPara) {
                flush(line, out, debug || (lexical && count >= MIN_TOKENS));
                lexical = false;
                count = 0;
                previousNumber = null;
                previousPara = para;
            }
            if (para == 0 || pos == Upos.XML || term.length() == 0) continue;
            if (pos == Upos.PUNCTsent) {
                previousNumber = null;
                // Synthetic block and blank-line delimiters are not text.
                if (term.charAt(0) == '¶' || term.charAt(0) == '↵') continue;
            }
            if (!debug && (pos.base() == Upos.PUNCT || pos.base() == Upos.SYM)) continue;
            final String value = term.toString().replace(' ', '_');
            final boolean numeric = pos.base() == Upos.NUM || pos == Upos.NOUNage
                || pos == Upos.NOUNqty;
            final boolean marker = numeric && value.startsWith("[") && value.endsWith("]");
            if (!debug && marker && value.equals(previousNumber)) continue;
            previousNumber = marker ? value : null;
            if (!marker) lexical = true;
            if (line.length() != 0) line.append(' ');
            line.append(value);
            count++;
        }
        tokens.end();
        flush(line, out, debug || (lexical && count >= MIN_TOKENS));
    }

    /**
     * Writes an accepted nonempty sequence and clears the buffer.
     * @param line accumulated sequence
     * @param out destination writer
     * @param accept whether to write the sequence
     * @throws IOException if writing fails
     */
    private static void flush(final StringBuilder line, final BufferedWriter out,
        final boolean accept) throws IOException
    {
        if (accept && line.length() != 0) {
            out.write(line.toString());
            out.newLine();
            out.newLine();
        }
        line.setLength(0);
    }
}

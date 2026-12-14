package com.github.oeuvres.alix.cli;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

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
 * Exports canonical Word2Vec training sequences, one prose paragraph per line.
 * The word2vec analyzer owns lexical selection and normalization; this class
 * only assembles sequences from its projected tokens. The configured prexslt,
 * when present, is applied with word2vec=true before analysis.
 */
public final class Corpus4vecs
{
    /** A training sequence needs at least two tokens to supply a context pair. */
    private static final int MIN_TOKENS = 2;

    /** Prevents construction of this command-line utility. */
    private Corpus4vecs() {}

    /**
     * Exports the configured corpus to the specified UTF-8 text file.
     * Each physical source file is processed at most once.
     * @param args configuration XML path and output text path
     * @throws IOException if input, analysis or writing fails
     */
    public static void main(final String[] args) throws IOException
    {
        if (args.length != 2) {
            System.err.println("Usage: Corpus4vecs config.xml output.txt");
            System.exit(1);
            return;
        }
        final Report report = new ReportConsole();
        final Path configPath = Path.of(args[0]).toAbsolutePath().normalize();
        final IngestConfig config = IngestConfig.load(configPath, report);
        final Templates stylesheet = loadStylesheet(config, report);
        final Set<Path> seen = new HashSet<>();
        try (FrenchAnalyzer analyzer = FrenchAnalyzer.build(config, report);
             BufferedWriter out = Files.newBufferedWriter(Path.of(args[1]), StandardCharsets.UTF_8)) {
            report.info(config.toString());
            for (Path tei : config.teiFiles) {
                if (!seen.add(tei.toRealPath())) continue;
                report.info(tei.toString());
                try (Reader reader = openInput(tei, stylesheet);
                     TokenStream tokens = analyzer.tokenStream("word2vec", reader)) {
                    writeSequences(tokens, out);
                }
            }
        }
    }

    /**
     * Appends one canonical token, replacing internal whitespace runs with
     * underscores so a compound remains one Word2Vec vocabulary entry.
     * @param line current paragraph sequence
     * @param term canonical token emitted by the analyzer
     */
    private static void appendTerm(final StringBuilder line, final CharSequence term)
    {
        if (line.length() != 0) line.append(' ');
        boolean space = false;
        for (int i = 0; i < term.length(); i++) {
            final char c = term.charAt(i);
            if (Character.isWhitespace(c) || Character.isSpaceChar(c)) {
                if (!space) line.append('_');
                space = true;
            }
            else {
                line.append(c);
                space = false;
            }
        }
    }

    /**
     * Writes an accepted nonempty paragraph and clears its buffer.
     * @param line accumulated sequence
     * @param out destination writer
     * @param accept whether the paragraph supplies lexical context
     * @throws IOException if writing fails
     */
    private static void flush(final StringBuilder line, final BufferedWriter out,
        final boolean accept) throws IOException
    {
        if (accept) {
            out.write(line.toString());
            out.newLine();
        }
        line.setLength(0);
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
     * Writes training paragraphs from the final, cleaned word2vec stream.
     * Paragraph zero is outside prose. Adjacent identical numerical markers
     * are collapsed within each paragraph. Sequences with fewer than two tokens
     * or containing only numbers and placeholders are discarded.
     * @param tokens projected word2vec token stream
     * @param out destination writer
     * @throws IOException if analysis or writing fails
     */
    static void writeSequences(final TokenStream tokens, final BufferedWriter out) throws IOException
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
            final int para = paraAtt.getPara();
            if (para != previousPara) {
                flush(line, out, lexical && count >= MIN_TOKENS);
                lexical = false;
                count = 0;
                previousNumber = null;
                previousPara = para;
            }
            if (para == 0 || term.length() == 0) continue;
            final Upos pos = Upos.get(posAtt.getPos());
            if (pos == null) throw new IllegalStateException("Invalid POS: " + posAtt.getPos());
            final boolean numeric = pos.base() == Upos.NUM || pos == Upos.NOUNage
                || pos == Upos.NOUNqty || pos == Upos.ADJord;
            final boolean marker = term.length() > 2 && term.charAt(0) == '['
                && term.charAt(term.length() - 1) == ']';
            if (numeric && marker) {
                final String value = term.toString();
                if (value.equals(previousNumber)) continue;
                previousNumber = value;
            }
            else {
                previousNumber = null;
            }
            if (!numeric && !marker) lexical = true;
            appendTerm(line, term);
            count++;
        }
        tokens.end();
        flush(line, out, lexical && count >= MIN_TOKENS);
    }
}

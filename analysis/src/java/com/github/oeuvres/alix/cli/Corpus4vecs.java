package com.github.oeuvres.alix.cli;

import static com.github.oeuvres.alix.ingest.IngestConfig.KeyGlob.*;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;

import com.github.oeuvres.alix.common.Upos;
import com.github.oeuvres.alix.ingest.IngestConfig;
import com.github.oeuvres.alix.lucene.analysis.fr.FrenchAnalyzer;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.BoundaryAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;
import com.github.oeuvres.alix.util.Report;
import com.github.oeuvres.alix.util.Report.ReportConsole;

/**
 * Exports the configured corpus as Word2Vec training sequences or as debug
 * sequences retaining surface forms, punctuation, symbols and source filenames.
 */
public final class Corpus4vecs
{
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
        final IngestConfig config = IngestConfig.load(Path.of(args[0]), report);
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
                        out.newLine();
                        out.write("#" + tei.getFileName());
                        out.newLine();
                    }
                    try (Reader reader = Files.newBufferedReader(tei, StandardCharsets.UTF_8);
                         TokenStream tokens = analyzer.tokenStream(field, reader)) {
                        writeSequences(tokens, out, debug);
                    }
                }
            }
        }
    }

    /**
     * Writes Word2Vec sequences, discarding numeric-only sequences and collapsing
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
     * Writes sequences with boundaries preceding their carrying token. Debug
     * mode retains punctuation, symbols and numeric-only sequences without
     * collapsing repeated tokens. Training mode keeps lexical sequences only.
     * @param tokens analyzed input stream
     * @param out destination writer
     * @param debug whether to retain diagnostic tokens and sequences
     * @throws IOException if analysis or writing fails
     */
    static void writeSequences(final TokenStream tokens, final BufferedWriter out,
        final boolean debug) throws IOException
    {
        final CharTermAttribute term = tokens.addAttribute(CharTermAttribute.class);
        final BoundaryAttribute boundary = tokens.addAttribute(BoundaryAttribute.class);
        final PosAttribute posAtt = tokens.addAttribute(PosAttribute.class);
        final StringBuilder line = new StringBuilder();
        String previousNumber = null;
        boolean lexical = false;
        tokens.reset();
        while (tokens.incrementToken()) {
            final Upos pos = Upos.get(posAtt.getPos());
            if (pos == null) throw new IllegalStateException("Invalid POS: " + posAtt.getPos());
            if (boundary.getBoundary() != BoundaryAttribute.NONE) {
                flush(line, out, debug || lexical);
                previousNumber = null;
                lexical = false;
            }
            if (pos == Upos.XML || pos == Upos.PUNCTpara || pos == Upos.PUNCTsection
                    || pos == Upos.PUNCTstruct || term.length() == 0) continue;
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
        }
        tokens.end();
        flush(line, out, debug || lexical);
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
        }
        line.setLength(0);
    }
}

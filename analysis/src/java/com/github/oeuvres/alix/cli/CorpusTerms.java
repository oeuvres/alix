package com.github.oeuvres.alix.cli;

import static com.github.oeuvres.alix.ingest.IngestConfig.KeyGlob.*;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.TransformerException;

import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.TermFrequencyAttribute;
import org.xml.sax.SAXException;

import com.github.oeuvres.alix.common.Names;
import com.github.oeuvres.alix.ingest.AlixDocument;
import com.github.oeuvres.alix.ingest.AlixDocument.AlixField;
import com.github.oeuvres.alix.ingest.AlixDocument.FieldType;
import com.github.oeuvres.alix.ingest.IngestConfig;
import com.github.oeuvres.alix.ingest.TeiIngester;
import com.github.oeuvres.alix.lucene.analysis.fr.FrenchAnalyzer;
import com.github.oeuvres.alix.util.Report;
import com.github.oeuvres.alix.util.Report.ReportConsole;

/**
 * Exports the frequency list of a configured corpus without building a Lucene
 * index. Uses the ingestion transformations and the final token stream of the
 * configured content field. Counts occurrences across all field values, without
 * document frequency. Corpus-specific noise dictionaries are deliberately not
 * loaded, so candidate noise terms remain visible for inspection.
 */
public final class CorpusTerms
{
    /** Prevents construction of this command-line utility. */
    private CorpusTerms() {}

    /**
     * Writes a UTF-8 frequency list next to the configuration file, named
     * {@code <name>-<field>-terms.tsv}.
     * @param args path to the corpus configuration XML
     * @throws IOException if configuration, analysis or output fails
     * @throws TransformerException if a stylesheet cannot be compiled
     * @throws SAXException if XML parsing or document analysis fails
     * @throws ParserConfigurationException if the XML parser cannot be created
     */
    public static void main(final String[] args)
        throws IOException, TransformerException, SAXException, ParserConfigurationException
    {
        if (args.length != 1) {
            System.err.println("Usage: TermAnalyzer config.xml");
            System.exit(1);
            return;
        }
        final Path cfgPath = Path.of(args[0]).toAbsolutePath().normalize();
        final Report report = new ReportConsole();
        final IngestConfig cfg = IngestConfig.load(cfgPath, report);
        final String field = cfg.props.getProperty("content", Names.CONTENT);
        final Path output = cfgPath.resolveSibling(cfg.name + "-" + field + "-terms.tsv");
        final Map<String, Long> frequencies = new HashMap<>();

        try (FrenchAnalyzer analyzer = new FrenchAnalyzer(report)) {
            analyzer.addNormalizations(cfg.files(NORMALIZATIONS));
            analyzer.addExpressions(cfg.files(EXPRESSIONS));
            analyzer.addStopwords(cfg.files(STOPWORDS));
            analyzer.addStopwords(cfg.files(GRAMWORDS));
            // analyzer.addStopwords(cfg.files(NOISETOKENS));
            analyzer.addGramwords(cfg.files(GRAMWORDS));
            // analyzer.addNoisetokens(cfg.files(NOISETOKENS));
            analyzer.addBrevidots(cfg.files(BREVIDOTS));
            analyzer.addUcwords(cfg.files(UCWORDS));
            report.info(cfg.toString());

            // TODO
        }
        report.info(output + ": " + frequencies.size() + " terms");
    }

}

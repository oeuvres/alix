package com.github.oeuvres.alix.cli;

import com.github.oeuvres.alix.common.Names;
import com.github.oeuvres.alix.ingest.IngestConfig;
import com.github.oeuvres.alix.ingest.TeiIngester;
import com.github.oeuvres.alix.lucene.analysis.fr.FrenchAnalyzer;
import com.github.oeuvres.alix.lucene.terms.HunspellCompiler;
import com.github.oeuvres.alix.util.Report;
import com.github.oeuvres.alix.util.Report.ReportConsole;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.TransformerException;

import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.search.Sort;
import org.apache.lucene.search.SortField;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.xml.sax.SAXException;

/**
 * Indexes a configured TEI corpus and publishes its Lucene index with
 * the field-specific Hunspell and stopword sidecars.
 */
public final class CorpusIngester
{
    /** Prevents construction of this command-line utility. */
    private CorpusIngester()
    {
    }

    /**
     * Indexes the configured corpus, creates sidecars, and publishes the staged index.
     * @param args configuration XML path
     * @throws IOException if a resource or index cannot be read or written
     * @throws TransformerException if XML transformation fails
     * @throws SAXException if XML parsing fails
     * @throws ParserConfigurationException if the XML parser cannot be configured
     */
    public static void main(String[] args) throws IOException, TransformerException, SAXException, ParserConfigurationException
    {
        if(args.length < 1) {
            System.out.println("Required argument: corpus-properties.xml");
            System.exit(1);
        }
        Path configPath = Path.of(args[0]);
        Report report = new ReportConsole();
        IngestConfig config = IngestConfig.load(configPath, report);
        try (FrenchAnalyzer analyzer = FrenchAnalyzer.build(config, report)) {
            report.info(config.toString());
            IndexWriterConfig iwc = new IndexWriterConfig(analyzer);
            iwc.setIndexSort(new Sort(
                new SortField("year", SortField.Type.INT, false, Integer.MAX_VALUE),
                new SortField(Names.ALIX_ID, SortField.Type.STRING, false, SortField.STRING_LAST)
            ));
            TeiIngester ingester = new TeiIngester(report);
            Path staged = ingester.ingest(config, iwc);
            hunspell(config, staged, report);
            String field = config.props.getProperty("content", "content");
            stopwords(analyzer.stopwords(), staged, field, report);
            stopwords(analyzer.stopwords(), staged, "word2vec", report);
            ingester.publish(config);
        }
    }

    /**
     * Compiles the field-restricted Hunspell sidecars after ingestion. The index is reopened frozen at
     * {@code indexPath}; the word sources are the global French pair from the classpath followed by
     * the corpus dics declared under the config {@code hunspell} key; the field is the config
     * {@code content} key. Output is {@code <field>.dic} / {@code <field>.aff} inside the index directory,
     * pruned to the field's indexed terms.
     *
     * @param cfg       resolved ingest configuration
     * @param indexPath Lucene index directory (the staged one, before publication)
     * @param report    reporter for the kept count
     * @throws IOException on directory, resource, or write failure
     */
    private static void hunspell(IngestConfig cfg, Path indexPath, Report report) throws IOException
    {
        String field = cfg.props.getProperty("content", "content");
        List<Path> customs = cfg.files(IngestConfig.KeyGlob.HUNSPELL);
        InputStream[] dics = new InputStream[customs.size() + 1];
        try (Directory dir = FSDirectory.open(indexPath);
                IndexReader reader = DirectoryReader.open(dir);
                InputStream aff = resource("/com/github/oeuvres/alix/fr/fr-alix.aff")) {
            try {
                dics[0] = resource("/com/github/oeuvres/alix/fr/fr-alix.dic");
                for (int i = 0; i < customs.size(); i++) {
                    dics[i + 1] = Files.newInputStream(customs.get(i));
                }
                int kept = HunspellCompiler.compile(reader, field, aff, dir, dics);
                report.info(field + ".dic: " + kept + " entries kept");
            } finally {
                for (InputStream dic : dics) {
                    if (dic != null) dic.close();
                }
            }
        }
    }

    /**
     * Writes the effective analyzer stopword set beside the Lucene index.
     *
     * <p>
     * Output is {@code <field>.stop}, encoded as UTF-8 with one stopword per
     * line. Entries are sorted to make the sidecar deterministic. A temporary
     * sibling file is replaced atomically when the file system supports it.
     * </p>
     *
     * @param stopwords effective stopword set used by the analyzer
     * @param indexPath Lucene index directory
     * @param field indexed field name
     * @param report reporter for the written count
     * @throws IOException if the sidecar cannot be written or replaced
     */
    private static void stopwords(
        final CharArraySet stopwords,
        final Path indexPath,
        final String field,
        final Report report
    ) throws IOException
    {
        final List<String> words = new ArrayList<>(stopwords.size());
        for (final Object value : stopwords) {
            words.add(
                value instanceof char[] chars
                    ? new String(chars)
                    : value.toString()
            );
        }
        words.sort(String::compareTo);

        final String content = words.isEmpty()
            ? ""
            : String.join("\n", words) + "\n";
        final Path path = indexPath.resolve(field + ".stop");
        final Path temp = Files.createTempFile(
            indexPath,
            field + ".",
            ".stop.tmp"
        );

        try {
            Files.writeString(temp, content, StandardCharsets.UTF_8);
            try {
                Files.move(
                    temp,
                    path,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                );
            }
            catch (AtomicMoveNotSupportedException e) {
                Files.move(
                    temp,
                    path,
                    StandardCopyOption.REPLACE_EXISTING
                );
            }
        }
        finally {
            Files.deleteIfExists(temp);
        }

        report.info(field + ".stop: " + words.size() + " entries written");
    }

    /**
     * Opens a classpath resource, failing loudly rather than returning null.
     *
     * @param name root-relative resource name
     * @return an open stream, the caller's to close
     * @throws IOException when the resource is absent from the classpath
     */
    private static InputStream resource(String name) throws IOException
    {
        InputStream in = CorpusIngester.class.getResourceAsStream(name);
        if (in == null) {
            throw new IOException("Classpath resource not found: " + name);
        }
        return in;
    }
}

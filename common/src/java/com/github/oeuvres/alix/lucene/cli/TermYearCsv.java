package com.github.oeuvres.alix.lucene.cli;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.MultiTerms;
import org.apache.lucene.index.PostingsEnum;
import org.apache.lucene.index.Terms;
import org.apache.lucene.index.TermsEnum;
import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.util.BytesRef;

import com.github.oeuvres.alix.lucene.LuceneIndex;
import com.github.oeuvres.alix.lucene.fluc.FlucNum;
import com.github.oeuvres.alix.lucene.fluc.FlucText;
import com.github.oeuvres.alix.lucene.output.SeriesData;

/**
 * Exports the complete term-by-year occurrence and document frequency matrices
 * of an Alix index, together with the annual reference population.
 *
 * <p>The year axis, live-document selection and reference token counts use the
 * same Alix APIs as chronological analysis. No lexical or frequency filter is
 * applied. Terms without dated occurrences have all-zero rows. The matrices
 * are written in one postings traversal after loading the reference statistics.
 * Working memory is proportional to the number of years, not the vocabulary size.
 * Both TSV files are UTF-8 and have identical headers and row order.
 * The first two data rows, {@code [FREQ]} and {@code [DOCS]}, contain the
 * annual reference population. Lexical forms are quoted when necessary.</p>
 *
 * <p>Usage: {@code TermYearCsv indexDir outputDir [textField] [yearField]}.
 * Omitted fields use the index configuration. Existing output TSV files are
 * replaced. Lucene is opened read-only; Alix may build missing side statistics.</p>
 */
public final class TermYearCsv
{
    /** Prevents instantiation of this command-line utility. */
    private TermYearCsv() {}

    /**
     * Writes both lexical matrices with their annual reference population rows.
     * @param index open Alix index (remains owned by the caller)
     * @param outputDir directory for the two TSV files
     * @param textField tokenized text field
     * @param yearField integer chronological field
     * @throws IOException if index access or output fails
     * @throws IllegalArgumentException if the fields do not support the export
     */
    public static void export(final LuceneIndex index, final Path outputDir,
            final String textField, final String yearField) throws IOException
    {
        Path freqPath = outputDir.resolve(index.name() + "-" + textField + "-year-freq.tsv");
        Path docsPath = outputDir.resolve(index.name() + "-" + textField + "-year-docs.tsv");
        
        final FlucText text = index.flucText(textField);
        if (text == null) {
            throw new IllegalArgumentException("Not a tokenized text field: " + textField);
        }
        final FlucNum year = index.flucNum(yearField);
        if (year == null) {
            throw new IllegalArgumentException("Not a numeric year field: " + yearField);
        }
        final IndexReader reader = index.reader();
        final Terms terms = MultiTerms.getTerms(reader, textField);
        if (terms == null || !terms.hasFreqs()) {
            throw new IllegalArgumentException("No indexed frequencies for field: " + textField);
        }

        final TermsEnum reserved = terms.iterator();
        if (reserved.seekExact(new BytesRef("[FREQ]")) || reserved.seekExact(new BytesRef("[DOCS]"))) {
            throw new IllegalArgumentException("The text field contains a reserved reference row name");
        }

        final SeriesData data = year.seriesData();
        data.distribute(text.termStats(), null);
        Files.createDirectories(outputDir);
        try (BufferedWriter freq = Files.newBufferedWriter(freqPath,StandardCharsets.UTF_8);
                BufferedWriter docs = Files.newBufferedWriter(docsPath,StandardCharsets.UTF_8)) {
            writeHeader(freq, data);
            writeHeader(docs, data);

            final long[] counts = new long[data.length()];
            final long[] documents = new long[data.length()];
            final long[] referenceCheck = new long[data.length()];
            final TermsEnum iterator = terms.iterator();
            PostingsEnum postings = null;
            for (BytesRef term = iterator.next(); term != null; term = iterator.next()) {
                Arrays.fill(counts, 0L);
                Arrays.fill(documents, 0L);
                postings = iterator.postings(postings, PostingsEnum.FREQS);
                for (int docId = postings.nextDoc(); docId != DocIdSetIterator.NO_MORE_DOCS;
                        docId = postings.nextDoc()) {
                    // index() returns -1 for deleted or undated documents.
                    final int bin = data.index(docId);
                    if (bin < 0 || data.tokens()[bin] <= 0) continue;
                    final int n = postings.freq();
                    counts[bin] += n;
                    documents[bin]++;
                    referenceCheck[bin] += n;
                }
                final String form = term.utf8ToString();
                writeRow(freq, form, counts);
                writeRow(docs, form, documents);
            }
            // Diagnose inconsistencies without changing the reference used by the servlet.
            for (int bin = 0; bin < data.length(); bin++) {
                if (referenceCheck[bin] != data.tokens()[bin]) {
                    System.err.printf("Year %d: summed postings %d != reference tokens %d%n",
                            data.min() + bin, referenceCheck[bin], data.tokens()[bin]);
                }
            }
        }
    }

    /**
     * Opens a configured index and exports its term-year tables.
     * @param args index directory, output directory, optional text and year fields
     * @throws IOException if index access or output fails
     * @throws IllegalArgumentException if the argument count or fields are invalid
     */
    public static void main(final String[] args) throws IOException
    {
        if (args.length == 0 || (args.length == 1 && "--help".equals(args[0]))) {
            System.out.println("Usage: TermYearCsv indexDir outputDir [textField] [yearField]");
            return;
        }
        if (args.length < 2 || args.length > 4) {
            throw new IllegalArgumentException("Expected indexDir outputDir [textField] [yearField]");
        }
        try (LuceneIndex index = LuceneIndex.open(Path.of(args[0]))) {
            final String textField = args.length >= 3 ? args[2] : index.content();
            final String yearField = args.length == 4 ? args[3] : index.year();
            export(index, Path.of(args[1]), textField, yearField);
        }
    }

    /**
     * Writes a matrix header and the two annual reference rows.
     * @param out TSV writer
     * @param data chronological axis
     * @throws IOException if writing fails
     */
    private static void writeHeader(final BufferedWriter out, final SeriesData data) throws IOException
    {
        out.write("form");
        for (int bin = 0; bin < data.length(); bin++) {
            out.write('\t');
            out.write(Integer.toString(data.min() + bin));
        }
        out.write('\n');
        writeRow(out, "[FREQ]", data.tokens());
        writeRow(out, "[DOCS]", Arrays.stream(data.docs()).asLongStream().toArray());
    }

    /**
     * Writes one lexical form (quoted when necessary) followed by integer counts.
     * @param out TSV writer
     * @param form indexed lexical form
     * @param counts counts by year, in header order
     * @throws IOException if writing fails
     */
    private static void writeRow(final BufferedWriter out, final String form,
            final long[] counts) throws IOException
    {
        if (form.indexOf('\t') >= 0 || form.indexOf('\n') >= 0
                || form.indexOf('\r') >= 0 || form.indexOf('"') >= 0) {
            out.write('"');
            out.write(form.replace("\"", "\"\""));
            out.write('"');
        }
        else {
            out.write(form);
        }
        for (final long count : counts) {
            out.write('\t');
            out.write(Long.toString(count));
        }
        out.write('\n');
    }
}

package com.github.oeuvres.alix.lucene.snippets;

import java.io.IOException;
import java.util.Objects;

import com.github.oeuvres.alix.lucene.output.SeriesData;
import com.github.oeuvres.alix.lucene.snippets.SpanWalker.SnippetsConsumer;

/**
 * Distributes merged snippet counts and matching documents into one series.
 * A complete {@link SpanWalker} traversal delivers each matching document once;
 * this consumer must not be reused to collect the same documents again into
 * the same series. It does not collect token counts or scores.
 */
public class HistoSnippets implements SnippetsConsumer
{
    private final SeriesData data;
    private final int[] contexts;
    private final int[] docs;

    /**
     * Creates a consumer for one series of the supplied accumulator.
     *
     * @param data shared numeric axis
     * @param series destination series, created by data
     * @throws IllegalArgumentException if the series does not belong to data
     * @throws NullPointerException if data or series is null
     */
    public HistoSnippets(final SeriesData data, final SeriesData.Series series)
    {
        this.data = Objects.requireNonNull(data);
        Objects.requireNonNull(series);
        if (!data.series().contains(series)) {
            throw new IllegalArgumentException("Series does not belong to the accumulator");
        }
        contexts = series.ensureContexts();
        docs = series.docs();
    }

    /**
     * Adds the number of merged snippets in a matching document and counts the
     * document once if it has at least one snippet and a valid coordinate.
     *
     * @param docId global document id
     * @param snippets completed snippets for this document
     * @throws IOException required by the consumer interface
     * @throws ArithmeticException if a context count exceeds the integer range
     */
    @Override
    public void docSnippets(final int docId, final DocSnippets snippets) throws IOException
    {
        final int bin = data.index(docId);
        if (bin < 0) return;
        final int count = snippets.count();
        if (count <= 0) return;
        contexts[bin] = Math.addExact(contexts[bin], count);
        docs[bin]++;
    }
}

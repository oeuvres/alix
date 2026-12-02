package com.github.oeuvres.alix.lucene.terms;

import java.io.Closeable;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.BitSet;
import java.util.Objects;
import java.util.function.IntConsumer;

import org.apache.lucene.index.FieldInfo;
import org.apache.lucene.index.FieldInfos;
import org.apache.lucene.index.IndexOptions;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.PostingsEnum;
import org.apache.lucene.index.Terms;
import org.apache.lucene.index.TermsEnum;
import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.util.BytesRef;

import com.github.oeuvres.alix.util.IOUtil;
import com.github.oeuvres.alix.util.NumWriter;
import com.github.oeuvres.alix.util.Report;

/**
 * Forward positional rail for one Lucene field, built from the inverted-index postings.
 * <p>
 * Maps each {@code (docId, position)} to a single {@code termId}, where {@code termId} is assigned
 * by a {@link TermLexicon} built from the same index snapshot.
 * </p>
 * <h2>Physical layout</h2>
 * <p>
 * Two native-endian files are produced under the side directory:
 * </p>
 * <ul>
 * <li><b>{@code <field>.rail.dat}</b> — flat {@code int[]} of term ids, concatenated document by
 * document; may exceed 2&nbsp;GB.</li>
 * <li><b>{@code <field>.rail.idx}</b> — {@code long[maxDoc + 1]} of <em>byte</em> offsets into the
 * data file; {@code idx[d]} is the byte position where the rail of document {@code d} starts.
 * The index does not contain source character offsets.</li>
 * </ul>
 * <p>
 * For document {@code d}, the slice is:
 * </p>
 *
 * <pre>{@code
 * long base = idx[d];
 * int len = (int) ((idx[d + 1] - idx[d]) / Integer.BYTES);
 * int termId = dat.get(JAVA_INT, base + p * 4L);
 * }</pre>
 *
 * <h2>Index requirements</h2>
 * <p>
 * The source field must be indexed with positions
 * ({@link IndexOptions#DOCS_AND_FREQS_AND_POSITIONS} or higher). Term vectors are not used.
 * </p>
 * <h2>Semantic contract</h2>
 * <p>
 * Exactly one term id per position slot. Position gaps and unfilled slots are stored as
 * {@link #NO_TERM}. Stacked tokens ({@code positionIncrement == 0}, synonym or lemma stacks) are
 * not supported: a duplicate slot write during {@link #build} aborts the build with an
 * {@link IllegalStateException}.
 * </p>
 * <h2>Build strategy</h2>
 * <p>
 * Two passes over the inverted-index postings:
 * </p>
 * <ol>
 * <li>One pass (via {@link TermStats#docWidths}) to compute each document's width and size the
 * offset table.</li>
 * <li>One pass, term by term, writing each {@code termId} at its {@code (docId, position)} slot
 * through a read-write mapping of the data file. Writes follow term order, so they are scattered
 * across the file: the build runs at memory speed while the data file fits in the operating system
 * page cache, and becomes disk-bound beyond.</li>
 * </ol>
 * <h2>Memory mapping and I/O</h2>
 * <p>
 * On {@link #open}, both files are mapped as {@link MemorySegment}s owned by one
 * {@link Arena#ofShared() shared Arena}. Pages are demand-faulted by the operating system; no data
 * is loaded eagerly. The shared arena makes concurrent reads valid and, when closed, deterministically
 * unmaps both files without reflective cleaner access.
 * </p>
 * <h2>Lifecycle</h2>
 * <p>
 * Call {@link #close()} when finished. After close all accessors are invalid.
 * </p>
 *
 * @see TermLexicon
 */
public final class TermRail implements Closeable
{
    /** Sentinel value stored at position gaps and unfilled slots. */
    public static final int NO_TERM = 0;

    private final Arena arena;
    private final MemorySegment dat;
    private final int docCount;
    private final String field;
    private final MemorySegment idx;
    private final Path sideDir;
    private final long totalPositions;

    /**
     * Creates an opened rail backed by arena-owned mapped segments.
     *
     * @param sideDir directory containing the rail files
     * @param field indexed field name covered by this rail
     * @param docCount number of documents represented
     * @param totalPositions total number of position slots across all documents
     * @param arena shared arena owning both mappings
     * @param dat mapped {@code <field>.rail.dat} segment
     * @param idx mapped {@code <field>.rail.idx} segment
     */
    private TermRail(
        final Path sideDir,
        final String field,
        final int docCount,
        final long totalPositions,
        final Arena arena,
        final MemorySegment dat,
        final MemorySegment idx
    ) {
        this.sideDir = sideDir;
        this.field = field;
        this.docCount = docCount;
        this.totalPositions = totalPositions;
        this.arena = arena;
        this.dat = dat;
        this.idx = idx;
    }

    /**
     * Builds the term-id rail for the given field and writes it to disk.
     * <p>
     * Produces {@code <field>.rail.dat} and {@code <field>.rail.idx} under {@code sideDir}, written to
     * temporary paths first and renamed atomically on success. On failure all temporary and final files
     * are deleted.
     * </p>
     *
     * @param reader index reader; field must be indexed with positions
     * @param sideDir directory for the output files
     * @param field indexed field name
     * @param lexicon term lexicon mapping terms to dense ids; id {@link #NO_TERM} is reserved
     * @param report progress reporter; {@code null} accepted, mapped to a no-op reporter
     * @throws IOException on I/O failure
     * @throws IllegalArgumentException if the field is absent or not indexed with positions
     * @throws IllegalStateException if a document has stacked tokens, a position outside its width,
     * or a term is absent from {@code lexicon}
     * @throws NullPointerException if {@code reader}, {@code sideDir}, {@code field}, or
     * {@code lexicon} is {@code null}
     */
    public static void build(
        final IndexReader reader,
        final Path sideDir,
        final String field,
        final TermLexicon lexicon,
        Report report
    )
        throws IOException {
        Objects.requireNonNull(reader, "reader");
        Objects.requireNonNull(sideDir, "sideDir");
        Objects.requireNonNull(field, "field");
        Objects.requireNonNull(lexicon, "lexicon");
        if (report == null)
            report = Report.ReportNull.INSTANCE;

        final FieldInfo fi = FieldInfos.getMergedFieldInfos(reader).fieldInfo(field);
        if (fi == null || fi.getIndexOptions().compareTo(IndexOptions.DOCS_AND_FREQS_AND_POSITIONS) < 0) {
            throw new IllegalArgumentException("field \"" + field + "\" is not indexed with positions");
        }

        final Path idxFinal = idxPath(sideDir, field);
        IOUtil.ensureAbsent(idxFinal);
        final Path idxTmp = IOUtil.tmpPath(idxFinal);
        IOUtil.deleteIfExists(idxTmp);

        final int maxDoc = reader.maxDoc();
        final BitSet liveDocs = TermStats.liveDocs(reader);
        final int[] docWidths = TermStats.docWidths(reader, field, report);

        final long[] offsets = new long[maxDoc + 1];
        long totalBytes = 0L;
        for (int docId = 0; docId < maxDoc; docId++) {
            if (docWidths[docId] <= 0 || !liveDocs.get(docId)) {
                docWidths[docId] = 0;
            }
            offsets[docId] = totalBytes;
            totalBytes += (long) docWidths[docId] * Integer.BYTES;
        }
        offsets[maxDoc] = totalBytes;

        try (NumWriter offsetsWriter = NumWriter.open(idxTmp, (long) offsets.length * Long.BYTES)) {
            offsetsWriter.put(0L, offsets, 0, offsets.length);
        }

        final Path datFinal = datPath(sideDir, field);
        IOUtil.ensureAbsent(datFinal);
        final Path datTmp = IOUtil.tmpPath(datFinal);
        IOUtil.deleteIfExists(datTmp);

        // Arena declared last, closed first: unmapped before the channel closes and the file is moved.
        try (FileChannel channel = FileChannel.open(datTmp,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.READ, StandardOpenOption.WRITE);
                Arena buildArena = Arena.ofConfined()) {
            if (totalBytes > 0) {
                final MemorySegment rail = channel.map(FileChannel.MapMode.READ_WRITE, 0L, totalBytes, buildArena);
                rail.fill((byte) 0); // every slot NO_TERM (== 0), gaps included
                for (final LeafReaderContext leaf : reader.leaves()) {
                    final Terms terms = leaf.reader().terms(field);
                    if (terms == null)
                        continue;
                    final TermsEnum termsEnum = terms.iterator();
                    PostingsEnum postings = null;
                    BytesRef term;
                    while ((term = termsEnum.next()) != null) {
                        final int termId = lexicon.id(term);
                        if (termId <= NO_TERM) {
                            throw new IllegalStateException(
                                    "term absent from lexicon: \"" + term.utf8ToString()
                                            + "\" (lexicon and reader must come from the same index snapshot)");
                        }
                        postings = termsEnum.postings(postings, PostingsEnum.POSITIONS);
                        for (int doc = postings.nextDoc(); doc != DocIdSetIterator.NO_MORE_DOCS; doc = postings.nextDoc()) {
                            final int docId = leaf.docBase + doc;
                            final int docWidth = docWidths[docId];
                            if (docWidth == 0)
                                continue; // deleted at build time
                            final long base = offsets[docId];
                            final int freq = postings.freq();
                            for (int i = 0; i < freq; i++) {
                                final int pos = postings.nextPosition();
                                if (pos < 0 || pos >= docWidth) {
                                    throw new IllegalStateException(
                                            "position out of range: docId=" + docId + ", pos=" + pos + ", docWidth="
                                                    + docWidth + ", term=" + term.utf8ToString());
                                }
                                final long at = base + (long) pos * Integer.BYTES;
                                final int existing = rail.get(ValueLayout.JAVA_INT_UNALIGNED, at);
                                if (existing != NO_TERM) {
                                    throw new IllegalStateException(
                                            "stacked token at docId=" + docId + ", pos=" + pos + ": existing termId="
                                                    + existing + ", new termId=" + termId + ", new term="
                                                    + term.utf8ToString());
                                }
                                rail.set(ValueLayout.JAVA_INT_UNALIGNED, at, termId);
                            }
                        }
                    }
                }
                rail.force();
            }
        }

        try {
            IOUtil.moveTemp(datTmp, datFinal);
            IOUtil.moveTemp(idxTmp, idxFinal);
        } catch (IOException | RuntimeException e) {
            IOUtil.deleteIfExists(datTmp);
            IOUtil.deleteIfExists(idxTmp);
            IOUtil.deleteIfExists(datFinal);
            IOUtil.deleteIfExists(idxFinal);
            throw e;
        }
    }

    /**
     * Releases both memory-mapped rail files by closing their shared arena.
     * <p>
     * After this method returns, all accessors on this instance are invalid. Idempotency is not
     * guaranteed.
     * </p>
     */
    @Override
    public void close()
    {
        arena.close();
    }

    /**
     * Copies all position slots of one document into a caller-provided array.
     * <p>
     * The copy preserves {@link #NO_TERM} gap slots. The destination may be larger than the document;
     * only indices {@code [0, docLength)} are written. This method resolves the document base offset
     * once, making it suitable for algorithms that need a complete positional document rail in a tight
     * loop.
     * </p>
     *
     * @param docId Lucene doc id in {@code [0, docCount)}
     * @param destination destination array with capacity at least {@link #docLength(int)}
     * @return number of copied position slots
     * @throws IllegalArgumentException if {@code docId} is out of range or the destination is too small
     * @throws NullPointerException if {@code destination} is {@code null}
     */
    public int copyDocument(
        final int docId,
        final int[] destination
    ) {
        Objects.requireNonNull(destination, "destination");
        checkDocId(docId);
        final long base = offset(docId);
        final int docLen = (int) ((offset(docId + 1) - base) / Integer.BYTES);
        if (destination.length < docLen) {
            throw new IllegalArgumentException(
                "destination too small: length=" + destination.length + ", docLen=" + docLen);
        }
        for (int position = 0; position < docLen; position++) {
            destination[position] = dat.get(
                ValueLayout.JAVA_INT_UNALIGNED,
                base + (long) position * Integer.BYTES);
        }
        return docLen;
    }

    /**
     * Returns the number of documents represented by this rail.
     *
     * @return document count, equal to {@code IndexReader.maxDoc()} at build time
     */
    public int docCount() {
        return docCount;
    }

    /**
     * Returns the slot count for one document. May include {@link #NO_TERM} gap slots.
     *
     * @param docId Lucene doc id in {@code [0, docCount)}
     * @return slot count, {@code 0} for documents without the field or marked deleted at build time
     * @throws IllegalArgumentException if {@code docId} is out of range
     */
    public int docLength(
        final int docId
    ) {
        checkDocId(docId);
        return (int) ((offset(docId + 1) - offset(docId)) / Integer.BYTES);
    }

    /**
     * Tests whether both rail files for the given field exist as regular files. Presence check only;
     * does not validate sizes, offsets, or modification times.
     *
     * @param sideDir directory containing the rail files
     * @param field indexed field name
     * @return {@code true} if both files exist as regular files
     * @throws NullPointerException if {@code sideDir} or {@code field} is {@code null}
     */
    public static boolean exists(
        final Path sideDir,
        final String field
    ) {
        Objects.requireNonNull(sideDir, "sideDir");
        Objects.requireNonNull(field, "field");
        return Files.isRegularFile(datPath(sideDir, field)) && Files.isRegularFile(idxPath(sideDir, field));
    }

    /**
     * Returns the indexed field name covered by this rail.
     *
     * @return field name
     */
    public String field() {
        return field;
    }

    /**
     * Opens an existing rail from disk and validates structural consistency.
     * <p>
     * Both rail files are mapped read-only into one shared arena. Closing the returned rail closes
     * that arena and unmaps both files. No data is loaded eagerly.
     * </p>
     * <p>
     * Checks performed:
     * </p>
     * <ul>
     * <li>both files exist as regular files</li>
     * <li>{@code idx} file size is a multiple of 8 and contains at least two entries</li>
     * <li>{@code dat} file size is a multiple of 4</li>
     * <li>{@code idx[0] == 0}</li>
     * <li>{@code idx[last] == dat byte size}</li>
     * <li>offsets are monotonically non-decreasing, sampled for very large corpora</li>
     * </ul>
     *
     * @param sideDir directory containing the rail files
     * @param field indexed field name
     * @return opened rail; caller must {@link #close()} it when done
     * @throws IOException if files are missing or structurally inconsistent
     * @throws NullPointerException if {@code sideDir} or {@code field} is {@code null}
     */
    public static TermRail open(
        final Path sideDir,
        final String field
    ) throws IOException {
        Objects.requireNonNull(sideDir, "sideDir");
        Objects.requireNonNull(field, "field");

        final Path datPath = datPath(sideDir, field);
        final Path idxPath = idxPath(sideDir, field);
        IOUtil.ensureRegularFile(datPath);
        IOUtil.ensureRegularFile(idxPath);

        final long idxBytes = Files.size(idxPath);
        if ((idxBytes & 7L) != 0L) {
            throw new IOException("idx file size not a multiple of 8: " + idxPath);
        }
        if (idxBytes < 2L * Long.BYTES) {
            throw new IOException("idx file too small (need at least 2 entries): " + idxPath);
        }
        final long offsetCountLong = idxBytes / Long.BYTES;
        if (offsetCountLong > Integer.MAX_VALUE) {
            throw new IOException("too many rail offsets for int doc ids: " + offsetCountLong);
        }
        final int offsetCount = (int) offsetCountLong;

        final long datBytes = Files.size(datPath);
        if ((datBytes & 3L) != 0L) {
            throw new IOException("dat file size not a multiple of 4: " + datPath);
        }

        final Arena arena = Arena.ofShared();
        try {
            final MemorySegment idx = IOUtil.mapReadOnly(idxPath, arena);
            final MemorySegment dat = IOUtil.mapReadOnly(datPath, arena);

            if (offset(idx, 0) != 0L) {
                throw new IOException("idx[0] != 0 in " + idxPath);
            }
            final long lastOffset = offset(idx, offsetCount - 1);
            if (lastOffset != datBytes) {
                throw new IOException(
                    "idx/dat mismatch: last offset=" + lastOffset + ", dat bytes=" + datBytes
                        + " in " + datPath);
            }
            validateMonotonic(idx, offsetCount, idxPath);

            final int docCount = offsetCount - 1;
            final long totalPositions = datBytes / Integer.BYTES;
            return new TermRail(sideDir, field, docCount, totalPositions, arena, dat, idx);
        }
        catch (IOException | RuntimeException e) {
            arena.close();
            throw e;
        }
    }

    /**
     * Iterates the set bits of {@code positions} in ascending order within the document and feeds each
     * non-{@link #NO_TERM} term id to {@code sink}.
     * <p>
     * Primary entry point for {@code CoocListener}-style aggregation: the listener marks window
     * positions in a reusable bitset across all matches of one document, then asks the rail for the
     * corresponding term ids in one call. The base offset and document length are resolved once; bits
     * at indices {@code >= docLength(docId)} are ignored, so the caller need not clip the bitset.
     * </p>
     *
     * @param docId Lucene doc id in {@code [0, docCount)}
     * @param positions bitset of positions to read; bits at indices {@code >= docLength(docId)} are
     * ignored
     * @param sink receives each non-{@link #NO_TERM} term id, in ascending position order
     * @throws IllegalArgumentException if {@code docId} is out of range
     * @throws NullPointerException if {@code positions} or {@code sink} is {@code null}
     */
    public void scanPositions(
        final int docId,
        final BitSet positions,
        final IntConsumer sink
    ) {
        Objects.requireNonNull(positions, "positions");
        Objects.requireNonNull(sink, "sink");
        checkDocId(docId);
        final long base = offset(docId);
        final int docLen = (int) ((offset(docId + 1) - base) / Integer.BYTES);
        if (docLen == 0)
            return;
        for (int p = positions.nextSetBit(0); p >= 0 && p < docLen; p = positions.nextSetBit(p + 1)) {
            final int id = dat.get(ValueLayout.JAVA_INT_UNALIGNED, base + (long) p * Integer.BYTES);
            if (id != NO_TERM)
                sink.accept(id);
        }
    }

    /**
     * Scans a contiguous half-open position window {@code [posLo, posHi)} within one document and feeds
     * each non-{@link #NO_TERM} term id to {@code sink}, in ascending position order.
     * <p>
     * The effective lower bound is {@code Math.max(0, posLo)} and the effective upper bound is
     * {@code Math.min(docLength(docId), posHi)}. If the resulting interval is empty, the method returns
     * without invoking {@code sink}.
     * </p>
     *
     * @param docId Lucene doc id in {@code [0, docCount)}
     * @param startPosition first position to include (inclusive); negative values are treated as
     * {@code 0}
     * @param endPosition one past the last position to include (exclusive); values greater than
     * {@code docLength(docId)} are clamped to it
     * @param sink receives each non-{@link #NO_TERM} term id, in ascending position order
     * @throws IllegalArgumentException if {@code docId} is out of range
     * @throws NullPointerException if {@code sink} is {@code null}
     */
    public void scanWindow(
        final int docId,
        final int startPosition,
        final int endPosition,
        final IntConsumer sink
    ) {
        Objects.requireNonNull(sink, "sink");
        checkDocId(docId);
        final long base = offset(docId);
        final int docLen = (int) ((offset(docId + 1) - base) / Integer.BYTES);
        final int lo = Math.max(0, startPosition);
        final int hi = Math.min(docLen, endPosition);
        for (int p = lo; p < hi; p++) {
            final int id = dat.get(ValueLayout.JAVA_INT_UNALIGNED, base + (long) p * Integer.BYTES);
            if (id != NO_TERM)
                sink.accept(id);
        }
    }

    /**
     * Returns the side directory from which this rail was opened.
     *
     * @return side directory path
     */
    public Path sideDir() {
        return sideDir;
    }

    /**
     * Returns the term id stored at one document position.
     *
     * @param docId Lucene doc id in {@code [0, docCount)}
     * @param position position in {@code [0, docLength(docId))}
     * @return term id, or {@link #NO_TERM} for a gap slot
     * @throws IllegalArgumentException if {@code docId} or {@code position} is out of range
     */
    public int termId(
        final int docId,
        final int position
    ) {
        checkDocId(docId);
        final long base = offset(docId);
        final int docLen = (int) ((offset(docId + 1) - base) / Integer.BYTES);
        if (position < 0 || position >= docLen) {
            throw new IllegalArgumentException(
                    "position " + position + " out of range (docLen=" + docLen + ", docId=" + docId + ")");
        }
        return dat.get(ValueLayout.JAVA_INT_UNALIGNED, base + (long) position * Integer.BYTES);
    }

    /**
     * Returns the total number of int position slots across all documents, including {@link #NO_TERM}
     * gap slots. Equal to {@code dat byte size / Integer.BYTES}.
     *
     * @return total position slot count
     */
    public long totalPositions() {
        return totalPositions;
    }

    /**
     * Validates a Lucene doc id against this rail's document count.
     *
     * @param docId doc id to validate
     * @throws IllegalArgumentException if {@code docId} is out of range
     */
    private void checkDocId(
        final int docId
    ) {
        if (docId < 0 || docId >= docCount) {
            throw new IllegalArgumentException(
                "docId " + docId + " out of range (docCount=" + docCount + ")");
        }
    }

    /**
     * Resolves the path of the data file for one field.
     *
     * @param dir side directory
     * @param field indexed field name
     * @return path of {@code <field>.rail.dat} under {@code dir}
     */
    private static Path datPath(
        final Path dir,
        final String field
    ) {
        return dir.resolve(field + ".rail.dat");
    }

    /**
     * Reads one byte offset from this rail's document-index segment.
     *
     * @param index document-index entry
     * @return byte offset into the data segment
     */
    private long offset(
        final int index
    ) {
        return offset(idx, index);
    }

    /**
     * Reads one native-endian long value from an document-index segment.
     *
     * @param idx document-index segment
     * @param index long-value index
     * @return stored long value
     */
    private static long offset(
        final MemorySegment idx,
        final int index
    ) {
        return idx.get(ValueLayout.JAVA_LONG_UNALIGNED, (long) index * Long.BYTES);
    }

    /**
     * Resolves the path of the document index file for one field.
     *
     * @param dir side directory
     * @param field indexed field name
     * @return path of {@code <field>.rail.idx} under {@code dir}
     */
    private static Path idxPath(
        final Path dir,
        final String field
    ) {
        return dir.resolve(field + ".rail.idx");
    }

    /**
     * Verifies that sampled offsets are monotonically non-decreasing.
     * <p>
     * Every entry is checked up to one million offsets. Above that size, every 4096th entry plus
     * the final entry is checked to keep opening cost bounded.
     * </p>
     *
     * @param idx mapped document-index segment
     * @param offsetCount number of long offsets stored in the segment
     * @param idxPath document-index file path used in error messages
     * @throws IOException if a sampled offset decreases
     */
    private static void validateMonotonic(
        final MemorySegment idx,
        final int offsetCount,
        final Path idxPath
    ) throws IOException {
        final int stride = offsetCount > 1_048_576 ? 4096 : 1;
        int previousIndex = 0;
        long previous = offset(idx, 0);
        for (int index = stride; index < offsetCount; index += stride) {
            final long current = offset(idx, index);
            if (current < previous) {
                throw new IOException(
                    "rail offsets not monotonic between indices " + previousIndex + " and " + index
                        + ": " + previous + " -> " + current + " in " + idxPath);
            }
            previousIndex = index;
            previous = current;
        }
        final int last = offsetCount - 1;
        if (previousIndex != last) {
            final long current = offset(idx, last);
            if (current < previous) {
                throw new IOException(
                    "rail offsets not monotonic between indices " + previousIndex + " and " + last
                        + ": " + previous + " -> " + current + " in " + idxPath);
            }
        }
    }
}

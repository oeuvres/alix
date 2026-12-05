package com.github.oeuvres.alix.lucene.fluc;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.ParseException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.analysis.hunspell.Dictionary;
import org.apache.lucene.analysis.hunspell.Hunspell;
import org.apache.lucene.analysis.hunspell.SortingStrategy;
import org.apache.lucene.index.BinaryDocValues;
import org.apache.lucene.index.FieldInfo;
import org.apache.lucene.index.IndexOptions;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.MultiTerms;
import org.apache.lucene.index.ReaderUtil;
import org.apache.lucene.index.Terms;
import org.apache.lucene.util.BytesRef;

import com.github.oeuvres.alix.lucene.query.LexicalQueryParser;
import com.github.oeuvres.alix.lucene.terms.TermLexicon;
import com.github.oeuvres.alix.lucene.terms.TermRail;
import com.github.oeuvres.alix.lucene.terms.TermStats;
import com.github.oeuvres.alix.lucene.terms.TermSuggest;
import com.github.oeuvres.alix.lucene.terms.TopTerms;
import com.github.oeuvres.alix.lucene.vecs.VecModel;
import com.github.oeuvres.alix.util.Report;
import com.github.oeuvres.alix.util.WordTokenizer;
import com.github.oeuvres.alix.util.fr.FrenchCliticTokenizer;

/**
 * Tokenized Lucene field with positional resources used by Alix operations.
 *
 * <p>
 * A {@code FlucText} represents one indexed text field. It exposes lazily loaded
 * field resources:
 * </p>
 *
 * <ul>
 *   <li>{@link TermStats}: field-level term and document statistics;</li>
 *   <li>{@link TermLexicon}: dense term-id mapping and term display strings;</li>
 *   <li>{@link TermRail}: forward positional rail for spans and co-occurrences;</li>
 *   <li>{@link TermSuggest}: folded term-suggestion index;</li>
 *   <li>field stopwords stored in {@code <field>.stop};</li>
 *   <li>an optional word2vec model stored in {@code <field>.bin}.</li>
 * </ul>
 *
 * <p>
 * Required lazy resources use {@code null} to mean "not loaded yet". Optional
 * lazy resources use a nullable {@link Optional}: {@code null} means
 * "unresolved", {@link Optional#empty()} means "resolved and unavailable", and
 * a present value means "resolved and loaded". This prevents repeated
 * filesystem probes when an optional sidecar does not exist.
 * </p>
 *
 * <p>
 * Failed builds or opens do not poison the object: the corresponding lazy state
 * remains unresolved, so a later call may retry.
 * </p>
 *
 * <p>
 * Lazy resource accessors are synchronized. Loaded resources are shared by
 * requests and are expected to be immutable or read-only. {@link #topTerms()}
 * and {@link #paraBounds(int)} return fresh objects owned by the caller.
 * Paragraph coordinates are read directly from the field's binary DocValues;
 * they require no lazy resource or sidecar.
 * </p>
 *
 * @see Fluc#inferFields
 */
public final class FlucText extends Fluc
{
    /** Number of integers per paragraph: startPos, startOff, endPos, endOff. */
    public static final int PARA_STRIDE = 4;

    /** Whether norms are available for this field. */
    private final boolean hasNorms;

    /** Whether term vectors are stored for this field. */
    private final boolean hasTermVectors;

    /** Lucene index options for this field. */
    private final IndexOptions indexOptions;

    /** Frozen reader used to build sidecar resources. */
    private final IndexReader reader;

    /** Directory where sidecar resources are stored. */
    private final Path sideDir;

    /**
     * Optional Hunspell dictionary.
     *
     * <p>
     * {@code null} = unresolved, empty = unavailable, present = loaded.
     * </p>
     */
    private Optional<Hunspell> hunspell;

    /** Lexical query parser built from the field tokenizer and cached resources. */
    private LexicalQueryParser lexicalQueryParser;

    /**
     * Optional field stopwords.
     *
     * <p>
     * {@code null} = unresolved, empty = unavailable, present = loaded.
     * </p>
     */
    private Optional<CharArraySet> stopwords;

    /** Dense term lexicon, loaded lazily. */
    private TermLexicon termLexicon;

    /** Forward positional rail, loaded lazily. */
    private TermRail termRail;

    /** Field statistics, loaded lazily. */
    private TermStats termStats;

    /** Term suggester, built lazily from the lexicon and field statistics. */
    private TermSuggest termSuggest;

    /**
     * Optional in-memory word2vec model.
     *
     * <p>
     * {@code null} = unresolved, empty = unavailable, present = loaded.
     * </p>
     */
    private Optional<VecModel> vecModel;

    /**
     * Creates a text-field handle.
     *
     * <p>
     * The constructor validates that the field has indexed terms but does not
     * load sidecar resources. Resource loading is deferred to the corresponding
     * accessor methods.
     * </p>
     *
     * @param fi Lucene field metadata
     * @param reader frozen index reader
     * @param sideDir directory where sidecar files are stored
     * @throws IOException if stored-field probing or term metadata access fails
     * @throws IllegalStateException if the field has no indexed terms
     */
    protected FlucText(
        final FieldInfo fi,
        final IndexReader reader,
        final Path sideDir
    ) throws IOException {
        super(fi, probeStoredViaPostings(reader, fi.name), reader.getDocCount(fi.name));

        this.reader = reader;
        this.sideDir = sideDir;
        this.indexOptions = fi.getIndexOptions();
        this.hasNorms = fi.hasNorms();
        this.hasTermVectors = fi.hasTermVectors();

        description.put(
            "indexOptions",
            indexOptions.toString().replace("_AND_", " ").toLowerCase().replace('_', ' ')
        );
        description.put("norms", hasNorms);
        description.put("termVectors", hasTermVectors);

        final Terms terms = MultiTerms.getTerms(reader, fi.name);
        if (terms == null) {
            throw new IllegalStateException(
                "Field '" + fi.name + "' has no terms; cannot be used by Alix"
            );
        }
        description.put("terms", terms.size());
    }

    /**
     * Releases loaded resources and clears cached handles.
     *
     * <p>
     * {@link TermRail} and {@link TermLexicon} may hold closeable resources.
     * Other cached objects are cleared so all lazy resources return to their
     * unresolved state.
     * </p>
     *
     * @throws IOException if closing a loaded resource fails
     */
    @Override
    public synchronized void close() throws IOException
    {
        IOException failure = null;

        try {
            failure = closeResource(termRail, failure);
            failure = closeResource(termLexicon, failure);
        }
        finally {
            hunspell = null;
            lexicalQueryParser = null;
            stopwords = null;
            termSuggest = null;
            termRail = null;
            termLexicon = null;
            termStats = null;
            vecModel = null;
        }

        if (failure != null) {
            throw failure;
        }
    }

    /**
     * Reports whether norms are present.
     *
     * @return {@code true} if norms are available
     */
    public boolean hasNorms()
    {
        return hasNorms;
    }

    /**
     * Reports whether character offsets are indexed.
     *
     * @return {@code true} if offsets are available
     */
    public boolean hasOffsets()
    {
        return indexOptions.compareTo(
            IndexOptions.DOCS_AND_FREQS_AND_POSITIONS_AND_OFFSETS
        ) >= 0;
    }

    /**
     * Reports whether token positions are indexed.
     *
     * @return {@code true} if positions are available
     */
    public boolean hasPositions()
    {
        return indexOptions.compareTo(
            IndexOptions.DOCS_AND_FREQS_AND_POSITIONS
        ) >= 0;
    }

    /**
     * Reports whether term vectors are stored.
     *
     * @return {@code true} if term vectors are stored
     */
    public boolean hasTermVectors()
    {
        return hasTermVectors;
    }

    /**
     * Returns the optional Hunspell lemmatizer for this field.
     *
     * <p>
     * The dictionary is resolved lazily from {@code <field>.dic} and
     * {@code <field>.aff}. Absence of both files is cached. When only one file
     * exists, the configuration is considered invalid. A failed load is not
     * cached and may be retried by a later call.
     * </p>
     *
     * @return cached Hunspell lemmatizer, or {@code null} when no dictionary is
     *         configured for the field
     * @throws IllegalStateException if only one dictionary file exists or if
     *         the Hunspell files are malformed
     * @throws UncheckedIOException if the dictionary files cannot be read
     */
    public synchronized Hunspell hunspell() throws IOException
    {
        if (hunspell != null) {
            return hunspell.orElse(null);
        }

        final Path dicPath = sideDir.resolve(name() + ".dic");
        final Path affPath = sideDir.resolve(name() + ".aff");
        final boolean dicExists = Files.isRegularFile(dicPath);
        final boolean affExists = Files.isRegularFile(affPath);

        if (!dicExists && !affExists) {
            hunspell = Optional.empty();
            return null;
        }

        if (!dicExists || !affExists) {
            throw new IllegalStateException(
                "Incomplete Hunspell dictionary for field '" + name()
                    + "': expected both " + dicPath.getFileName()
                    + " and " + affPath.getFileName()
            );
        }

        try (
            InputStream aff = Files.newInputStream(affPath);
            InputStream dic = Files.newInputStream(dicPath)
        ) {
            final Dictionary dictionary = new Dictionary(
                aff,
                List.of(dic),
                false,
                SortingStrategy.inMemory()
            );
            final Hunspell loaded = new Hunspell(dictionary);
            hunspell = Optional.of(loaded);
            return loaded;
        }
        catch (ParseException e) {
            throw new IllegalStateException(
                "Malformed Hunspell dictionary for field '" + name() + "'",
                e
            );
        }
        catch (IOException e) {
            throw new UncheckedIOException(
                "Cannot load Hunspell dictionary for field '" + name() + "'",
                e
            );
        }
    }

    /**
     * Returns the shared lexical query parser for this field. The reader and
     * indexed vocabulary are frozen together. The original, unrestricted
     * Hunspell dictionary is retained here to preserve the existing lemma
     * selection policy; it is not necessarily equivalent to the field-restricted
     * dictionary in {@link TermLexicon#hunspell()}.
     *
     * @return cached lexical query parser
     * @throws IOException if a field sidecar cannot be read
     */
    public synchronized LexicalQueryParser lexicalQueryParser() throws IOException
    {
        if (lexicalQueryParser == null) {
            final WordTokenizer tokenizer = new FrenchCliticTokenizer();
            lexicalQueryParser = new LexicalQueryParser(reader, termLexicon(),
                tokenizer, hunspell(), stopwords());
        }
        return lexicalQueryParser;
    }

    /**
     * Reads this field's paragraph coordinates for one document directly from
     * binary DocValues. Each call obtains an independent iterator and returns
     * a fresh array; no synchronization or sidecar initialization is needed.
     * The document ID must belong to this field's reader snapshot.
     *
     * @param docId global Lucene document ID, assumed live by the caller
     * @return coordinates in paragraph order, an empty array for no prose,
     *         or null if no paragraph data is present for this document
     * @throws IOException if reading DocValues fails
     * @throws IndexOutOfBoundsException if the document ID is invalid
     * @throws IllegalArgumentException if the binary value has an invalid length
     */
    public int[] paraBounds(final int docId) throws IOException
    {
        Objects.checkIndex(docId, reader.maxDoc());
        final var leaves = reader.leaves();
        final var leaf = leaves.get(ReaderUtil.subIndex(docId, leaves));
        final BinaryDocValues values = leaf.reader().getBinaryDocValues(name());
        if (values == null || !values.advanceExact(docId - leaf.docBase)) return null;
        return paraDecode(values.binaryValue());
    }

    /**
     * Decodes a binary vector into an independent array of coordinates.
     * Each paragraph consists of four big-endian integers, in the order
     * {@code startPos, startOff, endPos, endOff}. Both intervals are half-open.
     * Offsets are UTF-16 lexical offsets, not markup boundaries.
     * @param bytes encoded coordinates, possibly a slice of a larger buffer
     * @return flat vector in paragraph order
     * @throws IllegalArgumentException if the encoded length is invalid
     */
    public static int[] paraDecode(final BytesRef bytes)
    {
        if (bytes.length % (PARA_STRIDE * Integer.BYTES) != 0) {
            throw new IllegalArgumentException("Invalid paragraph bounds length: " + bytes.length);
        }
        final int[] bounds = new int[bytes.length / Integer.BYTES];
        ByteBuffer.wrap(bytes.bytes, bytes.offset, bytes.length)
            .order(ByteOrder.BIG_ENDIAN).asIntBuffer().get(bounds);
        return bounds;
    }

    /**
     * Encodes the used prefix of a coordinate vector.
     * @param bounds coordinate buffer in paragraph order
     * @param length number of used integers, a multiple of {@link #PARA_STRIDE}
     * @return encoded coordinates, with no trailing unused capacity
     * @throws IllegalArgumentException if the length is invalid
     */
    public static BytesRef paraEncode(final int[] bounds, final int length)
    {
        if (length < 0 || length > bounds.length || length % PARA_STRIDE != 0) {
            throw new IllegalArgumentException("Invalid paragraph vector length: " + length);
        }
        final ByteBuffer buffer = ByteBuffer.allocate(Math.multiplyExact(length, Integer.BYTES))
            .order(ByteOrder.BIG_ENDIAN);
        buffer.asIntBuffer().put(bounds, 0, length);
        return new BytesRef(buffer.array());
    }

    /**
     * Returns the sidecar directory.
     *
     * @return sidecar directory
     */
    public Path sideDir()
    {
        return sideDir;
    }

    /**
     * Returns the stopwords used when indexing this field.
     *
     * <p>
     * The set is resolved lazily from {@code <field>.stop}. Absence is cached
     * and represented to callers by {@code null}. Empty lines and comment lines
     * are ignored. The first non-comment, non-blank line is treated as the
     * sidecar header and skipped, preserving the existing file format.
     * </p>
     *
     * @return cached stopword set, or {@code null} when no sidecar exists
     * @throws IOException if the sidecar exists but cannot be read
     */
    public synchronized CharArraySet stopwords() throws IOException
    {
        if (stopwords != null) {
            return stopwords.orElse(null);
        }

        final Path path = sideDir.resolve(name() + ".stop");
        if (!Files.isRegularFile(path)) {
            stopwords = Optional.empty();
            return null;
        }

        final CharArraySet loaded = new CharArraySet(1500, true);
        boolean first = true;
        for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            if (line.isBlank()) {
                continue;
            }
            line = line.trim();
            if (line.charAt(0) == '#') {
                continue;
            }
            if (first) {
                first = false;
                continue;
            }
            loaded.add(line);
        }

        stopwords = Optional.of(loaded);
        return loaded;
    }

    /**
     * Returns the dense term lexicon for this field.
     *
     * <p>
     * When {@code <field>.dic} exists in the sidecar directory, it is supplied
     * to the lexicon so that {@link TermLexicon.TermFlag} membership can be
     * harvested. A matching {@code <field>.aff} is supplied when present; it is
     * optional for term flags and only required to build the Hunspell
     * dictionary exposed by {@link TermLexicon#hunspell()}.
     * </p>
     *
     * @return dense term lexicon
     * @throws UncheckedIOException if building or opening the lexicon fails
     */
    public synchronized TermLexicon termLexicon()
    {
        if (termLexicon != null) {
            return termLexicon;
        }

        final Path dicPath = sideDir.resolve(name() + ".dic");
        final Path affPath = sideDir.resolve(name() + ".aff");
        final Path stopPath = sideDir.resolve(name() + ".stop");

        try (
            InputStream dic = Files.exists(dicPath) ? Files.newInputStream(dicPath) : null;
            InputStream aff = Files.exists(affPath) ? Files.newInputStream(affPath) : null;
            InputStream stop = Files.exists(stopPath) ? Files.newInputStream(stopPath) : null
        ) {
            termLexicon = new TermLexicon(reader, name(), dic, aff, stop);
            return termLexicon;
        }
        catch (IOException e) {
            throw new UncheckedIOException(
                "Cannot load term lexicon for field '" + name() + "'",
                e
            );
        }
    }

    /**
     * Returns the forward positional rail for this field.
     *
     * <p>
     * The term lexicon is loaded first because rail construction requires dense
     * term ids.
     * </p>
     *
     * @return forward positional rail
     * @throws UncheckedIOException if building or opening the rail fails
     */
    public synchronized TermRail termRail()
    {
        if (termRail != null) {
            return termRail;
        }

        final TermLexicon lexicon = termLexicon();

        try {
            if (!TermRail.exists(sideDir, name())) {
                TermRail.build(
                    reader,
                    sideDir,
                    name(),
                    lexicon,
                    Report.ReportNull.INSTANCE
                );
            }
            termRail = TermRail.open(sideDir, name());
            return termRail;
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Returns field-level term occurrence counts and corpus totals.
     *
     * <p>
     * If the statistics sidecar does not exist, it is built from the frozen
     * reader before opening.
     * </p>
     *
     * @return field statistics
     * @throws UncheckedIOException if building or opening statistics fails
     */
    public synchronized TermStats termStats()
    {
        if (termStats != null) {
            return termStats;
        }

        try {
            if (!TermStats.exists(sideDir, name())) {
                TermStats.build(
                    reader,
                    sideDir,
                    name(),
                    Report.ReportNull.INSTANCE
                );
            }
            termStats = TermStats.open(reader, sideDir, name(), null);
            return termStats;
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Returns the term suggester for this field.
     *
     * <p>
     * The suggester is an in-memory folded term index built from
     * {@link #termLexicon()} and {@link #termStats()}. It is cached because it
     * scans all vocabulary terms during construction. The returned object should
     * be treated as read-only and shared.
     * </p>
     *
     * @return term suggester
     * @throws UncheckedIOException if loading the lexicon or statistics fails
     */
    public synchronized TermSuggest termSuggest()
    {
        if (termSuggest != null) {
            return termSuggest;
        }

        termSuggest = new TermSuggest(termLexicon(), termStats());
        return termSuggest;
    }

    /**
     * Creates a fresh ranked-term container for this field.
     *
     * <p>
     * The returned object is not cached. It is mutable and belongs to the
     * caller. It is initialized with this field's shared statistics and
     * lexicon.
     * </p>
     *
     * @return fresh term-list container
     * @throws UncheckedIOException if loading the lexicon or statistics fails
     */
    public TopTerms topTerms()
    {
        return new TopTerms(termStats(), termLexicon());
    }

    /**
     * Returns the optional in-memory word2vec model for this field.
     *
     * <p>
     * The model is resolved lazily from {@code <field>.bin}. Absence is cached,
     * so the filesystem is probed at most once until {@link #close()} resets
     * the lazy state. A failed load is not cached and may be retried later.
     * </p>
     *
     * @return cached vector model, or {@code null} when no model sidecar exists
     * @throws IOException if an existing model cannot be loaded
     */
    public synchronized VecModel vecModel() throws IOException
    {
        if (vecModel != null) {
            return vecModel.orElse(null);
        }

        final Path path = sideDir.resolve(name() + ".bin");
        if (!Files.isRegularFile(path)) {
            vecModel = Optional.empty();
            return null;
        }

        final VecModel loaded = VecModel.load(path);
        vecModel = Optional.of(loaded);
        return loaded;
    }

    /**
     * Closes one resource and records the first failure.
     *
     * @param resource resource to close, ignored if it is not closeable
     * @param failure previous failure, or {@code null}
     * @return the first failure, or {@code null} if no close failed
     */
    private static IOException closeResource(
        final Object resource,
        final IOException failure
    ) {
        if (!(resource instanceof Closeable closeable)) {
            return failure;
        }

        try {
            closeable.close();
            return failure;
        }
        catch (IOException e) {
            if (failure == null) {
                return e;
            }
            failure.addSuppressed(e);
            return failure;
        }
    }
}

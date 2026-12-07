package com.github.oeuvres.alix.lucene.analysis;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Immutable dictionary-derived graphotactic anomaly model compiled by nonword_train.py.
 * Character four-gram costs are quantized into bytes; a rolling index reads one cost per
 * character. Rare word-final prefixes and attested OCR substitutions can corroborate an
 * anomaly. Calibration tables convert the combined score to a length-dependent empirical
 * percentile of withheld dictionary forms, not a probability that the input is corrupt.
 * Instances can be shared by all token streams. The caller owns its scratch buffer.
 */
public final class NonwordModel
{
    /** Versioned file signature, NWM1. */
    private static final int MAGIC = 0x4E574D31;
    /** Smallest length eligible for statistical evaluation. */
    private static final int MIN_LENGTH = 6;
    /** Longest length eligible for statistical evaluation. */
    private static final int MAX_LENGTH = 64;
    /** Maximum combined raw score defined by the binary format. */
    private static final int RAW_MAX = 1530;
    /** Character substitution learned from distinct OCR correction pairs. */
    private record Rule(String before, String after, int support) {}

    private final int[] ids;
    private final int alphabetSize;
    private final int contextSize;
    private final byte[] costs;
    private final String[] prefixes;
    private final Rule[][] rules;
    private final int[][] calibration;

    /**
     * Creates an immutable model from validated binary data.
     * @param alphabet model character inventory, beginning with the boundary symbol
     * @param costs quantized four-gram costs
     * @param prefixes sorted anomalous terminal prefixes
     * @param rules learned OCR substitutions
     * @param calibration percentile lookup tables
     */
    private NonwordModel(final String alphabet, final byte[] costs, final String[] prefixes,
        final List<Rule> rules, final int[][] calibration)
    {
        this.alphabetSize = alphabet.length();
        this.contextSize = alphabetSize * alphabetSize * alphabetSize;
        this.costs = costs;
        this.prefixes = prefixes;
        this.calibration = calibration;
        ids = new int[Character.MAX_VALUE + 1];
        Arrays.fill(ids, -1);
        for (int i = 1; i < alphabetSize; i++) ids[alphabet.charAt(i)] = i;
        final List<List<Rule>> byFirst = new ArrayList<>(alphabetSize);
        for (int i = 0; i < alphabetSize; i++) byFirst.add(new ArrayList<>());
        for (Rule rule : rules) byFirst.get(ids[rule.before().charAt(0)]).add(rule);
        this.rules = new Rule[alphabetSize][];
        for (int i = 0; i < alphabetSize; i++) this.rules[i] = byFirst.get(i).toArray(Rule[]::new);
    }

    /**
     * Loads a compiled NWM1 model. Rejects incompatible or malformed model data.
     * @param path compiled binary model
     * @return reusable immutable model
     * @throws IOException if the file is unreadable or has an invalid format
     */
    public static NonwordModel load(final Path path) throws IOException
    {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
            if (in.readInt() != MAGIC) throw new IOException("Not an NWM1 nonword model: " + path);
            final String alphabet = readString(in, 256);
            final int size = alphabet.length();
            if (size < 2 || size > 64 || alphabet.charAt(0) != '#' || alphabet.chars().distinct().count() != size) {
                throw new IOException("Invalid nonword alphabet");
            }
            for (int i = 1; i < size; i++) {
                if (!Character.isLetter(alphabet.charAt(i)) || !Character.isLowerCase(alphabet.charAt(i))) {
                    throw new IOException("Invalid nonword alphabet letter");
                }
            }
            final int expected = size * size * size * size;
            if (in.readInt() != expected) throw new IOException("Invalid four-gram table length");
            final byte[] costs = new byte[expected];
            in.readFully(costs);
            final int prefixCount = readCount(in, 5_000_000);
            final String[] prefixes = new String[prefixCount];
            for (int i = 0; i < prefixCount; i++) {
                final String prefix = readString(in, 4 * MAX_LENGTH);
                if (prefix.length() < MIN_LENGTH || prefix.length() > MAX_LENGTH || !usesAlphabet(prefix, alphabet)
                    || (i > 0 && prefixes[i - 1].compareTo(prefix) >= 0)) throw new IOException("Invalid prefix table");
                prefixes[i] = prefix;
            }
            final int ruleCount = readCount(in, 4096);
            final List<Rule> rules = new ArrayList<>(ruleCount);
            for (int i = 0; i < ruleCount; i++) {
                final String before = readString(in, 8);
                final String after = readString(in, 8);
                final int support = in.readInt();
                if (before.isEmpty() || after.isEmpty() || before.length() > 2 || after.length() > 2
                    || before.equals(after) || !usesAlphabet(before, alphabet) || !usesAlphabet(after, alphabet)
                    || support < 1) throw new IOException("Invalid OCR confusion");
                rules.add(new Rule(before, after, support));
            }
            if (in.readInt() != 3 || in.readInt() != RAW_MAX + 1) throw new IOException("Invalid calibration dimensions");
            final int[][] calibration = new int[3][RAW_MAX + 1];
            for (int[] table : calibration) {
                int previous = 0;
                for (int i = 0; i < table.length; i++) {
                    final int value = in.readUnsignedShort();
                    if (value < previous || value > 10000) throw new IOException("Invalid calibration percentile");
                    table[i] = value;
                    previous = value;
                }
            }
            if (in.read() != -1) throw new IOException("Unexpected trailing model data");
            return new NonwordModel(alphabet, costs, prefixes, rules, calibration);
        }
    }

    /**
     * Scores a lowercase, single-word candidate, without allocating strings per character.
     * The caller should protect known lexical and explicitly normalized tokens first.
     * @param word candidate surface or canonical term
     * @param known dictionary-membership test for possible OCR correction neighbours
     * @param scratch reusable mutable buffer, distinct from word
     * @return suspicion percentile in [0,1], or NaN for unsupported input
     */
    public float score(final CharSequence word, final Predicate<CharSequence> known,
        final StringBuilder scratch)
    {
        Objects.requireNonNull(known, "known");
        Objects.requireNonNull(scratch, "scratch");
        final int length = word.length();
        if (length < MIN_LENGTH || length > MAX_LENGTH) return Float.NaN;
        for (int i = 0; i < length; i++) if (ids[word.charAt(i)] < 0) return Float.NaN;
        final int initial = baseScore(word);
        int best = initial;
        for (int i = 0; i < length; i++) {
            for (Rule rule : rules[ids[word.charAt(i)]]) {
                final int end = i + rule.before().length();
                if (end > length || !matches(word, i, rule.before())) continue;
                final int newLength = length - rule.before().length() + rule.after().length();
                if (newLength < MIN_LENGTH || newLength > MAX_LENGTH) continue;
                scratch.setLength(0);
                scratch.append(word, 0, i).append(rule.after()).append(word, end, length);
                if (!known.test(scratch)) continue;
                best = Math.min(best, baseScore(scratch));
            }
        }
        // A mere known near-neighbour is not evidence; only a gain in plausibility counts.
        final int raw = initial + (initial - best);
        final int group = length <= 8 ? 0 : length <= 12 ? 1 : 2;
        return calibration[group][raw] / 10000.0f;
    }

    /**
     * Accumulates average and maximum local four-gram costs, including word boundaries.
     * @param word supported lowercase candidate
     * @return raw anomaly evidence including a rare terminal prefix bonus
     */
    private int baseScore(final CharSequence word)
    {
        int state = 0, sum = 0, max = 0;
        for (int i = 0; i <= word.length(); i++) {
            state = state * alphabetSize + (i == word.length() ? 0 : ids[word.charAt(i)]);
            final int value = Byte.toUnsignedInt(costs[state]);
            sum += value;
            max = Math.max(max, value);
            state %= contextSize;
        }
        return sum / (word.length() + 1) + max + (isPrefix(word) ? 255 : 0);
    }

    /**
     * Compares a candidate with a stored prefix without materializing a String.
     * @param a candidate
     * @param b stored prefix
     * @return lexical comparison sign
     */
    private static int compare(final CharSequence a, final String b)
    {
        final int length = Math.min(a.length(), b.length());
        for (int i = 0; i < length; i++) {
            final int c = a.charAt(i) - b.charAt(i);
            if (c != 0) return c;
        }
        return a.length() - b.length();
    }

    /**
     * Checks the precompiled dictionary of unattested terminal prefixes.
     * @param word candidate
     * @return true if truncation evidence exists
     */
    private boolean isPrefix(final CharSequence word)
    {
        int left = 0, right = prefixes.length - 1;
        while (left <= right) {
            final int mid = (left + right) >>> 1;
            final int c = compare(word, prefixes[mid]);
            if (c == 0) return true;
            if (c < 0) right = mid - 1;
            else left = mid + 1;
        }
        return false;
    }

    /**
     * Tests a short OCR substitution source at the given position.
     * @param word candidate
     * @param offset start position
     * @param before learned OCR sequence
     * @return true if the sequence matches
     */
    private static boolean matches(final CharSequence word, final int offset, final String before)
    {
        for (int j = 0; j < before.length(); j++) if (word.charAt(offset + j) != before.charAt(j)) return false;
        return true;
    }

    /**
     * Reads and bounds a nonnegative binary count.
     * @param in binary input
     * @param max allowed maximum
     * @return count
     * @throws IOException if the count is invalid
     */
    private static int readCount(final DataInputStream in, final int max) throws IOException
    {
        final int count = in.readInt();
        if (count < 0 || count > max) throw new IOException("Invalid model count: " + count);
        return count;
    }

    /**
     * Reads a length-prefixed UTF-8 string (not Java modified UTF-8).
     * @param in binary input
     * @param maxBytes maximum allowed UTF-8 byte length
     * @return decoded string
     * @throws IOException if the string is malformed or incomplete
     */
    private static String readString(final DataInputStream in, final int maxBytes) throws IOException
    {
        final byte[] bytes = new byte[readCount(in, maxBytes)];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * Checks that a stored lexical sequence uses only the model letters.
     * @param word sequence
     * @param alphabet model alphabet including boundary marker
     * @return true if all characters are letters in the alphabet
     */
    private static boolean usesAlphabet(final String word, final String alphabet)
    {
        for (int i = 0; i < word.length(); i++) if (alphabet.indexOf(word.charAt(i)) < 1) return false;
        return true;
    }
}

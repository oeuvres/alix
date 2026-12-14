/*
 * Alix, A Lucene Indexer for XML documents.
 *
 * Copyright 2026 Frédéric Glorieux <frederic.glorieux@fictif.org> & Unige
 * Copyright 2016 Frédéric Glorieux <frederic.glorieux@fictif.org>
 * Copyright 2009 Pierre Dittgen <pierre@dittgen.org>
 *                Frédéric Glorieux <frederic.glorieux@fictif.org>
 *
 * Alix is a java library to index and search XML text documents
 * with Lucene https://lucene.apache.org/core/
 * including linguistic expertness for French,
 * available under Apache license.
 *
 * Alix has been started in 2009 under the javacrim project
 * https://sf.net/projects/javacrim/
 * for a java course at Inalco  http://www.er-tim.fr/
 * Alix continues the concepts of SDX under another licence
 * «Système de Documentation XML»
 * 2000-2010  Ministère de la culture et de la communication (France), AJLSM.
 * http://savannah.nongnu.org/projects/sdx/
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.github.oeuvres.alix.lucene.analysis;

import static com.github.oeuvres.alix.common.Upos.*;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.text.Normalizer;
import java.util.Locale;
import java.util.Objects;

import org.apache.lucene.analysis.CharArrayMap;
import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.KeywordAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionLengthAttribute;
import org.apache.lucene.util.AttributeSource;

import com.github.oeuvres.alix.common.Upos;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.LemmaAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;
import com.github.oeuvres.alix.util.Char;
import com.github.oeuvres.alix.util.LemmaLexicon;

/**
 * Annotates numbers before contextual POS tagging, without a lemmatizer or
 * a locale-specific runtime parser. Numerical lemmas use ASCII digits, decimal
 * points and no grouping spaces. Resolved cardinals written entirely in words
 * receive NUMword; figures, Roman numerals and mixed notation receive NUMcard.
 * Ordinals retain their suffix
 * and receive ADJord. Digit-initial literals can also be recognized without
 * a numerical POS annotation from the tokenizer. Numerical
 * values remain available to subsequent compound filters; this class does
 * not infer calendar years or project semantic markers. Hyphenated Roman
 * numeral sequences are cardinals; experimental subdivisions with
 * A–D suffixes retain their complete label and receive SYM.
 *
 * <p>Lexical expressions are resolved by longest match against a shared lookup
 * table. Each scale multiplies the preceding block; successive scales must
 * decrease. Ambiguous isolated dictionary forms receive a numerical lemma
 * candidate without changing their POS. Punctuation, markup, structural
 * boundaries and position gaps interrupt matching.</p>
 *
 * <p>Replace-only semantics mirror MweFilter: the first position increment is
 * retained, the consumed positions collapse, and offsets cover the whole match.
 * The term retains the upstream surface form; aggregated terms are reconstructed
 * from component terms, inserting a space for a gap in source offsets. Exact
 * nonterminating vulgar fractions use a rational string (e.g. 1/3). After contextual POS tagging, {@link #resolveCandidate} accepts or rejects
 * ambiguous lemma candidates.</p>
 */
public final class NumberFilter extends CompoundFilterBase
{
    /** Outcome of contextual resolution of an ambiguous numerical lemma. */
    public enum Candidate
    {
        /** No unresolved numerical candidate. */
        NONE,
        /** Candidate validated by the contextual POS. */
        ACCEPTED,
        /** Incompatible candidate cleared from the lemma attribute. */
        REJECTED
    }

    /** Shared, read-only numeric vocabulary, with prefixes for bounded lookahead. */
    public static final class Lexicon
    {
        private final CharArrayMap<char[]> forms;
        private final CharArraySet prefixes = new CharArraySet(256, true);

        /**
         * Compiles the lookup table once. Keys are lowercase-insensitive words or
         * expressions with hyphens represented by spaces. Values are canonical
         * numbers, optionally prefixed by '?' (ambiguous) or '*' (scale).
         * The values '-', '+' and '.' designate sign and decimal words.
         * Keys starting @suffix: supply ordinal suffixes.
         * @param map loaded numerical dictionary, not modified by this method
         */
        public Lexicon(final CharArrayMap<char[]> map)
        {
            final CharArrayMap<char[]> copy = new CharArrayMap<>(map.size(), true);
            for (var entry : map.entrySet()) {
                final Object key = entry.getKey();
                final String form = key instanceof char[] chars ? new String(chars) : key.toString();
                final String normalized = form.startsWith("@") ? form : wordKey(form);
                copy.put(normalized, entry.getValue().clone());
                if (normalized.startsWith("@")) continue;
                for (int p = normalized.indexOf(' '); p >= 0; p = normalized.indexOf(' ', p + 1)) {
                    prefixes.add(normalized.substring(0, p));
                }
            }
            forms = CharArrayMap.unmodifiableMap(copy);
        }

        /**
         * Looks up a numeric dictionary entry.
         * @param key normalized lookup key
         * @return dictionary value, or null
         */
        private String get(final CharSequence key)
        {
            final char[] value = forms.get(key);
            return value == null ? null : new String(value);
        }
    }

    /** Upper bound on buffered input tokens per number. */
    private static final int LOOKAHEAD = 32;
    private static final BigInteger ZERO = BigInteger.ZERO;
    private final Lexicon lexicon;
    /** Optional protected acronyms, not interpreted as experimental stages. */
    private final CharArraySet ucwords;
    /** Optional ordinary lexical evidence for ambiguous single-letter stage prefixes. */
    private final LemmaLexicon words;
    /** Optional explicit proper-name protection. */
    private final CharArraySet propn;
    /** Optional known dotted abbreviations, taking precedence over isolated stages. */
    private final CharArraySet brevidots;
    /** Last accepted stage, retained across at most one list separator. */
    private String previousStage;
    private boolean stageSeparated;
    private final PosAttribute posAtt = addAttribute(PosAttribute.class);
    private final LemmaAttribute lemmaAtt = addAttribute(LemmaAttribute.class);
    private final KeywordAttribute keywordAtt = addAttribute(KeywordAttribute.class);

    /** Accepted numerical value, exclusive end index and presence of figure notation. */
    private record Match(String value, int end, boolean figure) {}

    /**
     * Creates a number filter with a shared lexical resource.
     * @param input upstream tokenizer or markup-boundary stream
     * @param lexicon shared numerical dictionary
     */
    public NumberFilter(final TokenStream input, final Lexicon lexicon)
    {
        this(input, lexicon, null);
    }

    /**
     * Creates a number filter with optional protected acronyms.
     * @param input upstream stream
     * @param lexicon shared numerical dictionary
     * @param ucwords protected uppercase forms
     */
    public NumberFilter(final TokenStream input, final Lexicon lexicon, final CharArraySet ucwords)
    {
        this(input, lexicon, ucwords, null, null);
    }

    /**
     * Creates a number filter with lexical protection for experimental stages.
     * @param input upstream stream
     * @param lexicon shared numerical dictionary
     * @param ucwords protected uppercase forms, or null
     * @param words ordinary lemma dictionary, or null to require context for single-letter prefixes
     * @param propn protected proper names, or null
     */
    public NumberFilter(final TokenStream input, final Lexicon lexicon,
        final CharArraySet ucwords, final LemmaLexicon words, final CharArraySet propn)
    {
        this(input, lexicon, ucwords, words, propn, null);
    }

    /**
     * Creates a number filter with lexical and abbreviation protection.
     * @param input upstream stream
     * @param lexicon shared numerical dictionary
     * @param ucwords protected uppercase forms, or null
     * @param words ordinary lemma dictionary, or null
     * @param propn protected proper names, or null
     * @param brevidots known dotted abbreviations, or null
     */
    public NumberFilter(final TokenStream input, final Lexicon lexicon,
        final CharArraySet ucwords, final LemmaLexicon words, final CharArraySet propn,
        final CharArraySet brevidots)
    {
        super(input, LOOKAHEAD);
        this.lexicon = Objects.requireNonNull(lexicon, "lexicon");
        this.ucwords = ucwords;
        this.words = words;
        this.propn = propn;
        this.brevidots = brevidots;
    }

    /**
     * Resets both numerical lookahead and stage context.
     * @throws IOException if the input cannot reset
     */
    @Override
    public void reset() throws IOException
    {
        super.reset();
        previousStage = null;
        stageSeparated = false;
    }

    /**
     * Resolves an ambiguous numerical lemma after contextual POS tagging.
     * Call only after excluding authoritative editorial lemmas, canonical MWEs
     * and already resolved numerical or symbolic annotations. A rejected
     * candidate is cleared; callers must not restore it through an unrelated
     * POS-independent lexical mapping. Recognition flags remain the caller's
     * responsibility.
     *
     * @param term original surface token
     * @param lemma lemma attribute carrying the provisional numerical value
     * @param posAtt contextual POS attribute, refined on acceptance
     * @return whether a candidate was absent, accepted or rejected
     * @throws IllegalStateException if the contextual POS is invalid
     */
    public static Candidate resolveCandidate(final CharTermAttribute term,
        final LemmaAttribute lemma, final PosAttribute posAtt)
    {
        final Upos candidate = numericCandidate(lemma);
        if (candidate == null) return Candidate.NONE;
        final Upos pos = Upos.get(posAtt.getPos());
        if (pos == null) {
            throw new IllegalStateException("Invalid upstream POS: " + posAtt.getPos());
        }
        final Upos base = pos.base();
        if (base == NUM || (candidate == ADJord && base == ADJ)) {
            posAtt.setPos((candidate == NUMcard ? cardinalCandidate(term) : candidate).ordinal());
            return Candidate.ACCEPTED;
        }
        lemma.setEmpty();
        return Candidate.REJECTED;
    }

    /**
     * Determines whether a following token can extend a numerical expression.
     * @param token buffered token
     * @return true for contiguous lexical input, stage separators or a dot
     *         inspected for abbreviation recognition
     */
    @Override
    protected boolean canJoin(final AttributeSource token)
    {
        return super.canJoin(token) && (!blocksNumber(token.getAttribute(PosAttribute.class).getPos())
            || stageSeparator(token) || isDot(token));
    }

    /**
     * Recognizes and emits a number at the buffered head.
     * @return true when a numerical match is emitted
     * @throws IOException if lookahead fails
     */
    @Override
    protected boolean compound() throws IOException
    {
        final AttributeSource head = at(0);
        if (head.getAttribute(PositionIncrementAttribute.class).getPositionIncrement() != 1) {
            previousStage = null;
            stageSeparated = false;
        }
        final String stage = stageAt(0);
        if (stage != null && (directStage(stage) || relatedStages(previousStage, stage)
                || relatedStages(stage, stageAt(1))
                || (stageSeparator(at(1)) && relatedStages(stage, stageAt(2))))) {
            merge(1, false);
            emitStage(stage);
            return true;
        }
        final Match match = parseNumber();
        if (match == null) return false;
        previousStage = null;
        stageSeparated = false;
        merge(match.end, true);
        final Upos pos = isOrdinal(match.value) ? ADJord
            : match.figure ? NUMcard : NUMword;
        posAtt.setPos(pos.ordinal());
        lemmaAtt.setEmpty();
        lemmaAtt.append(match.value);
        lenAtt.setPositionLength(1);
        return true;
    }

    /**
     * Annotates an unresolved number candidate.
     * Runs on the restored live token, not on speculative lookahead.
     * @param attempted true if numerical recognition was attempted
     */
    @Override
    protected void unmatched(final boolean attempted)
    {
        if (stageSeparator(this) && !keywordAtt.isKeyword() && previousStage != null && !stageSeparated) {
            stageSeparated = true;
            return;
        }
        previousStage = null;
        stageSeparated = false;
        if (keywordAtt.isKeyword() || blocksNumber(posAtt.getPos())) return;
        // A whole-token notation does not require compound eligibility or lookahead.
        if (posAtt.getPos() == TOKEN.ordinal() && termAtt.length() > 1
                && Char.isRoman(termAtt.charAt(0))) {
            final String raw = termAtt.toString();
            final String range = romanSequence(raw);
            final String dotted = range == null ? dottedRoman(raw) : null;
            if (range != null || dotted != null) {
                posAtt.setPos(NUMcard.ordinal());
                lemmaAtt.setEmpty();
                lemmaAtt.append(range != null ? range : dotted);
                // Neither a stage nor a range is a scalar for Age/QuantityFilter.
                keywordAtt.setKeyword(true);
                return;
            }
        }
        if (attempted) annotateAmbiguous();
    }

    /**
     * Publishes an ambiguous lexical or Roman numeral as a lemma candidate,
     * preserving the surface term and the upstream POS. Called only after
     * the numerical parser has found no confirmed match.
     */
    private void annotateAmbiguous()
    {
        final char[] value = lexicon.forms.get(termAtt.buffer(), 0, termAtt.length());
        if (value != null && value.length > 1 && value[0] == '?') {
            lemmaAtt.copyBuffer(value, 1, value.length - 1);
            return;
        }
        if (termAtt.length() == 0 || !Char.isRoman(termAtt.charAt(0))) return;
        final String roman = normalizeRoman(termAtt.toString());
        if (roman != null && roman.startsWith("?")) {
            lemmaAtt.setEmpty();
            lemmaAtt.append(roman.substring(1));
        }
    }

    /**
     * Tests the live token for a possible numeric start without allocating a token state.
     * @param token live source token
     * @return true for literal numbers, dictionary forms, prefixes or possible Roman notation
     */
    @Override
    protected boolean mayStart(final AttributeSource token)
    {
        final int pos = token.getAttribute(PosAttribute.class).getPos();
        final CharTermAttribute term = token.getAttribute(CharTermAttribute.class);
        if (blocksNumber(pos) || term.length() == 0) return false;
        if (pos == NUM.ordinal() || pos == NUMcard.ordinal() || pos == ADJord.ordinal()) return true;
        final char[] chars = term.buffer();
        final int length = term.length();
        if (lexicon.forms.containsKey(chars, 0, length) || lexicon.prefixes.contains(chars, 0, length)) return true;
        final char first = chars[0];
        if (Char.isDigit(first) || Char.isRoman(first)) return true;
        for (int i = 0; i < length; i++) {
            if (chars[i] == '-' || chars[i] == '‐' || chars[i] == '‑') {
                final String key = wordKey(term.toString());
                return lexicon.forms.containsKey(key) || lexicon.prefixes.contains(key);
            }
        }
        return false;
    }

    /**
     * Refines an already validated integer candidate. Under NumberFilter's
     * current contract, unresolved cardinals are lexical number words or
     * single-letter ASCII Roman numerals. No numerical value is parsed here.
     * @param term original surface token of the validated candidate
     * @return cardinal category distinguishing words from Roman notation
     */
    private static Upos cardinalCandidate(final CharSequence term)
    {
        return term.length() == 1 && Char.isRoman(term.charAt(0))
            ? Upos.NUMcard : Upos.NUMword;
    }

    /**
     * Identifies an unresolved integer or ordinal candidate supplied by NumberFilter.
     * The numeric grammar itself remains in NumberFilter.
     * @param lemma upstream lemma value
     * @return canonical numeric category, or null for a noncandidate
     */
    static Upos numericCandidate(final CharSequence lemma)
    {
        final int length = lemma.length();
        if (length == 0) return null;
        int i = 0;
        while (i < length && lemma.charAt(i) >= '0' && lemma.charAt(i) <= '9') i++;
        if (i == 0) return null;
        if (i == length) return Upos.NUMcard;
        if (lemma.charAt(i) == 'e' && (i + 1 == length
                || (i + 2 == length && lemma.charAt(i + 1) == 'r'))) return Upos.ADJord;
        return null;
    }

    /**
     * Tests for structural or symbolic tokens that cannot join a number.
     * @param pos upstream UPOS ordinal
     * @return true for invalid codes, markup, punctuation or symbols
     */
    private static boolean blocksNumber(final int pos)
    {
        final Upos tag = get(pos);
        return tag == null || tag == XML || tag.base() == PUNCT || tag.base() == SYM;
    }

    /**
     * Tests whether a slot may participate in a number, including the head.
     * @param index buffered token index
     * @return true for eligible input
     * @throws IOException if lookahead fails
     */
    private boolean eligible(final int index) throws IOException
    {
        final AttributeSource slot = at(index);
        if (slot == null) return false;
        return !blocksNumber(slot.getAttribute(PosAttribute.class).getPos())
            && slot.getAttribute(PositionLengthAttribute.class).getPositionLength() == 1
            && slot.getAttribute(PositionIncrementAttribute.class).getPositionIncrement() != 0;
    }

    /**
     * Returns the longest matching lexical block or a normalized numerical literal.
     * @param start starting queue index
     * @return the longest accepted block, or null
     * @throws IOException if the input cannot be read
     */
    private Match block(final int start) throws IOException
    {
        if (!eligible(start)) return null;
        final AttributeSource slot = at(start);
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        final int pos = slot.getAttribute(PosAttribute.class).getPos();
        final String raw = term.toString();
        final boolean taggedLiteral = pos == NUM.ordinal() || pos == NUMcard.ordinal()
            || pos == ADJord.ordinal();
        if (taggedLiteral || (!raw.isEmpty() && Char.isDigit(raw.charAt(0)))) {
            final String literal = normalizeLiteral(raw);
            if (literal != null) {
                if (isUnsignedInteger(literal) && eligible(start + 1)) {
                    final String suffix = at(start + 1).getAttribute(CharTermAttribute.class).toString();
                    final String canonical = lexicon.get("@suffix:" + suffix);
                    // A separated plain 'e' may be a mathematical variable.
                    if (canonical != null && (!suffix.equalsIgnoreCase("e") || adjacent(start, start + 1))) {
                        return new Match(literal + canonical, start + 2, true);
                    }
                }
                return new Match(literal, start + 1, true);
            }
            if (taggedLiteral) {
                // Unicode Roman numerals may already carry NUM from the tokenizer.
                if (raw.isEmpty() || raw.charAt(0) < '\u2160' || raw.charAt(0) > '\u216F') return null;
                final String roman = normalizeRoman(raw);
                return roman == null ? null : new Match(roman, start + 1, true);
            }
            // A digit-initial spelling is not necessarily a number. Retain the
            // existing dictionary lookup when literal parsing fails.
        }
        final String key = wordKey(raw);
        String value = lexicon.get(key);
        Match best = value == null ? null : new Match(value, start + 1, false);
        final StringBuilder candidate = new StringBuilder(key);
        int index = start + 1;
        while (lexicon.prefixes.contains(candidate) && eligible(index)) {
            candidate.append(' ').append(wordKey(at(index).getAttribute(CharTermAttribute.class).toString()));
            value = lexicon.get(candidate);
            if (value != null) best = new Match(value, index + 1, false);
            index++;
        }
        if (best != null) return best;
        if (start == 0) {
            final String roman = normalizeRoman(raw);
            if (roman != null) return new Match(roman, start + 1, true);
        }
        return null;
    }

    /**
     * Tests source adjacency for potentially ambiguous suffixes.
     * @param left first buffered token
     * @param right following buffered token
     * @return true when their original offsets touch
     * @throws IOException if lookahead fails
     */
    private boolean adjacent(final int left, final int right) throws IOException
    {
        return at(left).getAttribute(OffsetAttribute.class).endOffset()
            == at(right).getAttribute(OffsetAttribute.class).startOffset();
    }

    /**
     * Composes decreasing magnitude blocks, a possible sign and decimal part.
     * Notation provenance follows only the accepted components, not lookahead.
     * Independent adjacent numerical literals are never combined.
     * @return accepted number, or null to replay the first input token unchanged
     * @throws IOException if the input cannot be read
     */
    private Match parseNumber() throws IOException
    {
        Match atom = block(0);
        if (atom == null) return null;
        String sign = "";
        boolean hasSign = false;
        boolean figure = false;
        if (atom.value.equals("-") || atom.value.equals("+")) {
            hasSign = true;
            figure = atom.figure;
            sign = atom.value.equals("-") ? "-" : "";
            atom = block(atom.end);
            if (atom == null) return null;
        }
        BigInteger total = ZERO;
        BigInteger lastScale = null;
        Match best = null;
        int index = atom.end;
        while (true) {
            figure |= atom.figure;
            final boolean ambiguous = atom.value.startsWith("?");
            final String value = ambiguous ? atom.value.substring(1) : atom.value;
            if (value.startsWith("*")) {
                // Only 'one' is implicit before a scale, as in 'mille'.
                final String scaleText = value.substring(1);
                final BigInteger scale = integerPart(scaleText);
                if (scale == null || (!scale.equals(BigInteger.valueOf(1000)) && !isOrdinal(scaleText))
                        || (lastScale != null && scale.compareTo(lastScale) >= 0)) break;
                total = total.add(scale);
                lastScale = scale;
                best = new Match(sign + total + ordinalSuffix(scaleText), index, figure);
                if (isOrdinal(scaleText)) return best;
            }
            else if (isUnsignedInteger(value)) {
                final BigInteger number = new BigInteger(value);
                if (lastScale != null && number.compareTo(lastScale) >= 0) break;
                final Match next = block(index);
                if (next != null && next.value.startsWith("*")) {
                    final String scaleText = next.value.substring(1);
                    final BigInteger scale = integerPart(scaleText);
                    if (scale != null && number.signum() > 0 && number.compareTo(scale) < 0
                            && (lastScale == null || scale.compareTo(lastScale) < 0)
                            && (lastScale == null || number.multiply(scale).compareTo(lastScale) < 0)) {
                        total = total.add(number.multiply(scale));
                        lastScale = scale;
                        index = next.end;
                        figure |= next.figure;
                        best = new Match(sign + total + ordinalSuffix(scaleText), index, figure);
                        if (isOrdinal(scaleText)) return best;
                    }
                    else break;
                }
                else {
                    if (!ambiguous || lastScale != null || hasSign) {
                        best = new Match(sign + total.add(number), index, figure);
                    }
                    if (next != null && next.value.equals(".")) {
                        final Match fraction = decimalTail(next.end);
                        if (fraction != null) return new Match(canonicalDecimal(sign + total.add(number) + "." + fraction.value), fraction.end,
                            figure || next.figure || fraction.figure);
                    }
                    return best;
                }
            }
            else if (isOrdinal(value)) {
                if (ambiguous && lastScale == null && !hasSign) return best;
                final BigInteger number = integerPart(value);
                if (number == null || (lastScale != null && number.compareTo(lastScale) >= 0)) return best;
                return new Match(sign + total.add(number) + ordinalSuffix(value), index, figure);
            }
            else {
                if (lastScale != null || value.equals(".") || value.equals("-") || value.equals("+")) return best;
                // Already canonical decimal, scientific notation, signed literal or exact fraction.
                if (hasSign && value.startsWith("-")) return null;
                return new Match(sign + value, index, figure);
            }
            final Match next = block(index);
            if (next == null) return best;
            if (next.value.equals(".")) {
                final Match fraction = decimalTail(next.end);
                return fraction == null ? best : new Match(canonicalDecimal(sign + total + "." + fraction.value), fraction.end,
                    figure || next.figure || fraction.figure);
            }
            atom = next;
            index = atom.end;
        }
        return best;
    }

    /**
     * Reads one decimal block or a sequence of individual digit words.
     * @param start first fractional token
     * @return fractional digits and end index, or null
     * @throws IOException if the input cannot be read
     */
    private Match decimalTail(final int start) throws IOException
    {
        Match atom = block(start);
        if (atom == null) return null;
        String digits = decimalDigits(atom, start);
        if (!isUnsignedInteger(digits)) return null;
        int index = atom.end;
        boolean figure = atom.figure;
        // Digit-by-digit forms preserve leading zeros after the decimal separator.
        if (digits.length() == 1) {
            final StringBuilder buf = new StringBuilder(digits);
            while ((atom = block(index)) != null) {
                final String digit = decimalDigits(atom, index);
                if (!isUnsignedInteger(digit) || digit.length() != 1) break;
                buf.append(digit);
                figure |= atom.figure;
                index = atom.end;
            }
            digits = buf.toString();
        }
        return new Match(digits, index, figure);
    }

    /**
     * Reads a decimal block, retaining leading zeros of literal fractional digits.
     * @param atom matched decimal block
     * @param start index of its first token
     * @return canonical digits, without removing leading zeros in the fraction
     * @throws IOException if lookahead fails
     */
    private String decimalDigits(final Match atom, final int start) throws IOException
    {
        if (atom.end == start + 1) {
            final CharTermAttribute raw = at(start).getAttribute(CharTermAttribute.class);
            final StringBuilder digits = new StringBuilder(raw.length());
            for (int i = 0; i < raw.length(); i++) {
                final int digit = Character.digit(raw.charAt(i), 10);
                if (digit < 0) break;
                digits.append((char) ('0' + digit));
            }
            if (digits.length() > 0 && digits.length() == raw.length()) return digits.toString();
        }
        return atom.value.startsWith("?") ? atom.value.substring(1) : atom.value;
    }

    /**
     * Formats a finite decimal in the same canonical form as a numerical literal.
     * @param value ASCII decimal representation
     * @return plain decimal with redundant trailing zeros removed
     */
    private static String canonicalDecimal(final String value)
    {
        return new BigDecimal(value).stripTrailingZeros().toPlainString();
    }

    /**
     * Normalizes a numerical literal without locale-sensitive output.
     * @param raw original numerical term
     * @return canonical numerical term, or null for unsupported syntax
     */
    private String normalizeLiteral(final String raw)
    {
        final StringBuilder b = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            final char c = raw.charAt(i);
            final int digit = Character.digit(c, 10);
            if (digit >= 0) b.append((char) ('0' + digit));
            else if (c == ',' || c == '.') b.append('.');
            else if (c == '−') b.append('-');
            else if (c != '\u00A0' && c != '\u202F' && c != '\u2009') b.append(c);
        }
        final String s = b.toString();
        if (s.isEmpty()) return null;
        final char last = s.charAt(s.length() - 1);
        // Compatibility normalization is safe here only for an isolated vulgar fraction.
        final String frac = (last == 0x00BC || last == 0x00BD || last == 0x00BE
            || (last >= 0x2150 && last <= 0x215E) || last == 0x2189)
            ? Normalizer.normalize(String.valueOf(last), Normalizer.Form.NFKC) : "";
        final int slash = frac.indexOf('⁄');
        if (slash > 0 && slash < frac.length() - 1) {
            try {
                final BigInteger numerator = new BigInteger(frac.substring(0, slash));
                final BigInteger denominator = new BigInteger(frac.substring(slash + 1));
                String whole = s.substring(0, s.length() - 1);
                final boolean negative = whole.startsWith("-");
                if (negative || whole.startsWith("+")) whole = whole.substring(1);
                if (!whole.isEmpty() && !isUnsignedInteger(whole)) return null;
                final BigInteger integer = whole.isEmpty() ? ZERO : new BigInteger(whole);
                BigInteger n = integer.multiply(denominator).add(numerator);
                if (negative) n = n.negate();
                final BigInteger gcd = n.gcd(denominator);
                try {
                    return new BigDecimal(n).divide(new BigDecimal(denominator)).stripTrailingZeros().toPlainString();
                } catch (ArithmeticException nonterminating) {
                    return n.divide(gcd) + "/" + denominator.divide(gcd);
                }
            } catch (NumberFormatException invalid) { return null; }
        }
        int i = 0;
        while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') i++;
        if (i > 0 && i < s.length()) {
            final String suffix = lexicon.get("@suffix:" + s.substring(i));
            if (suffix != null) return new BigInteger(s.substring(0, i)) + suffix;
        }
        // Ordinary integers are the hot path. No BigDecimal allocation is needed.
        final boolean negative = s.startsWith("-");
        final int first = negative || s.startsWith("+") ? 1 : 0;
        if (isUnsignedInteger(s.substring(first))) {
            int significant = first;
            while (significant + 1 < s.length() && s.charAt(significant) == '0') significant++;
            final String digits = s.substring(significant);
            return negative && !digits.equals("0") ? "-" + digits : digits;
        }
        try {
            final BigDecimal number = new BigDecimal(s);
            // Keep explicit scientific notation compact, even for extreme exponents.
            final int exponent = Math.max(s.indexOf('e'), s.indexOf('E'));
            if (exponent >= 0) {
                final String mantissa = new BigDecimal(s.substring(0, exponent)).stripTrailingZeros().toPlainString();
                return mantissa + "e" + new BigInteger(s.substring(exponent + 1));
            }
            return number.stripTrailingZeros().toPlainString();
        } catch (NumberFormatException | ArithmeticException invalid) { return null; }
    }

    /**
     * Resolves a canonical multi-letter Roman numeral with an attached dot.
     * A single-letter initial remains ambiguous.
     * @param raw original spelling
     * @return decimal value, or null
     */
    private String dottedRoman(final String raw)
    {
        if (raw.length() < 3 || !raw.endsWith(".")) return null;
        if (brevidots != null && brevidots.contains(raw)) return null;
        final String stem = raw.substring(0, raw.length() - 1);
        for (int i = 0; i < stem.length(); i++) {
            if ("IVXLCDM".indexOf(stem.charAt(i)) < 0) return null;
        }
        final String value = normalizeRoman(stem);
        return value == null || value.startsWith("?") ? null : value;
    }

    /**
     * Recognizes an uppercase canonical Roman numeral followed by an
     * experimental subdivision letter A–D (case-insensitive suffix).
     * A standalone valid numeral takes precedence. Single-letter prefixes
     * are candidates; direct recognition is limited by lexical evidence.
     * @param raw original spelling
     * @return uppercase label or null
     */
    private String romanStage(final String raw)
    {
        final int end = raw.length() - 1;
        if (end < 1 || end > 15) return null;
        final char suffix = Character.toUpperCase(raw.charAt(end));
        if (suffix < 'A' || suffix > 'D') return null;
        for (int i = 0; i < end; i++) {
            if ("IVXLCDM".indexOf(raw.charAt(i)) < 0) return null;
        }
        final String prefix = raw.substring(0, end);
        final String value = normalizeRoman(prefix);
        if (value == null) return null;
        final String label = prefix + suffix;
        return normalizeRoman(label) == null ? label : null;
    }

    /**
     * Returns an unprotected stage candidate at a buffered position.
     * @param index token index relative to the head
     * @return normalized stage candidate, or null
     * @throws IOException if lookahead fails
     */
    private String stageAt(final int index) throws IOException
    {
        final AttributeSource slot = at(index);
        if (slot == null || slot.getAttribute(KeywordAttribute.class).isKeyword()
                || slot.getAttribute(PosAttribute.class).getPos() != TOKEN.ordinal()
                || slot.getAttribute(PositionLengthAttribute.class).getPositionLength() != 1
                || slot.getAttribute(PositionIncrementAttribute.class).getPositionIncrement() == 0) return null;
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        if (term.length() < 2 || term.length() > 16 || !Char.isRoman(term.charAt(0))
                || (ucwords != null && ucwords.contains(term))
                || (propn != null && propn.contains(term))) return null;
        final String raw = term.toString();
        final String stage = romanStage(raw);
        if (stage == null) return null;
        // A listed abbreviation takes precedence only when the dot is present.
        // Inline markup can separate its dot from the surface token.
        if (brevidots != null && brevidots.contains(raw + ".")) {
            final AttributeSource next = at(index + 1);
            if (isDot(next) && next.getAttribute(OffsetAttribute.class).startOffset()
                    > slot.getAttribute(OffsetAttribute.class).endOffset()) return null;
        }
        return stage;
    }

    /**
     * Tests a separately emitted single dot without consuming it.
     * @param slot live or buffered token, or null
     * @return true for a literal punctuation dot
     */
    private static boolean isDot(final AttributeSource slot)
    {
        if (slot == null) return false;
        final Upos pos = get(slot.getAttribute(PosAttribute.class).getPos());
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        return pos != null && pos.base() == PUNCT && term.length() == 1 && term.charAt(0) == '.';
    }

    /**
     * Recognizes established multi-letter Roman stages and isolated subdivisions
     * of I, V or X when no competing lexical reading is attested. Other short
     * forms and lexical homographs still require sibling evidence.
     * @param stage validated uppercase stage label
     * @return true if no neighbouring subdivision is required
     */
    private boolean directStage(final String stage)
    {
        if (stage.length() > 2) return true;
        if (words == null || "IVX".indexOf(stage.charAt(0)) < 0) return false;
        return !hasWord(stage) && !hasWord(stage.toLowerCase(Locale.ROOT))
            && !hasWord(stage.substring(0, 1) + stage.substring(1).toLowerCase(Locale.ROOT));
    }

    /**
     * Tests actual lexical mappings rather than mere membership of the interner.
     * @param form spelling to look up
     * @return true if the spelling has an attested reading
     */
    private boolean hasWord(final String form)
    {
        final int id = words.ord(form);
        return id >= 0 && (words.uniquePos(id) != LemmaLexicon.ANY_POS
            || words.lemmaId(id) >= 0);
    }

    /**
     * Tests a local enumeration of different subdivisions of the same Roman stage.
     * @param left first candidate
     * @param right second candidate
     * @return true for sibling labels, for example IA and IB
     */
    private static boolean relatedStages(final String left, final String right)
    {
        if (left == null || right == null || left.length() != right.length() || left.equals(right)) return false;
        return left.regionMatches(0, right, 0, left.length() - 1);
    }

    /**
     * Tests a comma, semicolon or coordinating conjunction separating stage labels.
     * @param slot live or buffered token
     * @return true for an eligible list separator
     */
    private static boolean stageSeparator(final AttributeSource slot)
    {
        if (slot == null || slot.getAttribute(PositionIncrementAttribute.class).getPositionIncrement() != 1
                || slot.getAttribute(PositionLengthAttribute.class).getPositionLength() != 1
                || slot.getAttribute(KeywordAttribute.class).isKeyword()) return false;
        final int pos = slot.getAttribute(PosAttribute.class).getPos();
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        if (pos == PUNCTclause.ordinal()) {
            return term.length() == 1 && (term.charAt(0) == ',' || term.charAt(0) == ';');
        }
        return (pos == TOKEN.ordinal() || pos == CCONJ.ordinal())
            && term.length() == 2 && term.charAt(0) == 'e' && term.charAt(1) == 't';
    }

    /**
     * Annotates an accepted stage without collapsing adjacent positions.
     * @param stage normalized experimental label
     */
    private void emitStage(final String stage)
    {
        posAtt.setPos(SYM.ordinal());
        lemmaAtt.setEmpty();
        lemmaAtt.append(stage);
        keywordAtt.setKeyword(true);
        previousStage = stage;
        stageSeparated = false;
    }

    /**
     * Recognizes a single-token hyphenated sequence of valid Roman numerals.
     * Each component must start with an uppercase Roman letter and be a valid
     * canonical numeral, including single-letter endpoints. Component order
     * is retained, not interpreted as an interval.
     * @param raw original spelling
     * @return hyphen-separated decimal values or null
     */
    private String romanSequence(final String raw)
    {
        if (raw.indexOf('-') < 0 && raw.indexOf('\u2010') < 0 && raw.indexOf('\u2011') < 0) return null;
        final String[] parts = raw.split("[-\u2010\u2011]", -1);
        final StringBuilder value = new StringBuilder();
        for (final String part : parts) {
            if (part.isEmpty() || "IVXLCDM".indexOf(part.charAt(0)) < 0) return null;
            final String roman = part.toUpperCase(Locale.ROOT);
            for (int i = 0; i < roman.length(); i++) {
                if ("IVXLCDM".indexOf(roman.charAt(i)) < 0) return null;
            }
            final String number = normalizeRoman(roman);
            if (number == null) return null;
            if (value.length() != 0) value.append('-');
            value.append(number.startsWith("?") ? number.substring(1) : number);
        }
        return value.toString();
    }

    /**
     * Parses uppercase, canonical Roman notation and optional localized suffixes.
     * Single-letter ASCII Romans are ambiguous unless explicitly marked with
     * a superscript ordinal suffix. Common French grammatical words such as
     * Le, Les, Ce, Ces, De, Des, Me and Mes are not numerical candidates.
     * @param raw original token, including case
     * @return canonical cardinal or ordinal, prefixed with '?' if ambiguous,
     *         or null if not a valid Roman numeral
     */
    private String normalizeRoman(final String raw)
    {
        if (raw.isEmpty() || !Char.isRoman(raw.charAt(0))) return null;
        final StringBuilder roman = new StringBuilder();
        int i = 0;
        while (i < raw.length()) {
            final char c = raw.charAt(i);
            if ("IVXLCDM".indexOf(c) >= 0) roman.append(c);
            else if (c >= '\u2160' && c <= '\u216F') roman.append(Normalizer.normalize(String.valueOf(c), Normalizer.Form.NFKC));
            else break;
            i++;
        }
        if (roman.length() == 0 || roman.length() > 15) return null;
        final String suffix = i == raw.length() ? "" : lexicon.get("@suffix:" + raw.substring(i));
        if (suffix == null) return null;
        final boolean single = roman.length() == 1 && raw.charAt(0) < '\u2160';
        // Do not propose numerical lemmas for ordinary grammatical words.
        if (single && "LCDM".indexOf(raw.charAt(0)) >= 0
                && (raw.substring(i).equalsIgnoreCase("e") || raw.substring(i).equalsIgnoreCase("es"))) return null;
        final boolean ambiguous = single && (i == raw.length() || !raw.substring(i).codePoints()
            .allMatch(c -> Character.getType(c) == Character.MODIFIER_LETTER));
        int value = 0;
        int previous = 0;
        for (int p = roman.length() - 1; p >= 0; p--) {
            final int current = switch (roman.charAt(p)) {
                case 'I' -> 1; case 'V' -> 5; case 'X' -> 10; case 'L' -> 50;
                case 'C' -> 100; case 'D' -> 500; case 'M' -> 1000; default -> 0;
            };
            value += current < previous ? -current : current;
            previous = Math.max(previous, current);
        }
        if (value < 1 || value > 3999) return null;
        // The French ordinal suffix -er/-re is valid only for the first ordinal.
        if ("er".equals(suffix) && value != 1) return null;
        final String[] thousands = {"", "M", "MM", "MMM"};
        final String[] hundreds = {"", "C", "CC", "CCC", "CD", "D", "DC", "DCC", "DCCC", "CM"};
        final String[] tens = {"", "X", "XX", "XXX", "XL", "L", "LX", "LXX", "LXXX", "XC"};
        final String[] units = {"", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX"};
        final String canonical = thousands[value / 1000] + hundreds[value / 100 % 10]
            + tens[value / 10 % 10] + units[value % 10];
        return canonical.contentEquals(roman) ? (ambiguous ? "?" : "") + value + suffix : null;
    }

    /**
     * Canonicalizes lexical hyphenation for dictionary lookup only.
     * @param form original word or expression
     * @return space-separated lookup form
     */
    private static String wordKey(final String form)
    {
        return form.replace('-', ' ').replace('‐', ' ').replace('‑', ' ');
    }

    /**
     * Tests for a nonempty unsigned ASCII integer.
     * @param s candidate string
     * @return whether all characters are digits
     */
    private static boolean isUnsignedInteger(final String s)
    {
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) < '0' || s.charAt(i) > '9') return false;
        return true;
    }

    /**
     * Extracts the integer part of an unsigned cardinal or ordinal.
     * @param s canonical block
     * @return numeric value, or null
     */
    private static BigInteger integerPart(final String s)
    {
        final String digits = s.substring(0, s.length() - ordinalSuffix(s).length());
        return isUnsignedInteger(digits) ? new BigInteger(digits) : null;
    }

    /**
     * Returns the suffix of a canonical ordinal (not a scientific exponent).
     * @param s canonical number
     * @return ordinal suffix or empty string
     */
    private static String ordinalSuffix(final String s)
    {
        if (s.endsWith("er") && isUnsignedInteger(s.substring(0, s.length() - 2))) return "er";
        if (s.endsWith("e") && isUnsignedInteger(s.substring(0, s.length() - 1))) return "e";
        return "";
    }

    /**
     * Tests whether a canonical number is ordinal.
     * @param s canonical number
     * @return whether an ordinal suffix is present
     */
    private static boolean isOrdinal(final String s)
    {
        return !ordinalSuffix(s).isEmpty();
    }
}

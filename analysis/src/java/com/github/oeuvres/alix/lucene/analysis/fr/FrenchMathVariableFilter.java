package com.github.oeuvres.alix.lucene.analysis.fr;

import java.io.IOException;

import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.KeywordAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionLengthAttribute;
import org.apache.lucene.util.AttributeSource;

import com.github.oeuvres.alix.common.Upos;
import com.github.oeuvres.alix.lucene.analysis.TokenStateQueue;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.BoundaryAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.LemmaAttribute;
import com.github.oeuvres.alix.util.Char;

/**
 * Protects mathematical variables before lexical normalization.
 * Strong evidence includes a single letter with an index or punctuation prime,
 * short subscripted letter groups (Pr₁), consecutive indexed groups (A₁b₁c₁),
 * and short Latin/Greek labels (Pαβ). Each group of a concatenated indexed
 * expression must carry its own strong suffix: A₁et is not accepted as a whole.
 * Bare letters, short ASCII labels (A1, B2), short Greek sequences, ASCII apostrophes and letter
 * superscripts require contextual evidence. Ordinary words, Roman ordinals,
 * initials and editorial keywords are not changed merely because of their shape.
 * Detached script characters are tagged SYM. Geometrical labels supported by
 * context carry SYMmath and the lemma [géométrie]. Surface terms, offsets and
 * positions are unchanged.
 *
 * <p>Run after markup boundary recognition and before clitic splitting,
 * dictionary replacement and numerical recognition.
 * Protected variables carry SYMmath and KeywordAttribute. The clitic splitter must respect the keyword
 * flag and must not propagate a preceding boundary to split-off tokens.</p>
 */
public final class FrenchMathVariableFilter extends TokenFilter
{
    /** Maximum number of plain letters in one indexed group. */
    private static final int MAX_GROUP = 3;
    /** Maximum number of letters from either script in a bare mixed label. */
    private static final int MAX_MIXED = 2;
    /** Largest inspected window: operand, operator, operand, optional variable. */
    private static final int LOOKAHEAD = 4;
    /** No pending lexical cue. */
    private static final int NONE = 0;
    /** A mathematical cue was just emitted. */
    private static final int CUE = 1;
    /** One bridge word has followed a mathematical cue. */
    private static final int BRIDGE = 2;
    /** A protected variable was just emitted. */
    private static final int VARIABLE = 1;
    /** A list connector has followed a protected variable. */
    private static final int CONNECTOR = 2;

    /** Canonical lemma for recognized geometrical labels. */
    public static final String GEOMETRY = "[géométrie]";
    private final LemmaAttribute lemmaAtt = addAttribute(LemmaAttribute.class);
    private final CharTermAttribute termAtt = addAttribute(CharTermAttribute.class);
    private final PosAttribute posAtt = addAttribute(PosAttribute.class);
    private final KeywordAttribute keywordAtt = addAttribute(KeywordAttribute.class);
    private final BoundaryAttribute boundaryAtt = addAttribute(BoundaryAttribute.class);
    private final PositionIncrementAttribute incrAtt = addAttribute(PositionIncrementAttribute.class);
    private final PositionLengthAttribute lenAtt = addAttribute(PositionLengthAttribute.class);
    private final CharArraySet cues;
    private final CharArraySet bridges;
    private final CharArraySet conjunctions;
    private final CharArraySet geometryCues;
    private final CharArraySet protectedLabels;
    private TokenStateQueue queue;
    private boolean exhausted;
    private int cueState;
    private int listState;
    private int geometryCueState;
    private boolean geometryList;

    /**
     * Creates a language-independent recognizer for explicit formulas and
     * indexed variables. Commas may coordinate capital-letter variables.
     * @param input upstream token stream
     */
    public FrenchMathVariableFilter(final TokenStream input)
    {
        this(input, CharArraySet.EMPTY_SET, CharArraySet.EMPTY_SET, CharArraySet.EMPTY_SET);
    }

    /**
     * Creates a recognizer with optional language-specific mathematical cues.
     * @param input upstream token stream
     * @param cues nouns introducing mathematical labels, such as classe
     * @param bridges words permitted once between a cue and a label, such as entre
     * @param conjunctions words coordinating variables, such as et or ou
     */
    public FrenchMathVariableFilter(final TokenStream input, final CharArraySet cues,
        final CharArraySet bridges, final CharArraySet conjunctions)
    {
        this(input, cues, bridges, conjunctions, CharArraySet.EMPTY_SET, CharArraySet.EMPTY_SET);
    }

    /**
     * Creates a recognizer with separate geometric cues and protected uppercase forms.
     * @param input upstream token stream
     * @param cues general mathematical cue words
     * @param bridges words permitted between a cue and a label
     * @param conjunctions words coordinating labels
     * @param geometryCues nouns introducing geometrical labels
     * @param protectedLabels known uppercase words and acronyms, matched exactly
     */
    public FrenchMathVariableFilter(final TokenStream input, final CharArraySet cues,
        final CharArraySet bridges, final CharArraySet conjunctions,
        final CharArraySet geometryCues, final CharArraySet protectedLabels)
    {
        super(input);
        this.geometryCues = geometryCues;
        this.protectedLabels = protectedLabels;
        this.cues = cues;
        this.bridges = bridges;
        this.conjunctions = conjunctions;
    }

    /**
     * Emits the next token, protecting variables supported by their shape or context.
     * @return true if a token is emitted
     * @throws IOException if reading the upstream stream fails
     */
    @Override
    public boolean incrementToken() throws IOException
    {
        if (queue == null || queue.isEmpty()) {
            if (exhausted || !input.incrementToken()) {
                exhausted = true;
                return false;
            }
            markDetachedScript(this);
            if (!operand(this) && !geometryLabel(this)) {
                remember(this);
                return true;
            }
            if (queue == null) queue = new TokenStateQueue(LOOKAHEAD, this);
            queue.addLast(this);
        }
        final AttributeSource left = queue.get(0);
        if (barrier(left)) clearContext();
        if (geometryLabel(left)) {
            if (geometryCueState != NONE || (geometryList && listState == CONNECTOR)
                    || consecutiveGeometry(left)) {
                protectGeometry(left);
            }
            if (connector(at(1))) {
                final AttributeSource right = at(2);
                if (geometryLabel(right) && (geometryMarked(left) || adjoiningSegments(left, right))) {
                    protectGeometry(left);
                    protectGeometry(right);
                }
            }
            if (operator(at(1))) {
                final AttributeSource right = at(2);
                if (geometryLabel(right) && !(romanLetters(left) && romanLetters(right))) {
                    protectGeometry(left);
                    protectGeometry(right);
                }
            }
        }
        if (variable(left)) {
            // Indexed groups and short mixed-script labels need no additional cue.
            if (strongNotation(left) || (capital(left) && ((!dotted(left) && cueState != NONE)
                    || listState == CONNECTOR))) {
                protect(left);
            }
            // A, B / A et B are labels, not ordinary French lexical items.
            // Do not infer mathematical notation from a list of Roman numerals alone.
            if (capital(left) && connector(at(1))) {
                final AttributeSource right = at(2);
                if (capital(right) && !(roman(left) && roman(right))) {
                    protect(left);
                    protect(right);
                }
            }
        }
        if (operand(left)) {
            final AttributeSource op = at(1);
            if (operator(op)) {
                final AttributeSource right = at(2);
                if (operand(right)) {
                    protect(left);
                    protect(right);
                    // A = 2 A: a trailing single-letter factor belongs to the expression.
                    if (variable(left) && number(right)) protect(at(3));
                }
            }
        }
        queue.removeFirst(this);
        remember(this);
        return true;
    }

    /**
     * Resets the lookahead, context and exhaustion state for analyzer reuse.
     * @throws IOException if the upstream stream cannot reset
     */
    @Override
    public void reset() throws IOException
    {
        super.reset();
        if (queue != null) queue.clear();
        exhausted = false;
        clearContext();
    }

    /** Clears mathematical and geometrical context at a structural barrier or reset. */
    private void clearContext()
    {
        cueState = listState = geometryCueState = NONE;
        geometryList = false;
    }

    /**
     * Tests a two- to four-letter uppercase label, excluding configured acronyms.
     * The shape alone is not normally sufficient evidence for geometry.
     * @param slot current or buffered token, possibly null
     * @return true for an eligible geometrical label
     */
    private boolean geometryLabel(final AttributeSource slot)
    {
        if (slot == null) return false;
        if (geometryMarked(slot)) return true;
        if (slot.getAttribute(PosAttribute.class).getPos() != Upos.TOKEN.ordinal()
                || slot.getAttribute(KeywordAttribute.class).isKeyword()) return false;
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        return geometryShape(term) && !protectedLabels.contains(term.buffer(), 0, term.length());
    }

    /**
     * Tests the ASCII shape of a short uppercase point sequence.
     * @param term surface token
     * @return true for two to four capital letters
     */
    private static boolean geometryShape(final CharSequence term)
    {
        if (term.length() < 2 || term.length() > 4) return false;
        for (int i = 0; i < term.length(); i++) {
            final char c = term.charAt(i);
            if (c < 'A' || c > 'Z') return false;
        }
        return true;
    }

    /**
     * Recognizes conventional sequences of four consecutively named points, e.g. ABCD.
     * @param slot eligible geometrical label
     * @return true for a four-letter consecutive sequence
     */
    private static boolean consecutiveGeometry(final AttributeSource slot)
    {
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        if (term.length() != 4) return false;
        for (int i = 1; i < 4; i++) {
            if (term.charAt(i) != term.charAt(i - 1) + 1) return false;
        }
        return true;
    }

    /**
     * Tests whether two two-letter segments share an endpoint, as in AB et BC.
     * @param left first eligible label
     * @param right second eligible label
     * @return true for different two-letter labels sharing a point
     */
    private static boolean adjoiningSegments(final AttributeSource left, final AttributeSource right)
    {
        final CharTermAttribute a = left.getAttribute(CharTermAttribute.class);
        final CharTermAttribute b = right.getAttribute(CharTermAttribute.class);
        if (a.length() != 2 || b.length() != 2 || (romanLetters(left) && romanLetters(right))) return false;
        if (a.charAt(0) == b.charAt(0) && a.charAt(1) == b.charAt(1)) return false;
        return a.charAt(0) == b.charAt(0) || a.charAt(0) == b.charAt(1)
            || a.charAt(1) == b.charAt(0) || a.charAt(1) == b.charAt(1);
    }

    /**
     * Checks whether an eligible label contains only letters used as Roman numerals.
     * @param slot geometrical candidate
     * @return true for an all-Roman alphabet sequence
     */
    private static boolean romanLetters(final AttributeSource slot)
    {
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        for (int i = 0; i < term.length(); i++) {
            if ("IVXLCDM".indexOf(term.charAt(i)) < 0) return false;
        }
        return true;
    }

    /**
     * Tests whether this filter has already recognized a geometrical label.
     * @param slot token, possibly null
     * @return true for a protected geometrical annotation
     */
    private static boolean geometryMarked(final AttributeSource slot)
    {
        return slot != null && slot.getAttribute(PosAttribute.class).getPos() == Upos.SYMmath.ordinal()
            && slot.getAttribute(KeywordAttribute.class).isKeyword()
            && GEOMETRY.contentEquals(slot.getAttribute(LemmaAttribute.class));
    }

    /**
     * Protects a geometrical label while preserving the surface and offsets.
     * @param slot eligible geometrical label
     */
    private static void protectGeometry(final AttributeSource slot)
    {
        slot.getAttribute(PosAttribute.class).setPos(Upos.SYMmath.ordinal());
        slot.getAttribute(KeywordAttribute.class).setKeyword(true);
        slot.getAttribute(LemmaAttribute.class).setEmpty();
        slot.getAttribute(LemmaAttribute.class).append(GEOMETRY);
    }

    /**
     * Classifies a token consisting only of detached script characters as SYM.
     * Their function (index, exponent, footnote) is not inferred from typography.
     * @param slot current or buffered token
     */
    private static void markDetachedScript(final AttributeSource slot)
    {
        final int pos = slot.getAttribute(PosAttribute.class).getPos();
        if ((pos != Upos.TOKEN.ordinal() && pos != Upos.NUM.ordinal())
                || slot.getAttribute(KeywordAttribute.class).isKeyword()) return;
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        if (!detachedScript(term)) return;
        slot.getAttribute(PosAttribute.class).setPos(Upos.SYM.ordinal());
        slot.getAttribute(KeywordAttribute.class).setKeyword(true);
    }

    /**
     * Tests for a nonempty run of standalone script letters or numbers.
     * Ordinal indicators and compatibility signs such as trademarks are excluded.
     * @param term surface token
     * @return true for detached subscript or superscript letters and numbers
     */
    private static boolean detachedScript(final CharSequence term)
    {
        if (term.length() == 0) return false;
        for (int i = 0; i < term.length(); i++) {
            final char c = term.charAt(i);
            if (c == 'º' || c == 'ª' || Char.isPrime(c)) return false;
            if (!Char.isSubscript(c) && !Char.isSuperscript(c)) return false;
            if (!Char.isLetter(c) && Character.getType(c) != Character.OTHER_NUMBER) return false;
        }
        return true;
    }

    /**
     * Tests a short uppercase ASCII label with a decimal index. Such forms
     * are only candidates: operator, cue or coordinated-label context is
     * required before they are protected as mathematical notation.
     * @param term token under consideration
     * @param end exclusive end, without a retained abbreviation dot
     * @return true for one or two capital letters and one to three digits
     */
    private static boolean asciiLabel(final CharSequence term, final int end)
    {
        int i = 0;
        while (i < end && term.charAt(i) >= 'A' && term.charAt(i) <= 'Z') i++;
        if (i < 1 || i > 2 || end - i < 1 || end - i > 3) return false;
        while (i < end) {
            final char c = term.charAt(i++);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    /**
     * Retrieves a contiguous token without looking across a structural boundary or gap.
     * @param index zero-based lookahead index
     * @return buffered token, or null at a barrier or end of input
     * @throws IOException if reading fails
     */
    private AttributeSource at(final int index) throws IOException
    {
        for (int i = 1; i <= index; i++) {
            if (queue.size() <= i) {
                if (exhausted || !input.incrementToken()) {
                    exhausted = true;
                    return null;
                }
                markDetachedScript(this);
                queue.addLast(this);
            }
            final AttributeSource slot = queue.get(i);
            if (barrier(slot)) return null;
        }
        return queue.get(index);
    }

    /**
     * Checks for a boundary, position gap, or non-unit position length before a token.
     * @param slot buffered or live token
     * @return true if contextual evidence must not cross the token's leading edge
     */
    private static boolean barrier(final AttributeSource slot)
    {
        return slot.getAttribute(BoundaryAttribute.class).getBoundary() != BoundaryAttribute.NONE
            || slot.getAttribute(PositionIncrementAttribute.class).getPositionIncrement() != 1
            || slot.getAttribute(PositionLengthAttribute.class).getPositionLength() != 1;
    }

    /**
     * Tests a variable candidate beginning with an uppercase letter.
     * @param slot buffered token, possibly null
     * @return true for a capital-letter variable candidate
     */
    private static boolean capital(final AttributeSource slot)
    {
        return variable(slot) && Char.isUpperCase(slot.getAttribute(CharTermAttribute.class).charAt(0));
    }

    /**
     * Tests a comma or configured conjunction separating labels.
     * @param slot buffered token, possibly null
     * @return true for a list connector
     */
    private boolean connector(final AttributeSource slot)
    {
        if (slot == null || slot.getAttribute(KeywordAttribute.class).isKeyword()) return false;
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        return (term.length() == 1 && term.charAt(0) == ',')
            || conjunctions.contains(term.buffer(), 0, term.length());
    }

    /**
     * Tests a final dot retained by the tokenizer's abbreviation policy.
     * @param slot buffered variable candidate
     * @return true when the form ends in a dot
     */
    private static boolean dotted(final AttributeSource slot)
    {
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        return term.length() != 0 && term.charAt(term.length() - 1) == '.';
    }

    /**
     * Tests for notation that can be protected without a contextual cue.
     * @param slot buffered variable candidate
     * @return true for an indexed form or a short Latin/Greek label
     */
    private static boolean strongNotation(final AttributeSource slot)
    {
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        final int end = term.length() - (dotted(slot) ? 1 : 0);
        return indexedGroups(term, end) || mixedLabel(term, end)
            || (singleLetter(term, end) && hasStrongSuffix(term, 1, end, false));
    }

    /**
     * Recognizes a single base letter followed only by notation suffixes.
     * @param term original token
     * @param end exclusive end, without a retained abbreviation dot
     * @return true for the original single-letter variable grammar
     */
    private static boolean singleLetter(final CharSequence term, final int end)
    {
        if (end == 0) return false;
        final char first = term.charAt(0);
        if (!Char.isLetter(first) || suffix(first)) return false;
        for (int i = 1; i < end; i++) {
            if (!suffix(term.charAt(i))) return false;
        }
        return true;
    }

    /**
     * Tests whether a character is admissible after a variable base.
     * @param c UTF-16 code unit
     * @return true for a script character or prime
     */
    private static boolean suffix(final char c)
    {
        return c == '\'' || Char.isPrime(c) || Char.isSubscript(c) || Char.isSuperscript(c);
    }

    /**
     * Checks for an unambiguous index or punctuation prime in a suffix.
     * A letter superscript or ASCII apostrophe alone is not strong evidence.
     * @param term token containing the suffix
     * @param start inclusive suffix start
     * @param end exclusive suffix end
     * @param subscriptOnly require a subscript for a multi-letter base,
     *                      leaving superscripted measurement units to QuantityFilter
     * @return true if the suffix provides the required mathematical evidence
     */
    private static boolean hasStrongSuffix(final CharSequence term, final int start, final int end,
        final boolean subscriptOnly)
    {
        for (int i = start; i < end; i++) {
            final char c = term.charAt(i);
            if (Char.isSubscript(c)) return true;
            if (!subscriptOnly && ((Char.isPrime(c) && !Char.isLetter(c))
                    || (Char.isSuperscript(c) && Character.getType(c) == Character.OTHER_NUMBER))) return true;
        }
        return false;
    }

    /**
     * Tests a plain ASCII Latin letter, excluding digits and script characters.
     * @param c UTF-16 code unit
     * @return true for a Latin letter in the restricted notation alphabet
     */
    private static boolean latin(final char c)
    {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    /**
     * Tests an ordinary unaccented Greek letter or a common mathematical variant.
     * @param c UTF-16 code unit
     * @return true for a letter in the restricted Greek notation alphabet
     */
    private static boolean greek(final char c)
    {
        return (c >= 'Α' && c <= 'Ω' && c != '\u03A2') || (c >= 'α' && c <= 'ω')
            || "ϑϕϖϱϵϰ".indexOf(c) >= 0;
    }

    /**
     * Recognizes one or more short indexed groups, each with its own strong suffix.
     * Multi-letter bases require a subscript, not merely a superscript.
     * Rejects an unindexed trailing letter group, which may be glued prose.
     * @param term original token
     * @param end exclusive end, without a retained abbreviation dot
     * @return true for a complete indexed expression
     */
    private static boolean indexedGroups(final CharSequence term, final int end)
    {
        int i = 0;
        while (i < end) {
            final int start = i;
            while (i < end && (latin(term.charAt(i)) || greek(term.charAt(i)))) {
                if (++i - start > MAX_GROUP) return false;
            }
            if (i == start) return false;
            final int suffixStart = i;
            while (i < end && suffix(term.charAt(i))) i++;
            if (!hasStrongSuffix(term, suffixStart, i, suffixStart - start > 1)) return false;
        }
        return i != 0;
    }

    /**
     * Recognizes a short Latin label containing Greek indices written on the baseline.
     * A Latin initial and at most two letters from each script limit false positives
     * caused by mixed-script OCR or foreign prose.
     * @param term original token
     * @param end exclusive end, without a retained abbreviation dot
     * @return true for a short mixed-script label
     */
    private static boolean mixedLabel(final CharSequence term, final int end)
    {
        if (end < 2 || end > 2 * MAX_MIXED || !latin(term.charAt(0))) return false;
        int latinCount = 0;
        int greekCount = 0;
        for (int i = 0; i < end; i++) {
            final char c = term.charAt(i);
            if (latin(c)) latinCount++;
            else if (greek(c)) greekCount++;
            else return false;
        }
        return latinCount <= MAX_MIXED && greekCount > 0 && greekCount <= MAX_MIXED;
    }

    /**
     * Tests a short unaccented Greek sequence that requires contextual evidence.
     * @param term original token
     * @param end exclusive end, without a retained abbreviation dot
     * @return true for two or three Greek letters
     */
    private static boolean greekSequence(final CharSequence term, final int end)
    {
        if (end < 2 || end > MAX_GROUP) return false;
        for (int i = 0; i < end; i++) {
            if (!greek(term.charAt(i))) return false;
        }
        return true;
    }

    /**
     * Tests a literal number emitted by the tokenizer.
     * @param slot buffered token, possibly null
     * @return true for a raw or confirmed cardinal number
     */
    private static boolean number(final AttributeSource slot)
    {
        if (slot == null) return false;
        final int pos = slot.getAttribute(PosAttribute.class).getPos();
        return pos == Upos.NUM.ordinal() || pos == Upos.NUMcard.ordinal();
    }

    /**
     * Tests a simple mathematical operand.
     * @param slot buffered token, possibly null
     * @return true for a variable candidate or literal number
     */
    private static boolean operand(final AttributeSource slot)
    {
        return number(slot) || variable(slot);
    }

    /**
     * Tests an explicit mathematical operator, excluding ambiguous punctuation,
     * hyphens, units, and wildcard asterisks.
     * @param slot buffered token, possibly null
     * @return true for an accepted operator
     */
    private static boolean operator(final AttributeSource slot)
    {
        if (slot == null || slot.getAttribute(PosAttribute.class).getPos() != Upos.SYMmath.ordinal())
            return false;
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        return term.length() == 1 && "=≠≡<>≤≥+−×÷∈∉⊂⊃⊆⊇∪∩∧∨⇒⇔→↔≈∼±∓".indexOf(term.charAt(0)) >= 0;
    }

    /**
     * Protects a variable without changing its original spelling or position.
     * @param slot buffered candidate, possibly null
     */
    private static void protect(final AttributeSource slot)
    {
        if (!variable(slot)) return;
        slot.getAttribute(PosAttribute.class).setPos(Upos.SYMmath.ordinal());
        slot.getAttribute(KeywordAttribute.class).setKeyword(true);
    }

    /**
     * Updates preceding-token context after one token has been emitted.
     * @param slot live token
     */
    private void remember(final AttributeSource slot)
    {
        if (barrier(slot)) clearContext();
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        if (geometryMarked(slot)) {
            geometryList = true;
            listState = VARIABLE;
            cueState = geometryCueState = NONE;
            return;
        }
        geometryList = geometryList && listState == VARIABLE && connector(slot);
        if (slot.getAttribute(KeywordAttribute.class).isKeyword()) {
            geometryCueState = NONE;
        }
        else if (geometryCues.contains(term.buffer(), 0, term.length())) {
            geometryCueState = CUE;
        }
        else if (geometryCueState == CUE && bridges.contains(term.buffer(), 0, term.length())) {
            geometryCueState = BRIDGE;
        }
        else geometryCueState = NONE;
        final boolean protectedVariable = slot.getAttribute(KeywordAttribute.class).isKeyword()
            && slot.getAttribute(PosAttribute.class).getPos() == Upos.SYMmath.ordinal() && variable(slot);
        if (protectedVariable) {
            listState = VARIABLE;
            cueState = NONE;
            return;
        }
        listState = listState == VARIABLE && connector(slot) ? CONNECTOR : NONE;
        if (slot.getAttribute(KeywordAttribute.class).isKeyword()) {
            cueState = NONE;
        }
        else if (cues.contains(term.buffer(), 0, term.length())) {
            cueState = CUE;
        }
        else if (cueState == CUE && bridges.contains(term.buffer(), 0, term.length())) {
            cueState = BRIDGE;
        }
        else {
            cueState = NONE;
        }
    }

    /**
     * Tests a bare Roman-numeral letter, which may be a section or stage label.
     * @param slot buffered variable candidate
     * @return true for an isolated Roman-numeral letter
     */
    private static boolean roman(final AttributeSource slot)
    {
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        return (term.length() == 1 || term.length() == 2 && dotted(slot))
            && "IVXLCDM".indexOf(term.charAt(0)) >= 0;
    }

    /**
     * Tests the shape and annotation of a candidate variable. Some admissible
     * shapes need additional evidence from an operator, cue or coordinated list.
     * @param slot buffered token, possibly null
     * @return true if the token can represent mathematical notation
     */
    private static boolean variable(final AttributeSource slot)
    {
        if (slot == null) return false;
        final int pos = slot.getAttribute(PosAttribute.class).getPos();
        if (pos != Upos.TOKEN.ordinal() && pos != Upos.SYMmath.ordinal()) return false;
        if (pos != Upos.SYMmath.ordinal() && slot.getAttribute(KeywordAttribute.class).isKeyword()) return false;
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        final int end = term.length() - (dotted(slot) ? 1 : 0);
        return singleLetter(term, end) || indexedGroups(term, end)
            || mixedLabel(term, end) || greekSequence(term, end) || asciiLabel(term, end);
    }
}

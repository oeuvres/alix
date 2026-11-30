package com.github.oeuvres.alix.lucene.analysis;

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
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.BoundaryAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;
import com.github.oeuvres.alix.util.Char;

/**
 * Protects mathematical variables before lexical normalization. A single
 * letter with a subscript, numeric superscript or punctuation prime is strong
 * evidence. Bare letters, ASCII apostrophes and letter superscripts require
 * explicit operators, configured lexical cues, or a coordinated list of capital
 * letters. Isolated letters and initials remain ordinary tokens. No terms,
 * offsets or positions are changed.
 *
 * <p>Run after markup boundary recognition but before clitic splitting,
 * dictionary replacement and numerical recognition. Protected variables carry
 * SYMmath and KeywordAttribute. The clitic splitter must respect the keyword
 * flag and must not propagate a preceding boundary to split-off tokens.</p>
 */
public final class MathVariableFilter extends TokenFilter
{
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

    private final CharTermAttribute termAtt = addAttribute(CharTermAttribute.class);
    private final PosAttribute posAtt = addAttribute(PosAttribute.class);
    private final KeywordAttribute keywordAtt = addAttribute(KeywordAttribute.class);
    private final BoundaryAttribute boundaryAtt = addAttribute(BoundaryAttribute.class);
    private final PositionIncrementAttribute incrAtt = addAttribute(PositionIncrementAttribute.class);
    private final PositionLengthAttribute lenAtt = addAttribute(PositionLengthAttribute.class);
    private final CharArraySet cues;
    private final CharArraySet bridges;
    private final CharArraySet conjunctions;
    private TokenStateQueue queue;
    private boolean exhausted;
    private int cueState;
    private int listState;

    /**
     * Creates a language-independent recognizer for explicit formulas and
     * indexed variables. Commas may coordinate capital-letter variables.
     * @param input upstream token stream
     */
    public MathVariableFilter(final TokenStream input)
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
    public MathVariableFilter(final TokenStream input, final CharArraySet cues,
        final CharArraySet bridges, final CharArraySet conjunctions)
    {
        super(input);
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
            if (!operand(this)) {
                remember(this);
                return true;
            }
            if (queue == null) queue = new TokenStateQueue(LOOKAHEAD, this);
            queue.addLast(this);
        }
        final AttributeSource left = queue.get(0);
        if (barrier(left)) cueState = listState = NONE;
        if (variable(left)) {
            // Indexed forms and genuine Unicode primes are stronger evidence than a bare letter.
            if (indexed(left) || (capital(left) && ((!dotted(left) && cueState != NONE)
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
        cueState = listState = NONE;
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
     * Tests for strong typographic evidence. A letter superscript may mark
     * an abbreviation, an ASCII apostrophe may mark elision, and modifier-letter
     * primes may belong to transliteration; these require additional context.
     * @param slot buffered variable candidate
     * @return true when the token contains a strong mathematical suffix
     */
    private static boolean indexed(final AttributeSource slot)
    {
        if (!variable(slot)) return false;
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        for (int i = 1; i < term.length(); i++) {
            final char c = term.charAt(i);
            if (Char.isSubscript(c) || (Char.isPrime(c) && !Char.isLetter(c))
                    || (Char.isSuperscript(c) && Character.getType(c) == Character.OTHER_NUMBER)) return true;
        }
        return false;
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
        if (barrier(slot)) cueState = listState = NONE;
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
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
     * Tests a single BMP letter optionally followed by prime marks or script
     * characters. Ordinary words and pre-existing editorial
     * keywords are not candidates. A retained final dot is allowed, but is
     * not itself mathematical evidence.
     * @param slot buffered token, possibly null
     * @return true if the token has the shape of a variable
     */
    private static boolean variable(final AttributeSource slot)
    {
        if (slot == null) return false;
        final int pos = slot.getAttribute(PosAttribute.class).getPos();
        if (pos != Upos.TOKEN.ordinal() && pos != Upos.SYMmath.ordinal()) return false;
        if (pos != Upos.SYMmath.ordinal() && slot.getAttribute(KeywordAttribute.class).isKeyword()) return false;
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        // A single-letter final dot may have survived as a brevidot. It is
        // admissible in a formula or list, but never evidence on its own.
        final int end = term.length() - (dotted(slot) ? 1 : 0);
        if (end == 0) return false;
        final char first = term.charAt(0);
        if (!Char.isLetter(first) || Char.isSubscript(first) || Char.isSuperscript(first)
                || Char.isPrime(first)) return false;
        for (int i = 1; i < end; i++) {
            final char c = term.charAt(i);
            if (c == '\'' || Char.isPrime(c) || Char.isSubscript(c) || Char.isSuperscript(c)) continue;
            return false;
        }
        return true;
    }
}

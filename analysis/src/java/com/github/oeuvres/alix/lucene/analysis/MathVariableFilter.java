package com.github.oeuvres.alix.lucene.analysis;

import java.io.IOException;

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

/**
 * Protects single-letter mathematical variables in explicit binary expressions.
 * Operands may have Unicode subscripts, superscripts and primes. A mathematical
 * operator between two operands is required; ordinary isolated letters,
 * initials, list labels and Roman numerals are otherwise left untouched.
 * No tokens are merged or removed, and offsets and positions are unchanged.
 * Run after structural boundary recognition and before dictionary replacement
 * and numerical recognition.
 */
public final class MathVariableFilter extends TokenFilter
{
    /** Largest inspected window: operand, operator, operand, optional variable. */
    private static final int LOOKAHEAD = 4;
    private final CharTermAttribute termAtt = addAttribute(CharTermAttribute.class);
    private final PosAttribute posAtt = addAttribute(PosAttribute.class);
    private final KeywordAttribute keywordAtt = addAttribute(KeywordAttribute.class);
    private final BoundaryAttribute boundaryAtt = addAttribute(BoundaryAttribute.class);
    private final PositionIncrementAttribute incrAtt = addAttribute(PositionIncrementAttribute.class);
    private final PositionLengthAttribute lenAtt = addAttribute(PositionLengthAttribute.class);
    private TokenStateQueue queue;
    private boolean exhausted;

    /**
     * Creates a bounded contextual symbol recognizer.
     * @param input upstream token stream
     */
    public MathVariableFilter(final TokenStream input)
    {
        super(input);
    }

    /**
     * Emits the next token, annotating variables when an explicit expression is found.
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
            if (!operand(this)) return true;
            if (queue == null) queue = new TokenStateQueue(LOOKAHEAD, this);
            queue.addLast(this);
        }
        final AttributeSource left = queue.get(0);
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
        return true;
    }

    /**
     * Resets the lookahead and exhaustion state for analyzer reuse.
     * @throws IOException if the upstream stream cannot reset
     */
    @Override
    public void reset() throws IOException
    {
        super.reset();
        if (queue != null) queue.clear();
        exhausted = false;
    }

    /**
     * Retrieves a contiguous token without reading past a structural boundary.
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
            if (slot.getAttribute(BoundaryAttribute.class).getBoundary() != BoundaryAttribute.NONE
                    || slot.getAttribute(PositionIncrementAttribute.class).getPositionIncrement() != 1
                    || slot.getAttribute(PositionLengthAttribute.class).getPositionLength() != 1) return null;
        }
        return queue.get(index);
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
        return term.length() == 1 && "=≠≡<>≤≥+−×÷∈∉⊂⊃⊆⊇∪∩∧∨⇒⇔→↔≈∼".indexOf(term.charAt(0)) >= 0;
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
     * Tests one Unicode letter, optionally followed by prime or index characters.
     * @param slot buffered token, possibly null
     * @return true if the token has the shape of a variable
     */
    private static boolean variable(final AttributeSource slot)
    {
        if (slot == null) return false;
        final int pos = slot.getAttribute(PosAttribute.class).getPos();
        if (pos != Upos.TOKEN.ordinal() && pos != Upos.SYMmath.ordinal()) return false;
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        if (term.length() == 0) return false;
        final int first = Character.codePointAt(term, 0);
        if (!Character.isLetter(first)) return false;
        for (int i = Character.charCount(first); i < term.length(); i++) {
            final char c = term.charAt(i);
            if (c == '\'' || c == '′' || c == '″' || c == '‴' || c == '²' || c == '³'
                    || c == '¹' || c >= '₀' && c <= '₉' || c >= '⁰' && c <= '⁹') continue;
            return false;
        }
        return true;
    }
}

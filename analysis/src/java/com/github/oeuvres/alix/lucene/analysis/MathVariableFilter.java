package com.github.oeuvres.alix.lucene.analysis;

import java.io.IOException;
import java.text.Normalizer;

import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.KeywordAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionLengthAttribute;
import org.apache.lucene.util.AttributeSource;

import com.github.oeuvres.alix.common.Upos;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;
import com.github.oeuvres.alix.util.Char;

/**
 * Marks mathematical variables before lexical normalization, from their shape and from
 * explicit operators only. The filter contains no lexicon: words of a language that look
 * like variables (for French, {@code a}, {@code y}, {@code l'}) are supplied as protected sets.
 *
 * <p>Evidence:</p>
 * <ul>
 *   <li>Operator: a candidate next to a mathematical symbol (Unicode Sm) whose other side is a number or
 *       another candidate, as in {@code a + b} or {@code y = 1}. Operator evidence overrides
 *       protection. A candidate after {@code variable operator number} is a coefficient
 *       variable, as the last {@code A} in {@code A = 2 A}.</li>
 *   <li>Notation shape: an index, exponent digit or prime ({@code A₁ x² A′ A'}), digits after
 *       one letter ({@code t1}), a combining mark that does not compose into an ordinary
 *       letter ({@code p̅}), Latin and Greek letters in one token ({@code Pαβ}), a single
 *       Greek letter, lowercase letters joined by dots ({@code p.q}), and compact
 *       primed pairs ({@code A'B}, {@code A'j}) unless the prefix is a protected clitic.</li>
 *   <li>Experimental sequences: capital-initial strings of at least four ASCII letters A–G,
 *       with at least three distinct consonants (B, C, D, F, G), as in {@code Abcde} or
 *       {@code Dcbadcbadc}. The restricted alphabet and diversity exclude vowel-rich
 *       names such as {@code Becca} and {@code Caffe}.</li>
 *   <li>Bare letter: one ASCII Latin letter, except Roman numeral letters (IVXLCDM), which
 *       NumberFilter proposes as ambiguous numerals for the tagger to decide.</li>
 * </ul>
 *
 * <p>Shape evidence does not apply to protected forms, matched case-sensitively, so a list
 * must give capitalized forms explicitly ({@code L'}); lowercase y and uppercase Y
 * are distinct. It does not apply after a
 * number either, where a letter may be a unit ({@code 5 m}). Strings of capitals ({@code AB}, {@code INRC}), Greek sequences, letters with
 * other suffixes ({@code xⁿ}) and dotted letters ({@code B.}) are variables only next to an
 * operator, except for restricted experimental sequences and confirmed enumerations.
 * Explicitly protected multi-letter uppercase forms remain protected even with operators.
 * Uppercase letters joined
 * by dots ({@code R.F}) are acronyms, not products.</p>
 *
 * <p>Variables receive SYMmath and KeywordAttribute; spelling, offsets and positions are
 * unchanged. Detached script characters are tagged SYM. Run after markup boundary recognition
 * and before clitic splitting, dictionary replacement and numerical recognition. The clitic
 * splitter must respect the keyword flag.</p>
 */
public final class MathVariableFilter extends TokenFilter
{
    /** Inspected window: up to three labels and two separators. */
    private static final int LOOKAHEAD = 5;
    /** History value for a literal number. */
    private static final byte NUMBER = 1;
    /** History value for an explicit operator. */
    private static final byte OPERATOR = 2;
    /** History value for any other token. */
    private static final byte OTHER = 0;
    /** History value for a marked variable. */
    private static final byte VARIABLE = 3;

    /** Kinds of the last emitted tokens, most recent first. */
    private final byte[] history = new byte[3];
    /** Language-specific forms never marked from their shape alone. */
    private final CharArraySet[] protect;
    private final CharArraySet conjunctions;
    /** 0: inactive; 1: expect separator; 2: expect another label. */
    private int enumerationState;
    /** Base letter of the most recent indexed operand, or zero. */
    private char indexedBase;
    /** Indexed operand base immediately before an operator, or zero. */
    private char indexedAcrossOperator;
    /** Buffered tokens awaiting a decision. */
    private TokenStateQueue queue;
    /** Upstream end reached. */
    private boolean exhausted;

    /**
     * Creates a recognizer.
     * @param input upstream token stream
     * @param protect sets of forms with a variable shape that are words of the language,
     *        such as French a, y or l'; null sets are ignored
     */
    public MathVariableFilter(final TokenStream input, final CharArraySet... protect)
    {
        this(input, protect, null);
    }

    /**
     * Creates a recognizer with localized enumeration conjunctions.
     * @param input upstream stream
     * @param protect forms protected from shape-based recognition
     * @param conjunctions conjunctions separating experimental labels
     */
    public MathVariableFilter(final TokenStream input, final CharArraySet[] protect,
        final CharArraySet conjunctions)
    {
        super(input);
        this.protect = protect;
        this.conjunctions = conjunctions;
        addAttribute(CharTermAttribute.class);
        addAttribute(PosAttribute.class);
        addAttribute(KeywordAttribute.class);
        addAttribute(PositionIncrementAttribute.class);
        addAttribute(PositionLengthAttribute.class);
    }

    /**
     * Retrieves a contiguous token without looking across a position gap.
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
            if (barrier(queue.get(i))) return null;
        }
        return queue.get(index);
    }

    /**
     * Tests one ASCII Latin letter that is not a Roman numeral letter, left to NumberFilter.
     * @param term surface token
     * @return true for a bare letter
     */
    private static boolean bareLetter(final CharSequence term)
    {
        if (term.length() != 1) return false;
        final char c = term.charAt(0);
        return latin(c) && !Char.isRoman(c);
    }

    /**
     * Checks for a position gap or non-unit position length before a token. Block and
     * sentence ends need no test: their punctuation tokens are neither operator nor operand.
     * @param slot buffered or live token
     * @return true if contextual evidence must not cross the token's leading edge
     */
    private static boolean barrier(final AttributeSource slot)
    {
        return slot.getAttribute(PositionIncrementAttribute.class).getPositionIncrement() != 1
            || slot.getAttribute(PositionLengthAttribute.class).getPositionLength() != 1;
    }

    /**
     * Tests an unresolved token whose shape can be an operand.
     * @param slot buffered or live token, possibly null
     * @return true for a variable candidate
     */
    private static boolean candidate(final AttributeSource slot)
    {
        if (slot == null) return false;
        if (slot.getAttribute(PosAttribute.class).getPos() != Upos.TOKEN.ordinal()) return false;
        if (slot.getAttribute(KeywordAttribute.class).isKeyword()) return false;
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        return operandShape(term) || shortAlias(term) || hyphenChain(term);
    }

    /** Forgets the operator context, at a barrier or reset. */
    private void clearHistory()
    {
        history[0] = history[1] = history[2] = OTHER;
        enumerationState = 0;
        indexedBase = indexedAcrossOperator = 0;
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
     * Recognizes a product of single lowercase Latin or Greek letters joined by dots,
     * each letter possibly carrying combining marks, without a final dot: p.q, p̅.q̅.
     * @param term surface token
     * @return true for a dotted product
     */
    private static boolean dottedProduct(final CharSequence term)
    {
        final int len = term.length();
        int segments = 0;
        int i = 0;
        while (i < len) {
            final char c = term.charAt(i);
            if (!((c >= 'a' && c <= 'z') || greek(c))) return false;
            i++;
            while (i < len && Char.isMark(term.charAt(i))) i++;
            segments++;
            if (i == len) break;
            if (term.charAt(i) != '.' || i + 1 == len) return false;
            i++;
        }
        return segments > 1;
    }

    /**
     * Returns the end of a term without a final dot retained by the tokenizer.
     * @param term surface token
     * @return exclusive end
     */
    private static int end(final CharSequence term)
    {
        final int len = term.length();
        return (len > 1 && term.charAt(len - 1) == '.') ? len - 1 : len;
    }

    /**
     * Recognizes three or more short labels over the experimental alphabet A–G.
     * At least the first separator must be a comma or semicolon, preventing
     * isolated acronyms from becoming mathematical symbols.
     * @param token buffered first token
     * @return true for a confirmed enumeration head
     * @throws IOException if lookahead fails
     */
    private boolean enumeration(final AttributeSource token) throws IOException
    {
        return enumerationLabel(token) && enumerationPunct(at(1))
            && enumerationLabel(at(2)) && enumerationSeparator(at(3))
            && enumerationLabel(at(4));
    }

    /**
     * Checks an unannotated, unprotected experimental label.
     * @param slot buffered token, possibly null
     * @return true for an eligible label
     */
    private boolean enumerationLabel(final AttributeSource slot)
    {
        if (slot == null || slot.getAttribute(KeywordAttribute.class).isKeyword()
                || slot.getAttribute(PosAttribute.class).getPos() != Upos.TOKEN.ordinal()) return false;
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        return enumerationShape(term) && !isProtected(term, term.length());
    }

    /**
     * Checks a comma or semicolon emitted as clause punctuation.
     * @param slot buffered token, possibly null
     * @return true for a punctuation separator
     */
    private static boolean enumerationPunct(final AttributeSource slot)
    {
        if (slot == null || slot.getAttribute(PosAttribute.class).getPos() != Upos.PUNCTclause.ordinal()) return false;
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        return term.length() == 1 && (term.charAt(0) == ',' || term.charAt(0) == ';');
    }

    /**
     * Checks a list separator without consuming it.
     * @param slot buffered token, possibly null
     * @return true for punctuation or a configured conjunction
     */
    private boolean enumerationSeparator(final AttributeSource slot)
    {
        return enumerationPunct(slot) || (slot != null && conjunctions != null
            && !slot.getAttribute(KeywordAttribute.class).isKeyword()
            && conjunctions.contains(slot.getAttribute(CharTermAttribute.class)));
    }

    /**
     * Tests a short all-uppercase label from the A–G experimental alphabet.
     * @param term original spelling
     * @return true for two to four letters
     */
    private static boolean enumerationShape(final CharSequence term)
    {
        if (term.length() < 2 || term.length() > 4) return false;
        for (int i = 0; i < term.length(); i++) {
            if (term.charAt(i) < 'A' || term.charAt(i) > 'G') return false;
        }
        return true;
    }

    /**
     * Tests a restricted experimental sequence of letters A–G. Requires an
     * initial capital, at least four letters and three distinct consonants.
     * A dot or any other character disqualifies the complete token.
     * @param term complete surface token
     * @return true for a candidate experimental sequence
     */
    private static boolean experimentalSequence(final CharSequence term)
    {
        final int len = term.length();
        if (len < 4 || term.charAt(0) < 'A' || term.charAt(0) > 'G') return false;
        int consonants = 0;
        for (int i = 0; i < len; i++) {
            final int c = term.charAt(i) | 0x20;
            if (c < 'a' || c > 'g') return false;
            if (c != 'a' && c != 'e') consonants |= 1 << (c - 'a');
        }
        return Integer.bitCount(consonants) >= 3;
    }

    /**
     * Tests an ordinary unaccented Greek letter or a common mathematical variant.
     * @param c UTF-16 code unit
     * @return true for a letter of the Greek notation alphabet
     */
    private static boolean greek(final char c)
    {
        return (c >= 'Α' && c <= 'Ω' && c != '΢') || (c >= 'α' && c <= 'ω')
            || "ϑϕϖϱϵϰ".indexOf(c) >= 0;
    }

    /**
     * Tests a sequence of at least two Greek notation letters.
     * @param term surface token
     * @param end exclusive end
     * @return true for a Greek sequence
     */
    private static boolean greekSequence(final CharSequence term, final int end)
    {
        if (end < 2) return false;
        for (int i = 0; i < end; i++) {
            if (!greek(term.charAt(i))) return false;
        }
        return true;
    }

    /**
     * Checks for an unambiguous index, exponent digit or prime in a suffix.
     * A letter superscript alone (Mᵐᵉ) is not evidence.
     * @param term token containing the suffix
     * @param start inclusive suffix start
     * @param end exclusive suffix end
     * @param subscriptOnly require a subscript, for a multi-letter base whose
     *        superscript may be a footnote call or a unit exponent
     * @return true if the suffix is notation
     */
    private static boolean hasStrongSuffix(final CharSequence term, final int start, final int end,
        final boolean subscriptOnly)
    {
        for (int i = start; i < end; i++) {
            final char c = term.charAt(i);
            if (Char.isSubscript(c)) return true;
            if (subscriptOnly) continue;
            if (c == '\'' || (Char.isPrime(c) && !Char.isLetter(c))
                    || (Char.isSuperscript(c) && Character.getType(c) == Character.OTHER_NUMBER)) return true;
        }
        return false;
    }

    /**
     * Emits the next token, marking variables supported by shape or operator.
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
            if (!candidate(this)) {
                remember(this);
                return true;
            }
            if (queue == null) queue = new TokenStateQueue(LOOKAHEAD, this);
            queue.addLast(this);
        }
        final AttributeSource token = queue.get(0);
        if (barrier(token)) clearHistory();
        if (candidate(token) && variable(token)) mark(token);
        queue.removeFirst(this);
        remember(this);
        return true;
    }

    /**
     * Recognizes groups of letters, each followed by its own notation suffix: A₁b₁, Pr₁.
     * A multi-letter group requires a subscript.
     * @param term surface token
     * @param end exclusive end
     * @return true for a complete indexed expression
     */
    private static boolean indexedGroups(final CharSequence term, final int end)
    {
        int i = 0;
        while (i < end) {
            final int start = i;
            while (i < end && (latin(term.charAt(i)) || greek(term.charAt(i)))) i++;
            if (i == start) return false;
            final int suffixStart = i;
            while (i < end && suffix(term.charAt(i))) i++;
            if (!hasStrongSuffix(term, suffixStart, i, suffixStart - start > 1)) return false;
        }
        return i != 0;
    }

    /**
     * Tests a protected form.
     * @param term candidate surface
     * @param length length of the tested surface or clitic prefix
     * @return true if shape evidence must be ignored
     */
    private boolean isProtected(final CharTermAttribute term, final int length)
    {
        for (final CharArraySet set : protect) {
            if (set != null && set.contains(term.buffer(), 0, length)) return true;
        }
        return false;
    }

    /**
     * Tests a plain ASCII Latin letter.
     * @param c UTF-16 code unit
     * @return true for a letter of the Latin notation alphabet
     */
    private static boolean latin(final char c)
    {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    /**
     * Tests one Latin or Greek letter followed by ASCII digits: x2, t1.
     * @param term surface token
     * @return true for a letter with a baseline index
     */
    private static boolean letterDigits(final CharSequence term)
    {
        final int len = term.length();
        if (len < 2 || !(latin(term.charAt(0)) || greek(term.charAt(0)))) return false;
        for (int i = 1; i < len; i++) {
            final char c = term.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    /**
     * Marks a variable without changing its spelling or position.
     * @param slot candidate token
     */
    private static void mark(final AttributeSource slot)
    {
        slot.getAttribute(PosAttribute.class).setPos(Upos.SYMmath.ordinal());
        slot.getAttribute(KeywordAttribute.class).setKeyword(true);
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
        if (!detachedScript(slot.getAttribute(CharTermAttribute.class))) return;
        slot.getAttribute(PosAttribute.class).setPos(Upos.SYM.ordinal());
        slot.getAttribute(KeywordAttribute.class).setKeyword(true);
    }

    /**
     * Tests Latin or Greek letters carrying a combining mark that does not compose into
     * an ordinary accented letter: p̅, A̅B̅, X̂ are notation, decomposed é is not.
     * @param term surface token
     * @param end exclusive end
     * @return true for letters with a notation mark
     */
    private static boolean markedLetters(final CharSequence term, final int end)
    {
        if (end < 2 || !(latin(term.charAt(0)) || greek(term.charAt(0)))) return false;
        boolean mark = false;
        for (int i = 1; i < end; i++) {
            final char c = term.charAt(i);
            if (Char.isMark(c)) mark = true;
            else if (!latin(c) && !greek(c)) return false;
        }
        if (!mark) return false;
        final String nfc = Normalizer.normalize(term.subSequence(0, end), Normalizer.Form.NFC);
        for (int i = 0; i < nfc.length(); i++) {
            if (Char.isMark(nfc.charAt(i))) return true;
        }
        return false;
    }

    /**
     * Recognizes a Latin label containing Greek letters: Pαβ.
     * @param term surface token
     * @param end exclusive end
     * @return true for a mixed-script label
     */
    private static boolean mixedLabel(final CharSequence term, final int end)
    {
        if (end < 2 || !latin(term.charAt(0))) return false;
        boolean hasGreek = false;
        for (int i = 1; i < end; i++) {
            if (greek(term.charAt(i))) hasGreek = true;
            else if (!latin(term.charAt(i))) return false;
        }
        return hasGreek;
    }

    /**
     * Tests a shape that is notation without context.
     * @param term surface token
     * @return true for notation
     */
    private static boolean notation(final CharSequence term)
    {
        final int len = term.length();
        if (len == 0) return false;
        return letterDigits(term) || dottedProduct(term)
            || (singleLetter(term, len) && (greek(term.charAt(0)) || hasStrongSuffix(term, 1, len, false)))
            || indexedGroups(term, len) || mixedLabel(term, len) || markedLetters(term, len)
            || experimentalSequence(term) || primedPair(term);
    }

    /**
     * Tests a literal number emitted by the tokenizer.
     * @param slot buffered or live token, possibly null
     * @return true for a raw or confirmed cardinal number
     */
    private static boolean number(final AttributeSource slot)
    {
        if (slot == null) return false;
        final int pos = slot.getAttribute(PosAttribute.class).getPos();
        return pos == Upos.NUM.ordinal() || pos == Upos.NUMcard.ordinal();
    }

    /**
     * Tests a shape that can be an operand, with or without its final dot.
     * @param term surface token
     * @return true for a candidate shape
     */
    private static boolean operandShape(final CharSequence term)
    {
        final int end = end(term);
        if (end == 0) return false;
        return singleLetter(term, end) || markedLetters(term, end) || uppercaseLabel(term, end)
            || greekSequence(term, end) || indexedGroups(term, end) || mixedLabel(term, end)
            || letterDigits(term) || dottedProduct(term) || experimentalSequence(term)
            || primedPair(term) || uppercaseDotted(term, end);
    }

    /**
     * Tests an explicit operator: a Unicode mathematical symbol (Sm) emitted alone as SYMmath.
     * The ASCII slash, asterisk and caret are not Sm, which keeps et/ou and km/h outside.
     * @param slot buffered or live token, possibly null
     * @return true for an accepted operator
     */
    private static boolean operator(final AttributeSource slot)
    {
        if (slot == null || slot.getAttribute(PosAttribute.class).getPos() != Upos.SYMmath.ordinal()) return false;
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        return term.length() == 1 && Char.isMath(term.charAt(0));
    }

    /**
     * Tests a compact product of two single-letter variables separated by
     * a prime, such as A'B or A'j. Full elided words and personal names
     * with longer components are not matched.
     * @param term surface token
     * @return true for a compact primed pair
     */
    private static boolean primedPair(final CharSequence term)
    {
        if (term.length() != 3 || term.charAt(0) < 'A' || term.charAt(0) > 'Z') return false;
        final char prime = term.charAt(1);
        return (prime == '\'' || Char.isPrime(prime))
            && (latin(term.charAt(2)) || greek(term.charAt(2)));
    }

    /**
     * Tests a compact dotted pair or sequence of single uppercase letters.
     * This is only operand evidence, because it may also represent initials.
     * @param term surface token
     * @param end exclusive end, without a final dot
     * @return true for a dotted sequence of uppercase single letters
     */
    private static boolean uppercaseDotted(final CharSequence term, final int end)
    {
        if (end < 3 || (end & 1) == 0) return false;
        for (int i = 0; i < end; i++) {
            final char c = term.charAt(i);
            if ((i & 1) == 0 ? c < 'A' || c > 'Z' : c != '.') return false;
        }
        return true;
    }

    /**
     * Records the kind of an emitted token for the operator context.
     * @param slot live token
     */
    private void remember(final AttributeSource slot)
    {
        if (barrier(slot)) clearHistory();
        indexedAcrossOperator = mathSeparator(slot) ? indexedBase : 0;
        indexedBase = indexedOperandBase(slot);
        if (enumerationState == 1) {
            enumerationState = enumerationSeparator(slot) ? 2 : 0;
        }
        else if (enumerationState == 2) {
            enumerationState = slot.getAttribute(PosAttribute.class).getPos() == Upos.SYMmath.ordinal()
                && enumerationShape(slot.getAttribute(CharTermAttribute.class)) ? 1 : 0;
        }
        final byte kind;
        if (slot.getAttribute(KeywordAttribute.class).isKeyword()
                && slot.getAttribute(PosAttribute.class).getPos() == Upos.SYMmath.ordinal()) kind = VARIABLE;
        else if (operator(slot)) kind = OPERATOR;
        else if (number(slot)) kind = NUMBER;
        else kind = OTHER;
        history[2] = history[1];
        history[1] = history[0];
        history[0] = kind;
    }

    /**
     * Resets the lookahead and context for analyzer reuse.
     * @throws IOException if the upstream stream cannot reset
     */
    @Override
    public void reset() throws IOException
    {
        super.reset();
        if (queue != null) queue.clear();
        exhausted = false;
        clearHistory();
    }

    /**
     * Recognizes one Latin or Greek letter followed only by notation suffixes.
     * @param term surface token
     * @param end exclusive end
     * @return true for a single letter, possibly indexed or primed
     */
    private static boolean singleLetter(final CharSequence term, final int end)
    {
        if (end == 0) return false;
        final char first = term.charAt(0);
        if (!latin(first) && !greek(first)) return false;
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
     * Tests at least two ASCII capitals, possibly with primes: AB, INRC, A'B.
     * @param term surface token
     * @param end exclusive end
     * @return true for an uppercase label
     */
    private static boolean uppercaseLabel(final CharSequence term, final int end)
    {
        int letters = 0;
        for (int i = 0; i < end; i++) {
            final char c = term.charAt(i);
            if (c >= 'A' && c <= 'Z') letters++;
            else if (c != '\'' && !Char.isPrime(c)) return false;
        }
        return letters > 1 && term.charAt(0) >= 'A' && term.charAt(0) <= 'Z';
    }

    /**
     * Tests a capital followed by a lowercase ASCII letter, potentially an OCR
     * rendering of an index. Shape alone is never sufficient evidence.
     * @param term original spelling
     * @return true for a two-letter candidate
     */
    private static boolean shortAlias(final CharSequence term)
    {
        return term.length() == 2 && term.charAt(0) >= 'A' && term.charAt(0) <= 'Z'
            && term.charAt(1) >= 'a' && term.charAt(1) <= 'z';
    }

    /**
     * Returns a single Latin uppercase base with an explicit digit or subscript.
     * @param slot token, possibly null
     * @return base letter, or zero for an unsupported shape
     */
    static char indexedOperandBase(final AttributeSource slot)
    {
        if (slot == null) return 0;
        final int pos = slot.getAttribute(PosAttribute.class).getPos();
        if (pos != Upos.TOKEN.ordinal() && pos != Upos.SYMmath.ordinal()) return 0;
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        if (term.length() < 2 || term.charAt(0) < 'A' || term.charAt(0) > 'Z') return 0;
        for (int i = 1; i < term.length(); i++) {
            final char c = term.charAt(i);
            if (!Char.isSubscript(c) && !(c >= '0' && c <= '9')) return 0;
        }
        return term.charAt(0);
    }

    /**
     * Tests an explicit operator or dash, the latter only used with indexed operands.
     * @param slot token, possibly null
     * @return true for a possible mathematical separator
     */
    private static boolean mathSeparator(final AttributeSource slot)
    {
        if (slot == null) return false;
        if (operator(slot)) return true;
        if (slot.getAttribute(PosAttribute.class).getPos() != Upos.PUNCTclause.ordinal()) return false;
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        return term.length() == 1 && "-‐‑–—−".indexOf(term.charAt(0)) >= 0;
    }

    /**
     * Tests three or more hyphen-separated single uppercase Latin letters.
     * All-Roman chains are reserved for NumberFilter.
     * @param term original spelling
     * @return true for a compact non-Roman chain
     */
    private static boolean hyphenChain(final CharSequence term)
    {
        if (term.length() < 5 || (term.length() & 1) == 0) return false;
        boolean nonRoman = false;
        for (int i = 0; i < term.length(); i++) {
            final char c = term.charAt(i);
            if ((i & 1) != 0) {
                if ("-‐‑".indexOf(c) < 0) return false;
            }
            else {
                if (c < 'A' || c > 'Z') return false;
                if (!Char.isRoman(c)) nonRoman = true;
            }
        }
        return nonRoman;
    }

    /**
     * Decides whether the first buffered candidate is a variable.
     * @param token first buffered candidate
     * @return true if the token must be marked
     * @throws IOException if lookahead fails
     */
    private boolean variable(final AttributeSource token) throws IOException
    {
        final CharTermAttribute spelling = token.getAttribute(CharTermAttribute.class);
        if (spelling.length() > 1 && uppercaseLabel(spelling, spelling.length())
                && isProtected(spelling, spelling.length())) return false;
        if (shortAlias(spelling)) {
            if (isProtected(spelling, spelling.length())) return false;
            return indexedAcrossOperator == spelling.charAt(0)
                || (mathSeparator(at(1)) && indexedOperandBase(at(2)) == spelling.charAt(0));
        }
        if (hyphenChain(spelling)) return !isProtected(spelling, spelling.length());
        if (enumerationState == 2 && enumerationLabel(token)) return true;
        if (enumeration(token)) {
            enumerationState = 2;
            return true;
        }
        if (history[0] == OPERATOR && (history[1] == NUMBER || history[1] == VARIABLE)) return true;
        if (operator(at(1))) {
            final AttributeSource right = at(2);
            if (number(right) || candidate(right)) return true;
        }
        if (history[0] == NUMBER && history[1] == OPERATOR && history[2] == VARIABLE) return true;
        final CharTermAttribute term = token.getAttribute(CharTermAttribute.class);
        if (history[0] == NUMBER || isProtected(term, term.length())) return false;
        if (primedPair(term) && term.charAt(1) == '\'' && isProtected(term, 2)) return false;
        return bareLetter(term) || notation(term);
    }
}

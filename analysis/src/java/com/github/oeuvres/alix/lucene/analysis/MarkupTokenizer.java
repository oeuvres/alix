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

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Arrays;

import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.analysis.CharacterUtils;
import org.apache.lucene.analysis.Tokenizer;
import org.apache.lucene.analysis.CharacterUtils.CharacterBuffer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.KeywordAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionLengthAttribute;
import org.apache.lucene.util.AttributeSource;

import static com.github.oeuvres.alix.common.Upos.*;

import com.github.oeuvres.alix.common.Upos;
import com.github.oeuvres.alix.lucene.analysis.TokenStateQueue.OverflowPolicy;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.ElementAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.LemmaAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;
import com.github.oeuvres.alix.util.Char;
import com.github.oeuvres.alix.util.Char.Prop;

/**
 * Tokenizer for Latin-script languages and markup-oriented lexical events. Keeps XML-like tags
 * as tokens (POS XML), clause punctuation as tokens (POS PUNCTclause), sentence punctuation
 * runs as tokens (POS PUNCTsent), and numbers as tokens (POS NUM or ADJord).
 * In {@link MarkupMode#TEXT TEXT} mode, runs of two or more logical line endings are emitted
 * as one token containing one {@value #LINE_BREAK_MARK} per line ending (POS PUNCTsent).
 * In {@link MarkupMode#XML XML} mode, line endings are ordinary whitespace and structural
 * information comes from markup, independently of serialization whitespace.
 * Raw cardinal literals carry NUM; NumberFilter resolves
 * their canonical lemmas and promotes them to NUMcard.
 *
 * <p>An attached trailing dot is always retained by the raw character pass. Configured or
 * structurally recognized brevidots keep it unconditionally. Other dotted tokens are buffered
 * until a following token resolves the dot:</p>
 * <ul>
 *   <li>a lowercase word, comma, semicolon, or colon keeps all pending dots attached;</li>
 *   <li>an uppercase/titlecase word, a number, sentence punctuation, or end of input detaches
 *       the rightmost pending dot and emits it as sentence punctuation;</li>
 *   <li>after a dot is detached, its bare token becomes evidence for the preceding candidate;
 *       resolution therefore cascades right-to-left while that token begins with uppercase,
 *       titlecase, or a digit;</li>
 *   <li>a configured block tag (opening or closing, for example {@code </p>} or {@code </note>}) marks a
 *       boundary the sentence cannot cross, and detaches pending dots exactly like end of
 *       input;</li>
 *   <li>non-lexical brackets, quotation marks and dashes detach the rightmost pending dot,
 *       regardless of the case of the next word; the punctuation itself remains a separate
 *       clause token;</li>
 *   <li>other XML tokens and mathematical or unit symbols are transparent to the decision
 *       and remain in their original output order;</li>
 *   <li>independently, an opening French guillemet after a colon is flagged {@code PUNCTsent}
 *       when the quoted text begins with uppercase/titlecase; this supplies a conservative
 *       sentence boundary for downstream tagging without treating every quotation as a sentence;</li>
 *   <li>another unresolved dotted token extends the pending sequence.</li>
 * </ul>
 *
 * <p>Dotted uppercase Latin acronyms of at least three initials receive an undotted lemma
 * after punctuation resolution. The dotted surface and source offsets are preserved;
 * downstream acronym-aware case processing can still inspect the dots.
 *
 * <p>A brevidot never emits a sentence-boundary event. This deliberately favours common forms
 * such as {@code Dr. Martin} and {@code J.-J. Rousseau} over detecting the uncommon case where
 * an abbreviation also ends a sentence.</p>
 *
 * <p>The five predefined XML entities ({@code &amp;amp;}, {@code &amp;apos;},
 * {@code &amp;gt;}, {@code &amp;lt;}, and {@code &amp;quot;}) are decoded as character data.
 * The decoded character is then classified normally instead of being appended blindly to the
 * current term. For example, {@code B’&amp;gt;} produces {@code B'} rather than {@code B'>}.</p>
 *
 * <p>Unicode prime marks immediately following a word-like token remain
 * attached to it. Standalone punctuation primes are emitted as symbols.
 * The tokenizer does not infer whether the resulting token is a variable.</p>
 *
 * <p>Explicit lexical annotations and native TEI name elements are atomic.
 * Examples (element, lemma, POS):</p>
 * <ul>
 *   <li>{@code <data class="date" value="XVIIe">XVII<sup>e</sup></data>}: XVIIe, NUMdate.</li>
 *   <li>{@code <data class="num ordinal" value="17e">XVII<sup>e</sup></data>}: 17e, ADJord.</li>
 *   <li>{@code <data class="persName" value="Jean Piaget">J. Piaget</data>}: Jean Piaget, PROPNpers.</li>
 *   <li>{@code <data class="orgName" value="BIE">Bureau international d’éducation</data>}: BIE, PROPNorg.</li>
 *   <li>{@code <num value="42">quarante-deux</num>}: 42, NUMcard.</li>
 *   <li>{@code <persName key="Jean Piaget">J. Piaget</persName>}: Jean Piaget, PROPNpers.</li>
 *   <li>{@code <persName type="subject" key="[sujet]">Sto</persName>}: [sujet], PROPNpers.</li>
 * </ul>
 * <p>The term is the concatenated, decoded character data of the element,
 * excluding tags, comments and processing instructions. CDATA remains literal before
 * whitespace normalization. Whitespace runs in the surface and explicit lexical value
 * are collapsed to a single space, with leading and trailing whitespace removed.
 * The lemma is the decoded nonblank {@code @value} or, for a supported native
 * TEI element, {@code @key} when {@code @value} is absent or blank. Native
 * name elements without either attribute use their surface text as lemma.
 * HTML {@code <data>} uses {@code @value} only. TEI keys are interpreted
 * without authority lookup, apart from whitespace normalization. Offsets cover the whole element.
 * The keyword flag protects atomic lexical tokens. The first HTML class identifies
 * the source TEI element; native TEI tags use their local name. Other elements
 * without explicit normalization retain ordinary tokenization. Exclusion zones must surround,
 * not occur inside, an atomic element. An excluded root remains ordinary markup.
 * Atomic input must be balanced XML (including self-closing empty children).</p>
 *
 * <p>Implementation: {@link #readToken()} is a dispatcher over the first significant character;
 * one small method per token kind reads the rest through the {@link #peek()}/{@link #skip()}
 * cursor. Trailing-dot resolution buffers whole token states in a {@link TokenStateQueue};
 * detached dots are spliced into that same queue by {@link #insertDetachedDots(int, boolean)},
 * so emission is a plain {@code removeFirst}.</p>
 */
public class MarkupTokenizer extends Tokenizer
{
    /** Controls markup parsing and interpretation of line endings. */
    public enum MarkupMode {
        /** Plain text: angle brackets are literal; blank lines emit structural events. */
        TEXT,
        /** XML or XHTML: tags are markup events; line endings are ordinary whitespace. */
        XML
    }

    /** Symbols emitted independently of lexical words. */
    private static final int SYMBOL = Prop.MATH_TOKEN.mask | Prop.UNIT_SYMBOL.mask;
    /** A digit or a vulgar fraction may begin a numerical literal. */
    private static final int NUMBER_START = Prop.DIGIT.mask | Prop.VULGAR_FRACTION.mask;
    /** Properties of a decoded entity that require independent emission. */
    private static final int ENTITY_DELIMITER = SYMBOL | Prop.PUNCT_CLAUSE.mask | Prop.PUNCT_SENTENCE.mask;
    /** Ordinary word starts exclude all special dispatch classes. */
    private static final int WORD_DISPATCH = Prop.TOKEN.mask | NUMBER_START | ENTITY_DELIMITER
        | Prop.MINUS_SIGN.mask | Prop.LINE_BREAK.mask;
    /** Characters providing direct sentence-start evidence. */
    private static final int SENTENCE_START = Prop.DIGIT.mask | Prop.UPPERCASE.mask | Prop.TITLECASE.mask;

    /** Max size of a word-like token (not tags). */
    private static final int TOKEN_MAX_SIZE = 256;

    /** Marker for one logical line ending in a structural event. */
    private static final char LINE_BREAK_MARK = '↵';

    /** IO buffer size (chars). Tune for your workload; 2 MiB per instance is usually wasteful. */
    private static final int IO_BUFFER_SIZE = 32 * 1024;

    /** Initial number of token states reserved for trailing-dot lookahead. */
    private static final int LOOKAHEAD_INITIAL_CAPACITY = 8;

    /**
     * Hard guard against malformed input with no resolving token, counted in lookahead
     * tokens. The queue itself is sized at twice this value because each buffered token
     * may additionally receive one detached sentence dot.
     */
    private static final int LOOKAHEAD_MAX_CAPACITY = 4096;

    /**
     * Default block-level element local-names, comma-separated. A tag with one of these
     * names ends any sentence pending a dot decision. Callers may extend the default, for
     * example {@code MarkupTokenizer.BLOCK_TAGS + ", head, item"} for TEI sources.
     */
    public static final String BLOCK_TAGS =
        "ab, address, article, aside, back, blockquote, body, caption, cell, chapter, dd, div, "
        + "div0, div1, div2, div3, div4, div5, div6, div7, dl, dt, figcaption, figure, front, group, "
        + "h1, h2, h3, h4, h5, h6, head, item, l, label, lg, li, list, listBibl, main, note, ol, p, pre, "
        + "row, section, table, td, text, th, tr, ul";

    /** Configured brevidots, stored with their final dot, for example {@code "etc."}. */
    private final CharArraySet brevidots;

    /** Markup parsing mode. */
    private final MarkupMode markupMode;

    /** Local-names of block tags, compiled case-insensitive. */
    private final CharArraySet blockTags;

    private final CharTermAttribute termAtt = addAttribute(CharTermAttribute.class);
    private final ElementAttribute elemAtt = addAttribute(ElementAttribute.class);
    private final OffsetAttribute offsetAtt = addAttribute(OffsetAttribute.class);
    private final PosAttribute posAtt = addAttribute(PosAttribute.class);
    private final LemmaAttribute lemmaAtt = addAttribute(LemmaAttribute.class);
    private final KeywordAttribute keywordAtt = addAttribute(KeywordAttribute.class);

    private final CharacterBuffer buffer = CharacterUtils.newCharacterBuffer(IO_BUFFER_SIZE);

    /** Read position in {@link #buffer}. */
    private int bufferIndex;

    /** Number of valid chars in {@link #buffer}. */
    private int bufferLength;

    /** A short raw-character preview for numeric and markup recognition across IO refills. */
    private final char[] numberPreview = new char[10];

    /** Number of previewed characters not yet consumed by {@link #skip()}. */
    private int numberPreviewLength;

    /** Source offset (UTF-16 code units) of the next char to read. */
    private int offset;

    /** Punctuation already consumed from the source ({@code -1} when none). */
    private int pendingChar = -1;

    /** Raw source start offset of {@link #pendingChar}; may span an entity such as {@code &quot;}. */
    private int pendingStart;

    /** Raw source end offset of {@link #pendingChar}. */
    private int pendingEnd;

    /** True after an emitted colon, across horizontal spacing (and XML line endings). */
    private boolean afterColon;

    /** True when the preceding raw token was a numeral or ordinal token. */
    private boolean afterNumber;

    /** True inside a CDATA section; its contents are ordinary character data. */
    private boolean inCdata;

    /** Decision supplied by a raw token to the pending-dot resolver. */
    private enum DotAction { WAIT, KEEP, CANDIDATE, DETACH, MERGE }

    /** Buffered token states during trailing-dot resolution, then replayed in order. */
    private TokenStateQueue lookahead;

    /** Queue indices of unresolved dotted tokens in the current lookahead sequence. */
    private int[] candidateIndices = new int[LOOKAHEAD_INITIAL_CAPACITY];

    /** Corrected start offsets of unresolved final dots. */
    private int[] candidateDotStarts = new int[LOOKAHEAD_INITIAL_CAPACITY];

    /** Corrected end offsets of unresolved final dots. */
    private int[] candidateDotEnds = new int[LOOKAHEAD_INITIAL_CAPACITY];

    /** Number of unresolved dotted tokens stored in the candidate arrays. */
    private int candidateCount;

    /**
     * Build an XML-aware tokenizer with no configured abbreviation list and the default
     * {@link #BLOCK_TAGS}.
     */
    public MarkupTokenizer()
    {
        this(CharArraySet.EMPTY_SET, BLOCK_TAGS, MarkupMode.XML);
    }

    /**
     * Build an XML-aware tokenizer with configured brevidots and the default
     * {@link #BLOCK_TAGS}.
     *
     * @param brevidots forms whose final dot always remains inside the token; null means none
     */
    public MarkupTokenizer(final CharArraySet brevidots)
    {
        this(brevidots, BLOCK_TAGS, MarkupMode.XML);
    }

    /**
     * Build a tokenizer with configured brevidots, the default {@link #BLOCK_TAGS}, and the
     * requested markup mode.
     *
     * @param brevidots forms whose final dot always remains inside the token; null means none
     * @param markupMode markup parsing mode; null is treated as {@link MarkupMode#XML}
     */
    public MarkupTokenizer(final CharArraySet brevidots, final MarkupMode markupMode)
    {
        this(brevidots, BLOCK_TAGS, markupMode);
    }

    /**
     * Build an XML-aware tokenizer with configured brevidots and block tags.
     *
     * @param brevidots forms whose final dot always remains inside the token; null means none
     * @param blockTags comma-separated element local-names ending any sentence pending a dot;
     *        null or blank means no block boundary
     */
    public MarkupTokenizer(final CharArraySet brevidots, final String blockTags)
    {
        this(brevidots, blockTags, MarkupMode.XML);
    }

    /**
     * Build a tokenizer with configured brevidots, block tags, and markup mode.
     *
     * <p>In {@link MarkupMode#XML}, a {@code '<'} starts an XML-like token. In
     * {@link MarkupMode#TEXT}, angle brackets are mathematical punctuation and never start markup
     * parsing. TEXT mode emits structural events for blank lines; XML mode discards
     * line endings as ordinary whitespace.</p>
     *
     * @param brevidots forms whose final dot always remains inside the token; null means none
     * @param blockTags comma-separated element local-names ending any sentence pending a dot;
     *        null or blank means no block boundary
     * @param markupMode markup parsing mode; null is treated as {@link MarkupMode#XML}
     */
    public MarkupTokenizer(
        final CharArraySet brevidots,
        final String blockTags,
        final MarkupMode markupMode
    ) {
        super();
        this.brevidots = (brevidots == null) ? CharArraySet.EMPTY_SET : brevidots;
        this.blockTags = compileBlockTags(blockTags);
        this.markupMode = (markupMode == null) ? MarkupMode.XML : markupMode;
        addAttribute(PositionIncrementAttribute.class);
        addAttribute(PositionLengthAttribute.class);
    }

    /**
     * Compile a comma-separated list of element local-names into a case-insensitive set.
     * Whitespace around names is ignored and a namespace prefix up to {@code ':'} is
     * stripped, so {@code "tei:p"} and {@code " p "} both compile to {@code p}.
     *
     * @param names comma-separated local-names; null or blank yields an empty set
     * @return case-insensitive set of local-names
     */
    static CharArraySet compileBlockTags(final String names)
    {
        final CharArraySet set = new CharArraySet(16, true);
        if (names == null) return set;
        for (String name : names.split(",")) {
            name = name.trim();
            final int colon = name.lastIndexOf(':');
            if (colon >= 0) name = name.substring(colon + 1);
            if (!name.isEmpty()) set.add(name);
        }
        return set;
    }

    /**
     * Decode one of the five predefined XML entities stored in a term buffer.
     *
     * @param buf token buffer containing the entity source spelling
     * @param from index of {@code '&'}
     * @param to index immediately after {@code ';'}
     * @return decoded character, or {@code 0} when the entity is unknown
     */
    private static char decodeXmlEntity(final char[] buf, final int from, final int to)
    {
        final int length = to - from;
        if (length == 4) {
            if (buf[from + 1] == 'g' && buf[from + 2] == 't') return '>';
            if (buf[from + 1] == 'l' && buf[from + 2] == 't') return '<';
            return 0;
        }
        if (length == 5) {
            if (buf[from + 1] == 'a' && buf[from + 2] == 'm' && buf[from + 3] == 'p') return '&';
            return 0;
        }
        if (length == 6) {
            if (buf[from + 1] == 'a' && buf[from + 2] == 'p'
                    && buf[from + 3] == 'o' && buf[from + 4] == 's') return '\'';
            if (buf[from + 1] == 'q' && buf[from + 2] == 'u'
                    && buf[from + 3] == 'o' && buf[from + 4] == 't') return '"';
        }
        return 0;
    }

    /**
     * Detach pending dots from right to left, then splice them into the lookahead queue. The
     * rightmost candidate is always detached. Each detached candidate then becomes lexical
     * evidence for the candidate on its left; cascading continues only while that bare token
     * begins with uppercase, titlecase, or a digit.
     *
     * <p>When the resolver is a sentence-punctuation token immediately adjacent to the
     * rightmost detached dot, the dot is merged into that token instead of being inserted.</p>
     *
     * @param punctuation queued sentence-punctuation resolver; null for any other resolver
     */
    private void detachDots(final AttributeSource punctuation)
    {
        final int last = candidateCount - 1;
        int first = last;
        removeTrailingDot(lookahead.get(candidateIndices[first]), candidateDotStarts[first]);
        while (first > 0 && startsSentence(lookahead.get(candidateIndices[first]))) {
            first--;
            removeTrailingDot(lookahead.get(candidateIndices[first]), candidateDotStarts[first]);
        }

        boolean mergeLast = false;
        if (punctuation != null
                && punctuation.getAttribute(OffsetAttribute.class).startOffset() == candidateDotEnds[last]) {
            mergeDotIntoPunctuation(punctuation, candidateDotStarts[last]);
            mergeLast = true;
        }
        insertDetachedDots(first, mergeLast);
    }

    /**
     * Classify the current raw token as evidence for pending trailing dots.
     * Clause delimiters retain their own POS and offsets; only actual sentence
     * punctuation may receive an adjacent detached dot.
     *
     * @return action for the pending-dot resolver
     */
    private DotAction dotAction()
    {
        final int pos = posAtt.getPos();
        if (pos == XML.ordinal()) return isBlockTag() ? DotAction.DETACH : DotAction.WAIT;
        if (pos == PUNCTclause.ordinal()) {
            final char c = termAtt.charAt(0);
            if (Char.isDotBoundary(c)) return DotAction.DETACH;
            if (c == ',' || c == ';' || c == ':') return DotAction.KEEP;
            return DotAction.WAIT;
        }
        if (pos == SYMmath.ordinal() || pos == SYMunit.ordinal()) return DotAction.WAIT;
        if (isUnknownDotted()) return DotAction.CANDIDATE;
        if (isLineBreakEvent()) return DotAction.DETACH;
        if (pos == PUNCTsent.ordinal()) return DotAction.MERGE;
        return startsSentence(this) ? DotAction.DETACH : DotAction.KEEP;
    }

    /**
     * Emit punctuation already consumed from the source, for example a decoded
     * {@code &amp;quot;}. Sentence punctuation merges with an
     * immediately following {@code .?!…} run.
     *
     * @return {@code true}
     * @throws IOException if the input cannot be read
     */
    private boolean emitPendingChar() throws IOException
    {
        final char pc = (char) pendingChar;
        pendingChar = -1;
        termAtt.append(pc);
        final int props = Char.props(pc);
        if ((props & (SYMBOL | Prop.PUNCT_CLAUSE.mask)) != 0) {
            posAtt.setPos((props & SYMBOL) != 0 ? symbolPos(props) : PUNCTclause.ordinal());
            offsetAtt.setOffset(correctOffset(pendingStart), correctOffset(pendingEnd));
            return true;
        }
        return readSentencePunctRun(pendingStart);
    }

    /**
     * Set final offset at end of stream.
     *
     * @throws IOException if the input stream cannot be finalized
     */
    @Override
    public final void end() throws IOException
    {
        super.end();
        offsetAtt.setOffset(correctOffset(offset), correctOffset(offset));
    }

    /**
     * Test whether a term part ends with a letter, possibly followed by combining marks,
     * as in {@code p̅} (p + U+0305).
     *
     * @param buf token buffer
     * @param end exclusive end of the inspected part
     * @return {@code true} if the last base character before {@code end} is a letter
     */
    private static boolean endsWithLetter(final char[] buf, final int end)
    {
        int i = end - 1;
        while (i > 0 && Char.isMark(buf[i])) i--;
        return i >= 0 && Char.isLetter(buf[i]);
    }

    /**
     * Produce the next contextually resolved token.
     *
     * @return {@code true} if a token was emitted
     * @throws IOException if the input cannot be read
     */
    @Override
    public final boolean incrementToken() throws IOException
    {
        if (lookahead != null && !lookahead.isEmpty()) {
            clearAttributes();
            lookahead.removeFirst(this);
            normalizeAcronym();
            return true;
        }
        if (!readToken()) {
            return false;
        }
        if (!isUnknownDotted()) {
            normalizeAcronym();
            return true;
        }
        resolveDottedSequence();
        clearAttributes();
        lookahead.removeFirst(this);
        normalizeAcronym();
        return true;
    }

    /**
     * Rebuild the lookahead queue in place, inserting a sentence-dot token after each detached
     * candidate. One full rotation of the queue preserves the original token order.
     *
     * @param first index in the candidate arrays of the leftmost detached candidate
     * @param mergeLast {@code true} when the rightmost dot was merged into an adjacent
     *        punctuation token and must not be inserted
     */
    private void insertDetachedDots(final int first, final boolean mergeLast)
    {
        final int last = candidateCount - 1;
        final int size = lookahead.size();
        int cand = first;
        for (int i = 0; i < size; i++) {
            lookahead.removeFirst(this);
            lookahead.addLast(this);
            if (cand > last || candidateIndices[cand] != i) {
                continue;
            }
            if (cand < last || !mergeLast) {
                clearAttributes();
                termAtt.append('.');
                posAtt.setPos(PUNCTsent.ordinal());
                offsetAtt.setOffset(candidateDotStarts[cand], candidateDotEnds[cand]);
                lookahead.addLast(this);
            }
            cand++;
        }
    }

    /**
     * Populate the element event for a raw XML token. Atomic lexical
     * annotations are not XML tokens. The attribute is captured with any
     * buffered token state, including during trailing-dot lookahead.
     */
    private void annotateElement()
    {
        elemAtt.setEmpty();
        elemAtt.setEvent(ElementAttribute.OTHER);
        final char[] buf = termAtt.buffer();
        final int len = termAtt.length();
        if (len < 3 || buf[0] != '<' || buf[1] == '!' || buf[1] == '?') return;
        final boolean close = buf[1] == '/';
        int from = close ? 2 : 1;
        while (from < len && Char.isSpace(buf[from])) from++;
        int to = from;
        while (to < len && buf[to] != '>' && buf[to] != '/' && !Char.isSpace(buf[to])) {
            if (buf[to] == ':') from = to + 1;
            to++;
        }
        if (to <= from) return;
        elemAtt.copyBuffer(buf, from, to - from);
        elemAtt.setEvent(close ? ElementAttribute.CLOSE
            : isSelfClosing(termAtt, 0, len) ? ElementAttribute.EMPTY : ElementAttribute.OPEN);
    }

    /**
     * Tests the already decoded element name against the shared block policy.
     * @return true for a configured block element event
     */
    private boolean isBlockTag()
    {
        return elemAtt.length() != 0
            && blockTags.contains(elemAtt.buffer(), 0, elemAtt.length());
    }

    /**
     * Identifies a blank-line event without a separate grammatical category.
     * @return true for a normalized run of at least two line endings
     */
    private boolean isLineBreakEvent()
    {
        return posAtt.getPos() == PUNCTsent.ordinal()
            && termAtt.length() >= 2 && termAtt.charAt(0) == LINE_BREAK_MARK;
    }

    /**
     * Test whether a dotted token is a brevidot whose final dot must remain attached.
     * Recognized forms are configured entries, single Latin-letter initials (combining marks
     * allowed; a Greek letter is a variable, not an initial), dotted short-segment
     * abbreviations, and hyphenated initial chains. An elision prefix such as {@code l'} is
     * skipped; the term buffer is already normalized, so only the ASCII apostrophe occurs.
     *
     * @param buf token buffer ending with a dot
     * @param len token length
     * @return {@code true} when the final dot must remain attached
     */
    private boolean isBrevidot(final char[] buf, final int len)
    {
        if (len < 2 || buf[len - 1] != '.') return false;

        int letter = len - 2;
        while (letter > 0 && Char.isMark(buf[letter])) letter--;
        if (Char.isLatin(buf[letter]) && (letter == 0 || buf[letter - 1] == '\'')) {
            return true;
        }

        int from = 0;
        for (int i = len - 2; i > 0; i--) {
            if (buf[i - 1] == '\'') {
                from = i;
                break;
            }
        }

        if (looksLikeDottedAbbrev(buf, from, len)) return true;
        if (looksLikeHyphenatedInitials(buf, from, len)) return true;
        return brevidots.contains(buf, from, len - from);
    }

    /**
     * Test whether the current token is an unresolved word with an immediately attached
     * final dot.
     *
     * @return {@code true} when contextual lookahead is required
     */
    private boolean isUnknownDotted()
    {
        final int length = termAtt.length();
        return !keywordAtt.isKeyword() && length > 1
            && termAtt.charAt(length - 1) == '.'
            && endsWithLetter(termAtt.buffer(), length - 1)
            && !isBrevidot(termAtt.buffer(), length);
    }

    /**
     * Test for a dotted abbreviation made of short letter-only segments.
     *
     * @param buf token buffer
     * @param from first character to inspect
     * @param len token length
     * @return {@code true} for forms such as {@code U.S.A.}, {@code e.g.}, or {@code Ph.D.}
     */
    private static boolean looksLikeDottedAbbrev(
        final char[] buf,
        final int from,
        final int len
    ) {
        if (len - from < 4 || buf[len - 1] != '.') return false;
        int segmentLength = 0;
        boolean hasInternalDot = false;

        for (int i = from; i < len - 1; i++) {
            final char c = buf[i];
            if (c == '.') {
                if (segmentLength == 0 || segmentLength > 3) return false;
                hasInternalDot = true;
                segmentLength = 0;
                continue;
            }
            if (!Char.isLetter(c)) return false;
            segmentLength++;
            if (segmentLength > 3) return false;
        }
        return hasInternalDot && segmentLength > 0 && segmentLength <= 3;
    }

    /**
     * Test for a hyphenated chain of one-letter initials.
     *
     * @param buf token buffer
     * @param from first character to inspect
     * @param len token length
     * @return {@code true} for forms such as {@code J.-J.} or {@code J.-C.}
     */
    private static boolean looksLikeHyphenatedInitials(
        final char[] buf,
        final int from,
        final int len
    ) {
        int groups = 0;
        int index = from;

        while (index < len) {
            if (index + 1 >= len || !Char.isLetter(buf[index]) || buf[index + 1] != '.') {
                return false;
            }
            groups++;
            index += 2;
            if (index == len) return groups >= 2;
            if (buf[index] != '-') return false;
            index++;
        }
        return false;
    }

    /**
     * Prefix an adjacent sentence-punctuation token with the dot detached from the preceding word.
     *
     * @param punctuation queued sentence-punctuation state
     * @param dotStart corrected start offset of the detached dot
     */
    private static void mergeDotIntoPunctuation(
        final AttributeSource punctuation,
        final int dotStart
    ) {
        final CharTermAttribute term = punctuation.getAttribute(CharTermAttribute.class);
        final int length = term.length();
        final char[] buffer = term.resizeBuffer(length + 1);
        System.arraycopy(buffer, 0, buffer, 1, length);
        buffer[0] = '.';
        term.setLength(length + 1);

        final OffsetAttribute offsets = punctuation.getAttribute(OffsetAttribute.class);
        offsets.setOffset(dotStart, offsets.endOffset());
    }

    /**
     * Collapses Unicode whitespace and space characters to one ordinary space,
     * trimming both ends. Applied after decoding and concatenating character data,
     * so inline formatting never introduces an artificial word boundary.
     * @param text decoded atomic surface or lexical value
     * @return whitespace-normalized text
     */
    private static String normalizeAtomicSpace(final CharSequence text)
    {
        final StringBuilder result = new StringBuilder(text.length());
        boolean space = false;
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            if (Character.isWhitespace(c) || Character.isSpaceChar(c)) {
                space = result.length() != 0;
                continue;
            }
            if (space) result.append(' ');
            result.append(c);
            space = false;
        }
        return result.toString();
    }

    /**
     * Assigns an undotted lemma to an emitted, unprotected acronym of at least three dotted uppercase
     * Latin initials. The final dot is optional. Personal initials containing a hyphen,
     * mixed-case abbreviations and authoritative atomic annotations remain untouched.
     * Keeping the surface preserves the evidence used by UppercaseFilter. The lemma path
     * in MweFilter can match the canonical acronym without a keyword barrier.
     */
    private void normalizeAcronym()
    {
        if (keywordAtt.isKeyword() || posAtt.getPos() == XML.ordinal() || lemmaAtt.length() != 0) return;
        final int length = termAtt.length();
        if (length < 5 || termAtt.charAt(1) != '.') return;
        final char[] chars = termAtt.buffer();
        int initials = 0;
        int i = 0;
        while (i < length) {
            if (!Char.isLatin(chars[i]) || !Char.isUpperCase(chars[i])) return;
            initials++;
            i++;
            if (i == length) break;
            if (chars[i++] != '.') return;
        }
        if (initials < 3) return;
        final char[] lemma = lemmaAtt.resizeBuffer(initials);
        int write = 0;
        for (i = 0; i < length; i++) {
            if (chars[i] != '.') lemma[write++] = chars[i];
        }
        lemmaAtt.setLength(write);
    }

    /**
     * Canonicalizes a numeric ordinal supplied by an explicitly normalized XML element.
     * An unsigned integer or a value with e, er or re receives the canonical suffix:
     * 1er for the first ordinal, e otherwise. Unrecognized editorial values remain intact.
     * @param value decoded explicit lexical value
     * @return canonical ordinal value, or the original value
     */
    private static String normalizeAtomicOrdinal(final String value)
    {
        int i = 0;
        while (i < value.length() && value.charAt(i) >= '0' && value.charAt(i) <= '9') i++;
        if (i == 0) return value;
        final String suffix = value.substring(i);
        if (!suffix.isEmpty() && !suffix.equals("e") && !suffix.equals("er") && !suffix.equals("re")) {
            return value;
        }
        final String digits = value.substring(0, i);
        return digits + (digits.equals("1") ? "er" : "e");
    }

    /**
     * Normalize a character accepted in a word-like token. Note that the soft hyphen
     * (U+00AD) is a token character and becomes a plain hyphen.
     *
     * @param c source or entity-decoded character
     * @return normalized token character
     */
    private static char normalizeTokenChar(final char c)
    {
        if (c == '\u2019' || c == '\u2018' || c == '\u02BC') return '\'';
        if (c == '\u2010' || c == '\u2011' || c == '\u00AD') return '-';
        return c;
    }

    /**
     * Return the char at the read cursor without consuming it, refilling the IO buffer
     * when exhausted.
     *
     * @return current char, or {@code -1} at end of input
     * @throws IOException if the input cannot be read
     */
    private int peek() throws IOException
    {
        if (numberPreviewLength > 0) return numberPreview[0];
        if (bufferIndex >= bufferLength) {
            CharacterUtils.fill(buffer, input);
            bufferLength = buffer.getLength();
            bufferIndex = 0;
            if (bufferLength == 0) return -1;
        }
        return buffer.getBuffer()[bufferIndex];
    }

    /**
     * Preview a raw character without advancing the logical source offset. Previewed characters
     * remain available to {@link #peek()} and {@link #skip()}, even across IO buffer refills.
     *
     * @param distance zero-based distance from the current cursor (maximum nine)
     * @return the character, or {@code -1} at end of input
     * @throws IOException if the input cannot be read
     */
    private int peekAhead(final int distance) throws IOException
    {
        while (numberPreviewLength <= distance) {
            if (bufferIndex >= bufferLength) {
                CharacterUtils.fill(buffer, input);
                bufferLength = buffer.getLength();
                bufferIndex = 0;
                if (bufferLength == 0) return -1;
            }
            numberPreview[numberPreviewLength++] = buffer.getBuffer()[bufferIndex++];
        }
        return numberPreview[distance];
    }

    /**
     * Consume one logical line ending from the current cursor. CRLF is consumed as one ending;
     * lone CR and lone LF are also accepted.
     *
     * @throws IOException if the input cannot be read
     */
    private void readLineBreak() throws IOException
    {
        final int c = peek();
        if (c == '\r') {
            skip();
            if (peek() == '\n') skip();
            return;
        }
        if (c == '\n') skip();
    }

    /**
     * In TEXT mode, consume a run of logical line endings separated only by spaces or tabs. In LF-normalized
     * input this recognizes {@code \n(?:[ \t]*\n)+}. CRLF and lone CR are treated as equivalent
     * logical line endings.
     *
     * <p>A single line ending is discarded as ordinary whitespace. A run of two or more is
     * emitted as one token containing one {@link #LINE_BREAK_MARK} per logical line ending:
     * {@code ↵↵}, {@code ↵↵↵}, and so on. Spaces and tabs between line endings are normalized
     * away.</p>
     *
     * <p>Horizontal whitespace after the last qualifying line ending is consumed as ordinary
     * discarded whitespace but excluded from the event offset. The tokenizer records only the
     * physical line-ending run; a downstream filter assigns paragraph membership.</p>
     *
     * @return {@code true} if a run of at least two logical line endings was emitted
     * @throws IOException if the input cannot be read
     */
    private boolean readLineBreakRun() throws IOException
    {
        final int start = offset;
        int count = 1;
        readLineBreak();
        int end = offset;

        while (true) {
            int c;
            while ((c = peek()) == ' ' || c == '\t') {
                skip();
            }
            if (!Char.isLineBreak(c)) break;
            readLineBreak();
            count++;
            end = offset;
        }

        if (count < 2) return false;
        for (int i = 0; i < count; i++) termAtt.append(LINE_BREAK_MARK);
        posAtt.setPos(PUNCTsent.ordinal());
        offsetAtt.setOffset(correctOffset(start), correctOffset(end));
        return true;
    }

    /**
     * Read a number with at most one decimal separator, removing spaces used as
     * thousands separators in the integer part. A grouping space is recognized
     * only for non-breaking, narrow non-breaking or thin spaces, after one to three
     * digits and before exactly three digits. A decimal
     * separator is accepted only when immediately followed by a digit, leaving
     * trailing punctuation in the input for the next token, including at EOF
     * and before XML tags.
     *
     * <p>Entered with the cursor on a digit, after an optional minus sign has
     * already been appended by {@link #readRawToken()}.</p>
     *
     * @param start source start offset of the token
     * @return {@code true}
     * @throws IOException if the input cannot be read
     */
    private boolean readNumber(final int start) throws IOException
    {
        posAtt.setPos(NUM.ordinal());
        int digitsInGroup = 0;
        boolean decimal = false;
        int c;
        while (termAtt.length() < TOKEN_MAX_SIZE && (c = peek()) >= 0) {
            final char ch = (char) c;
            final int props = Char.props(ch);
            if ((props & Prop.DIGIT.mask) != 0) {
                digitsInGroup++;
            }
            else if (!decimal && (props & Prop.THOUSANDS_SEPARATOR.mask) != 0
                    && digitsInGroup > 0 && digitsInGroup <= 3
                    && Char.isDigit(peekAhead(1)) && Char.isDigit(peekAhead(2))
                    && Char.isDigit(peekAhead(3)) && !Char.isDigit(peekAhead(4))) {
                skip();
                digitsInGroup = 0;
                continue;
            }
            else if (!decimal && (ch == '.' || ch == ',')
                    && Char.isDigit(peekAhead(1))) {
                decimal = true;
            }
            else {
                break;
            }
            termAtt.append(ch);
            skip();
        }

        final int next = peek();
        if (!decimal && Char.isVulgarFraction(next) && termAtt.length() < TOKEN_MAX_SIZE) {
            termAtt.append((char) next);
            skip();
        }
        else if (termAtt.length() <= TOKEN_MAX_SIZE - 3 && (next == 'e' || next == 'E') && hasExponent()) {
            termAtt.append((char) next);
            skip();
            int exponentChar = peek();
            if (exponentChar == '+' || exponentChar == '-' || exponentChar == '−') {
                termAtt.append((char) exponentChar);
                skip();
            }
            while (termAtt.length() < TOKEN_MAX_SIZE && Char.isDigit(exponentChar = peek())) {
                termAtt.append((char) exponentChar);
                skip();
            }
        }
        else if (termAtt.length() <= TOKEN_MAX_SIZE - 5 && readOrdinalSuffix()) {
            posAtt.setPos(ADJord.ordinal());
        }
        offsetAtt.setOffset(correctOffset(start), correctOffset(offset));
        return true;
    }

    /**
     * Reads an attached French ordinal suffix after an unsigned integer.
     * A complete suffix is required, so scientific notation such as 3e10 and
     * unit strings such as 12euros are not classified as ordinals.
     *
     * @return true if an ordinal suffix was consumed
     * @throws IOException if the input cannot be read
     */
    private boolean readOrdinalSuffix() throws IOException
    {
        final int first = peek();
        if (first != 'e' && first != 'è' && first != 'i' && first != 'r'
                && first != 'ᵉ' && first != 'ʳ') return false;
        for (int i = 0; i < termAtt.length(); i++) {
            if (!Char.isDigit(termAtt.charAt(i))) return false;
        }
        final StringBuilder suffix = new StringBuilder(5);
        for (int i = 0; i <= 5; i++) {
            final int c = peekAhead(i);
            if (c < 0 || !Char.isLetterOrDigit(c)) break;
            if (i == 5) return false;
            suffix.append((char) c);
        }
        // A signed exponent is not an ordinal suffix.
        if (suffix.length() == 1 && suffix.charAt(0) == 'e') {
            final int next = peekAhead(1);
            if ((next == '+' || next == '-') && Char.isDigit(peekAhead(2))) {
                return false;
            }
        }
        switch (suffix.toString()) {
            case "e", "es", "er", "ers", "re", "res", "ème", "èmes",
                 "eme", "emes", "ième", "ièmes", "ᵉ", "ᵉʳ", "ʳᵉ":
                for (int i = 0; i < suffix.length(); i++) {
                    termAtt.append(suffix.charAt(i));
                    skip();
                }
                return true;
            default:
                return false;
        }
    }

    /**
     * Read one clause-punctuation character. An opening French guillemet after a
     * colon is promoted to sentence punctuation only before uppercase text.
     *
     * @param ch current punctuation character
     * @return true when the token has been emitted
     * @throws IOException if the input cannot be read
     */
    private boolean readClausePunct(final char ch) throws IOException
    {
        final int start = offset;
        final boolean colonBefore = afterColon;
        afterColon = ch == ':';
        termAtt.append(ch);
        skip();
        final int end = offset;
        posAtt.setPos((ch == '«' && colonBefore && uppercaseAfterSpace()
            ? PUNCTsent : PUNCTclause).ordinal());
        offsetAtt.setOffset(correctOffset(start), correctOffset(end));
        return true;
    }

    /**
     * Read a run of sentence punctuation ({@code .?!…}) from the cursor, appended to whatever
     * the caller already placed in the term (nothing, or one pending char).
     *
     * @param start source start offset of the token
     * @return {@code true}
     * @throws IOException if the input cannot be read
     */
    private boolean readSentencePunctRun(final int start) throws IOException
    {
        posAtt.setPos(PUNCTsent.ordinal());
        int c;
        while ((c = peek()) >= 0 && Char.isPUNsent((char) c)) {
            termAtt.append((char) c);
            skip();
        }
        offsetAtt.setOffset(correctOffset(start), correctOffset(offset));
        return true;
    }

    /**
     * Reads a tag, promoting explicitly normalized inline elements and native TEI
     * name elements to lexical tokens.
     * A nonblank decoded {@code @value} takes precedence over {@code @key},
     * which is accepted as a fallback on supported native TEI elements only.
     * Ordinary markup, including excluded roots and empty elements, is unchanged.
     * Explicit numeric ordinals receive the canonical ordinal suffix.
     * @return true when a token was produced
     * @throws IOException if the input cannot be read or an atomic element is malformed
     */
    private boolean readTag() throws IOException
    {
        final int start = offset;
        readMarkupTag();
        final int end = termAtt.length();
        if (posAtt.getPos() != XML.ordinal() || end < 3 || isSelfClosing(termAtt, 0, end)) return true;
        final char first = termAtt.charAt(1);
        if (first == '/' || first == '!' || first == '?') return true;
        final int nameEnd = tagNameEnd(termAtt, 1, end);
        final String qname = termAtt.subSequence(1, nameEnd).toString();
        final String name = qname.substring(qname.lastIndexOf(':') + 1);
        if (!isAtomicName(name)) return true;
        if (attributeValue(termAtt, nameEnd, end, "data-noindex") != null) return true;
        final String rawValue = attributeValue(termAtt, nameEnd, end, "value");
        String value = rawValue == null ? "" : normalizeAtomicSpace(decodeXmlText(rawValue));
        if (value.isBlank() && !name.equals("data")) {
            final String key = attributeValue(termAtt, nameEnd, end, "key");
            if (key != null) value = normalizeAtomicSpace(decodeXmlText(key));
        }
        final String classes = attributeValue(termAtt, nameEnd, end, "class");
        final String[] words = classes == null ? new String[0] : classes.strip().split("\\s+");
        final String semantic = name.equals("data") && words.length != 0 ? words[0] : name;
        final boolean ordinal = "ordinal".equals(attributeValue(termAtt, nameEnd, end, "type"))
            || Arrays.asList(words).contains("ordinal");
        final Upos pos = atomicPos(semantic, value, ordinal);
        // Unnormalized names are atomic; other annotations still require an explicit value.
        if (value.isBlank() && (name.equals("data") || !isNamePos(pos))) return true;
        if (pos == ADJord) value = normalizeAtomicOrdinal(value);
        readAtomic(qname, start, value, pos);
        return true;
    }

    /**
     * Restricts native atomic elements to lexical annotations; generic HTML data
     * is already an explicit lexical annotation in the Alix interchange format.
     * A value or key on a form control or list item is not a lemma.
     * @param name local element name
     * @return true for an element eligible for atomic reading
     */
    private static boolean isAtomicName(final String name)
    {
        return switch (name) {
            case "data", "date", "docDate", "origDate", "time", "num", "measure",
                 "name", "persName", "forename", "surname", "addName", "genName", "author",
                 "placeName", "geogName", "geogFeat", "country", "settlement", "origPlace",
                 "orgName", "affiliation", "authority", "repository", "roleName",
                 "w", "term", "rs", "foreign", "tech", "choice", "abbr", "expan" -> true;
            default -> false;
        };
    }

    /**
     * Tests whether an annotation identifies a proper-name category.
     * @param pos category assigned from the element name
     * @return true for native name annotations that may be atomic without a lemma
     */
    private static boolean isNamePos(final Upos pos)
    {
        return switch (pos) {
            case PROPN, PROPNpers, PROPNplace, PROPNorg -> true;
            default -> false;
        };
    }

    /**
     * Assigns only POS justified by the source annotation. Unknown grammatical
     * categories remain TOKEN even when their lemma is authoritative.
     * @param name native TEI name or first class of HTML data
     * @param value normalized lexical value
     * @param ordinal whether the source explicitly declares an ordinal
     * @return initial grammatical category
     */
    private static Upos atomicPos(final String name, final String value, final boolean ordinal)
    {
        return switch (name) {
            case "date", "docDate", "origDate", "time" -> NUMdate;
            case "num" -> ordinal || isOrdinalValue(value) ? ADJord : NUMcard;
            case "measure" -> NOUNqty;
            case "persName", "forename", "surname", "addName", "genName" -> PROPNpers;
            case "placeName", "geogName", "country", "settlement", "origPlace" -> PROPNplace;
            case "orgName" -> PROPNorg;
            case "name" -> PROPN;
            default -> TOKEN;
        };
    }

    /**
     * Recognizes the canonical Arabic ordinal convention used by the XSLT.
     * @param value normalized value
     * @return true for digits followed by e, er or re
     */
    private static boolean isOrdinalValue(final String value)
    {
        int i = 0;
        while (i < value.length() && value.charAt(i) >= '0' && value.charAt(i) <= '9') i++;
        if (i == 0) return false;
        return switch (value.substring(i)) {
            case "e", "er", "re" -> true;
            default -> false;
        };
    }

    /**
     * Reads a balanced inline subtree as one lexical token containing its text content.
     * Markup is consumed but not emitted; ordinary character data is entity-decoded,
     * whereas CDATA remains literal before whitespace normalization. A nested exclusion
     * marker cannot be hidden from the zone filter. Whitespace in the surface is collapsed
     * and trimmed after concatenation.
     * The normalized outer lexical value wins; otherwise the normalized surface is the lemma.
     * @param qname qualified name of the opening tag
     * @param start original source offset of the opening tag
     * @param value decoded authoritative lemma, or blank for an unnormalized name
     * @param pos initial UPOS
     * @throws IOException on malformed atomic markup or input failure
     */
    private void readAtomic(final String qname, final int start, final String value, final Upos pos)
        throws IOException
    {
        final ArrayDeque<String> elements = new ArrayDeque<>();
        final StringBuilder surface = new StringBuilder();
        elements.push(qname);
        termAtt.setEmpty();
        while (!elements.isEmpty()) {
            final int c = peek();
            if (c < 0) throw new IOException("Unclosed atomic element " + qname + " at " + start);
            if (c != '<') {
                termAtt.append((char) c);
                skip();
                continue;
            }
            // Flush character data before reusing the term buffer for the next tag.
            if (termAtt.length() != 0) {
                surface.append(decodeXmlText(termAtt.toString()));
                termAtt.setEmpty();
            }
            if (rawStartsWith("<![CDATA[")) {
                for (int i = 0; i < 9; i++) skip();
                if (!appendThrough("]]>")) throw new IOException("Unclosed CDATA in " + qname);
                surface.append(termAtt, 0, termAtt.length() - 3);
                termAtt.setEmpty();
                continue;
            }
            readMarkupTag();
            final int end = termAtt.length();
            if (end < 3 || termAtt.charAt(end - 1) != '>') {
                throw new IOException("Malformed tag inside atomic element " + qname + " at " + start);
            }
            final char first = termAtt.charAt(1);
            if (first != '!' && first != '?') {
                final boolean close = first == '/';
                final int nameStart = close ? 2 : 1;
                final int nameEnd = tagNameEnd(termAtt, nameStart, end);
                final String name = termAtt.subSequence(nameStart, nameEnd).toString();
                if (close) {
                    if (!elements.pop().equals(name)) {
                        throw new IOException("Unbalanced atomic element " + qname + " at " + start);
                    }
                }
                else {
                    if (attributeValue(termAtt, nameEnd, end, "data-noindex") != null) {
                        throw new IOException("Exclusion zone inside atomic element " + qname + " at " + start);
                    }
                    if (!isSelfClosing(termAtt, 0, end)) elements.push(name);
                }
            }
            termAtt.setEmpty();
        }
        final String normalized = normalizeAtomicSpace(surface);
        termAtt.append(normalized);
        lemmaAtt.append(value.isEmpty() ? normalized : value);
        keywordAtt.setKeyword(true);
        posAtt.setPos(pos.ordinal());
        offsetAtt.setOffset(correctOffset(start), correctOffset(offset));
    }

    /**
     * Finds the end of a qualified tag name.
     * @param tag source term buffer
     * @param from first character of the name
     * @param end end of the tag
     * @return exclusive name end
     */
    private static int tagNameEnd(final CharSequence tag, int from, final int end)
    {
        while (from < end) {
            final char c = tag.charAt(from);
            if (Char.isSpace(c) || c == '/' || c == '>') break;
            from++;
        }
        return from;
    }

    /**
     * Tests for an XML empty-element terminator.
     * @param tag source term buffer
     * @param from start of the tag
     * @param end exclusive end of the tag
     * @return true for a tag ending in slash and greater-than
     */
    private static boolean isSelfClosing(final CharSequence tag, final int from, final int end)
    {
        return end - from >= 3 && tag.charAt(end - 2) == '/' && tag.charAt(end - 1) == '>';
    }

    /**
     * Reads one exact, unqualified attribute name, respecting quoted values.
     * A valueless attribute is treated as present with an empty value, for HTML
     * exclusion markers; a missing attribute returns null.
     * @param tag complete opening tag within the term buffer
     * @param from index after the element name
     * @param end exclusive tag end
     * @param wanted attribute name
     * @return raw value, or null when absent
     */
    private static String attributeValue(final CharSequence tag, int from, final int end, final String wanted)
    {
        while (from < end) {
            while (from < end && Char.isSpace(tag.charAt(from))) from++;
            if (from >= end || tag.charAt(from) == '>' || tag.charAt(from) == '/') break;
            final int nameStart = from;
            while (from < end) {
                final char c = tag.charAt(from);
                if (Char.isSpace(c) || c == '=' || c == '/' || c == '>') break;
                from++;
            }
            if (from == nameStart) break;
            final boolean match = wanted.contentEquals(tag.subSequence(nameStart, from));
            while (from < end && Char.isSpace(tag.charAt(from))) from++;
            if (from >= end || tag.charAt(from) != '=') {
                if (match) return "";
                continue;
            }
            from++;
            while (from < end && Char.isSpace(tag.charAt(from))) from++;
            if (from >= end) break;
            final char quote = tag.charAt(from);
            if (quote != '\'' && quote != '"') {
                // XML values are quoted. Tolerate unquoted HTML attribute values.
                final int valueStart = from;
                while (from < end && !Char.isSpace(tag.charAt(from)) && tag.charAt(from) != '>') from++;
                if (match) return tag.subSequence(valueStart, from).toString();
                continue;
            }
            final int valueStart = ++from;
            while (from < end && tag.charAt(from) != quote) from++;
            if (from >= end) break;
            if (match) return tag.subSequence(valueStart, from).toString();
            from++;
        }
        return null;
    }

    /**
     * Decodes the five XML entities and numeric character references in text or an attribute.
     * Unknown entities remain literal, as in ordinary word tokenization.
     * @param value raw character data or attribute value
     * @return decoded text
     */
    private static String decodeXmlText(final String value)
    {
        if (value.indexOf('&') < 0) return value;
        final char[] chars = value.toCharArray();
        final StringBuilder decoded = new StringBuilder(value.length());
        for (int i = 0; i < chars.length; i++) {
            if (chars[i] != '&') {
                decoded.append(chars[i]);
                continue;
            }
            final int end = value.indexOf(';', i + 1);
            if (end < 0) {
                decoded.append('&');
                continue;
            }
            int cp = decodeXmlEntity(chars, i, end + 1);
            if (cp == 0 && i + 2 < end && chars[i + 1] == '#') {
                final boolean hex = chars[i + 2] == 'x';
                try {
                    cp = Integer.parseInt(value.substring(i + (hex ? 3 : 2), end), hex ? 16 : 10);
                }
                catch (NumberFormatException ignored) {
                    cp = 0;
                }
            }
            if (cp > 0 && Character.isValidCodePoint(cp) && !(cp >= 0xD800 && cp <= 0xDFFF)) {
                decoded.appendCodePoint(cp);
                i = end;
            }
            else decoded.append('&');
        }
        return decoded.toString();
    }

    /**
     * Reads an XML markup event. Quoted attribute values, comments, processing
     * instructions and DOCTYPE internal subsets do not end at an embedded '>'.
     * CDATA delimiters are markup events; the enclosed text remains visible.
     *
     * @return true when a token was produced
     * @throws IOException if the input cannot be read
     */
    private boolean readMarkupTag() throws IOException
    {
        final int start = offset;
        if (rawStartsWith("<![CDATA[")) {
            inCdata = true;
            return readMarkupDelimiter("<![CDATA[");
        }
        if (rawStartsWith("<!--")) return readMarkupUntil("-->");
        if (rawStartsWith("<?")) return readMarkupUntil("?>");
        final boolean doctype = rawStartsWith("<!DOCTYPE");
        int quote = 0;
        int depth = 0;
        int c;
        while ((c = peek()) >= 0) {
            if (doctype && quote == 0 && rawStartsWith("<!--")) {
                appendThrough("-->");
                continue;
            }
            if (doctype && quote == 0 && rawStartsWith("<?")) {
                appendThrough("?>");
                continue;
            }
            termAtt.append((char) c);
            skip();
            if (quote != 0) {
                if (c == quote) quote = 0;
            }
            else if (c == '\'' || c == '"') quote = c;
            else if (doctype && c == '[') depth++;
            else if (doctype && c == ']' && depth > 0) depth--;
            else if (c == '>' && depth == 0) {
                posAtt.setPos(XML.ordinal());
                break;
            }
        }
        offsetAtt.setOffset(correctOffset(start), correctOffset(offset));
        return true;
    }

    /**
     * Checks a short literal at the raw cursor, without consuming input.
     * @param literal literal of at most ten characters
     * @return whether the literal matches
     * @throws IOException if the input cannot be read
     */
    private boolean rawStartsWith(final String literal) throws IOException
    {
        for (int i = 0; i < literal.length(); i++) {
            if (peekAhead(i) != literal.charAt(i)) return false;
        }
        return true;
    }

    /**
     * Appends input through the first terminator, inclusive.
     * @param terminator closing markup delimiter
     * @return whether the terminator was found
     * @throws IOException if the input cannot be read
     */
    private boolean appendThrough(final String terminator) throws IOException
    {
        while (peek() >= 0) {
            if (rawStartsWith(terminator)) {
                for (int i = 0; i < terminator.length(); i++) {
                    termAtt.append((char) peek());
                    skip();
                }
                return true;
            }
            termAtt.append((char) peek());
            skip();
        }
        return false;
    }

    /**
     * Reads an opaque markup construct through its closing delimiter.
     * @param terminator closing delimiter
     * @return true when a token was produced
     * @throws IOException if the input cannot be read
     */
    private boolean readMarkupUntil(final String terminator) throws IOException
    {
        final int start = offset;
        if (appendThrough(terminator)) posAtt.setPos(XML.ordinal());
        offsetAtt.setOffset(correctOffset(start), correctOffset(offset));
        return true;
    }

    /**
     * Reads a known markup delimiter as one XML event.
     * @param literal delimiter at the cursor
     * @return true when a token was produced
     * @throws IOException if the input cannot be read
     */
    private boolean readMarkupDelimiter(final String literal) throws IOException
    {
        final int start = offset;
        for (int i = 0; i < literal.length(); i++) skip();
        termAtt.append(literal);
        posAtt.setPos(XML.ordinal());
        offsetAtt.setOffset(correctOffset(start), correctOffset(offset));
        return true;
    }

    /**
     * Tests for a complete exponent introducer followed by a digit.
     * @return whether the current cursor begins an exponent
     * @throws IOException if the input cannot be read
     */
    private boolean hasExponent() throws IOException
    {
        int c = peekAhead(1);
        if (c == '+' || c == '-' || c == '−') c = peekAhead(2);
        return c >= 0 && Char.isDigit(c);
    }

    /**
     * Classifies an isolated numerical or mathematical symbol.
     * @param props properties of a character already recognized as a numerical symbol
     * @return specialized UPOS ordinal
     */
    private static int symbolPos(final int props)
    {
        return ((props & Prop.UNIT_SYMBOL.mask) != 0 ? SYMunit : SYMmath).ordinal();
    }

    /**
     * Read one raw token from the character stream, dispatching on the first significant
     * character. Attached final dots remain in word tokens; contextual resolution is performed
     * by {@link #incrementToken()}.
     *
     * @return {@code true} if a token was read
     * @throws IOException if the input cannot be read
     */
    private boolean readToken() throws IOException
    {
        final boolean found = readRawToken();
        if (found && posAtt.getPos() == XML.ordinal()) annotateElement();
        afterNumber = found && (posAtt.getPos() == NUM.ordinal() || posAtt.getPos() == NUMcard.ordinal()
            || posAtt.getPos() == NUMdate.ordinal() || posAtt.getPos() == ADJord.ordinal());
        return found;
    }

    /**
     * Dispatch the next raw token using the preceding raw token's numeric status.
     * A minus sign before a digit starts a signed number unless the previous raw
     * token was numeric, in which case it remains a separate punctuation token.
     *
     * @return {@code true} when a token was read
     * @throws IOException if the input cannot be read
     */
    private boolean readRawToken() throws IOException
    {
        clearAttributes();
        if (pendingChar >= 0) {
            return emitPendingChar();
        }
        int c;
        while ((c = peek()) >= 0) {
            final char ch = (char) c;
            final int props = Char.props(ch);
            if ((props & Prop.LINE_BREAK.mask) != 0) {
                if (markupMode == MarkupMode.XML) {
                    skip();
                }
                else {
                    afterColon = false;
                    if (readLineBreakRun()) return true;
                }
                continue;
            }
            if (inCdata && ch == ']' && rawStartsWith("]]>")) {
                inCdata = false;
                return readMarkupDelimiter("]]>");
            }
            if (ch == '<' && markupMode == MarkupMode.XML && !inCdata) {
                afterColon = false;
                return readTag();
            }
            // Ordinary words and ignored separators bypass exceptional dispatch.
            final int kind = props & WORD_DISPATCH;
            if (kind == 0) {
                if ((props & Prop.HORIZONTAL_SPACE.mask) == 0) afterColon = false;
                skip();
                continue;
            }
            if (kind == Prop.TOKEN.mask) {
                afterColon = false;
                if (readWord()) return true;
                continue;
            }
            if ((props & Prop.PUNCT_CLAUSE.mask) != 0) {
                return readClausePunct(ch);
            }
            if ((props & Prop.PUNCT_SENTENCE.mask) != 0) {
                afterColon = false;
                return readSentencePunctRun(offset);
            }
            if ((props & Prop.DIGIT.mask) != 0) {
                afterColon = false;
                return readNumber(offset);
            }
            if ((props & Prop.VULGAR_FRACTION.mask) != 0) {
                final int start = offset;
                afterColon = false;
                termAtt.append(ch);
                skip();
                posAtt.setPos(NUM.ordinal());
                offsetAtt.setOffset(correctOffset(start), correctOffset(offset));
                return true;
            }
            if ((props & SYMBOL) != 0) {
                final int start = offset;
                afterColon = false;
                termAtt.append(ch);
                skip();
                posAtt.setPos(symbolPos(props));
                offsetAtt.setOffset(correctOffset(start), correctOffset(offset));
                return true;
            }
            if ((props & Prop.MINUS_SIGN.mask) != 0) {
                final int next = peekAhead(1);
                final int nextProps = next < 0 ? 0 : Char.props((char) next);
                if ((nextProps & NUMBER_START) != 0 && !afterNumber && (ch == '-' || ch == '−')) {
                    final int start = offset;
                    afterColon = false;
                    termAtt.append(ch);
                    skip();
                    return readNumber(start);
                }
                if (ch == '\u2212' || (nextProps & Prop.TOKEN.mask) == 0
                        || (nextProps & NUMBER_START) != 0) {
                    final int start = offset;
                    afterColon = false;
                    termAtt.append(normalizeTokenChar(ch));
                    skip();
                    // Hyphens may delimit ranges; the Unicode minus is mathematical.
                    posAtt.setPos((ch == '−' ? SYMmath : PUNCTclause).ordinal());
                    offsetAtt.setOffset(correctOffset(start), correctOffset(offset));
                    return true;
                }
            }
            if ((props & Prop.TOKEN.mask) != 0) {
                afterColon = false;
                if (readWord()) return true;
                continue; // an entity decoded to a delimiter and the term evaporated
            }
            if ((props & Prop.HORIZONTAL_SPACE.mask) == 0) afterColon = false;
            skip();
        }
        return false;
    }


    /**
     * Consume spacing after an opening guillemet and test the next source character.
     * In TEXT mode, line endings remain available to {@link #readLineBreakRun()}.
     * In XML mode, line endings are treated like horizontal spacing.
     *
     * @return true if the next non-spacing character is uppercase or titlecase
     * @throws IOException if the input cannot be read
     */
    private boolean uppercaseAfterSpace() throws IOException
    {
        int c;
        while ((c = peek()) >= 0) {
            final int props = Char.props((char) c);
            if ((props & Prop.HORIZONTAL_SPACE.mask) == 0
                    && !(markupMode == MarkupMode.XML && (props & Prop.LINE_BREAK.mask) != 0)) {
                return (props & (Prop.UPPERCASE.mask | Prop.TITLECASE.mask)) != 0;
            }
            skip();
        }
        return false;
    }

    /**
     * Read a word-like token: letters, digits, apostrophes, hyphens, decoded XML entities,
     * internal or trailing dots after letters, and attached Unicode prime marks.
     *
     * @return {@code true} if a token was produced, {@code false} when a decoded entity acted
     *         as a delimiter before any term content accumulated
     * @throws IOException if the input cannot be read
     */
    private boolean readWord() throws IOException
    {
        int start = offset;
        int amp = -1;         // term index of a possible XML entity
        boolean trailingDot = false;
        int c;

        while ((c = peek()) >= 0) {
            final char ch = (char) c;
            final int props = Char.props(ch);

            // A following letter continues an internal dotted form. A recognized brevidot may
            // also continue with any token char, as the hyphen in "J.-J.".
            if (trailingDot) {
                if ((props & Prop.LETTER.mask) == 0 && !isBrevidot(termAtt.buffer(), termAtt.length())) break;
                trailingDot = false;
            }

            // Decode the five predefined XML entities. Unknown entities remain verbatim.
            if (ch == ';' && amp >= 0 && termAtt.length() >= amp + 2) {
                termAtt.append(';');
                skip();
                final int spellingStart = amp;
                amp = -1;
                final int entityStart = offset - (termAtt.length() - spellingStart);
                final char decoded = decodeXmlEntity(termAtt.buffer(), spellingStart, termAtt.length());
                if (decoded == 0) {
                    continue;
                }
                termAtt.setLength(spellingStart);
                final int decodedProps = Char.props(decoded);
                if ((decodedProps & ENTITY_DELIMITER) != 0) {
                    pendingChar = decoded;
                    pendingStart = entityStart;
                    pendingEnd = offset;
                    if (termAtt.length() > 0) {
                        offsetAtt.setOffset(correctOffset(start), correctOffset(entityStart));
                        return true;
                    }
                    return emitPendingChar();
                }
                if ((decodedProps & Prop.TOKEN.mask) != 0) {
                    if (termAtt.length() == 0) start = entityStart;
                    termAtt.append(normalizeTokenChar(decoded));
                    continue;
                }
                // '<', '>' or any other decoded character acts as a plain delimiter.
                if (termAtt.length() > 0) {
                    offsetAtt.setOffset(correctOffset(start), correctOffset(entityStart));
                    return true;
                }
                return false;
            }

            // Dot after a letter: may be abbrev/internal dot. Append now; decide on next char.
            if (ch == '.' && termAtt.length() > 0 && endsWithLetter(termAtt.buffer(), termAtt.length())) {
                termAtt.append('.');
                skip();
                trailingDot = true;
                continue;
            }

            // Attached prime marks are retained without interpreting the word shape.
            if ((props & Prop.PRIME.mask) != 0 && termAtt.length() != 0) {
                termAtt.append(ch);
                skip();
                if (termAtt.length() >= TOKEN_MAX_SIZE) break;
                continue;
            }

            // Clause punctuation, sentence punctuation, '<', whitespace: end of word.
            if ((props & Prop.TOKEN.mask) == 0) break;

            if (ch == '&' && !inCdata) amp = termAtt.length();
            termAtt.append(normalizeTokenChar(ch));
            skip();
            if (termAtt.length() >= TOKEN_MAX_SIZE) break; // cut overly long tokens
        }

        offsetAtt.setOffset(correctOffset(start), correctOffset(offset));
        return true;
    }

    /**
     * Remember an unresolved dotted token in the current lookahead sequence. The read cursor
     * sits just after the final dot of the token.
     *
     * @param queueIndex logical index of the token in {@link #lookahead}
     */
    private void rememberCandidate(final int queueIndex)
    {
        if (candidateCount == candidateIndices.length) {
            final int capacity = candidateCount * 2;
            candidateIndices = Arrays.copyOf(candidateIndices, capacity);
            candidateDotStarts = Arrays.copyOf(candidateDotStarts, capacity);
            candidateDotEnds = Arrays.copyOf(candidateDotEnds, capacity);
        }
        candidateIndices[candidateCount] = queueIndex;
        candidateDotStarts[candidateCount] = correctOffset(offset - 1);
        candidateDotEnds[candidateCount] = correctOffset(offset);
        candidateCount++;
    }

    /**
     * Remove the final dot from a queued word token and shorten its end offset accordingly.
     *
     * @param candidate queued dotted-token state
     * @param dotStart corrected start offset of the final dot
     */
    private static void removeTrailingDot(
        final AttributeSource candidate,
        final int dotStart
    ) {
        final CharTermAttribute term = candidate.getAttribute(CharTermAttribute.class);
        term.setLength(term.length() - 1);

        final OffsetAttribute offsets = candidate.getAttribute(OffsetAttribute.class);
        offsets.setOffset(offsets.startOffset(), dotStart);
    }

    /**
     * Reset internal state for a new input.
     *
     * @throws IOException if the input stream cannot be reset
     */
    @Override
    public void reset() throws IOException
    {
        super.reset();
        bufferIndex = 0;
        bufferLength = 0;
        numberPreviewLength = 0;
        offset = 0;
        pendingChar = -1;
        afterColon = false;
        afterNumber = false;
        inCdata = false;
        candidateCount = 0;
        if (lookahead != null) lookahead.clear();
        buffer.reset();
    }

    /**
     * Buffer an unresolved dotted-token sequence and read raw tokens until its dots can be
     * classified. The current token is the first unresolved dotted token. On return the
     * lookahead queue holds the whole sequence in output order, detached dots included.
     *
     * @throws IOException if the input cannot be read
     */
    private void resolveDottedSequence() throws IOException
    {
        if (lookahead == null) {
            lookahead = new TokenStateQueue(
                LOOKAHEAD_INITIAL_CAPACITY,
                2 * LOOKAHEAD_MAX_CAPACITY,
                OverflowPolicy.GROW,
                this
            );
        }

        candidateCount = 0;
        lookahead.addLast(this);
        rememberCandidate(0);

        while (readToken()) {
            lookahead.addLast(this);
            switch (dotAction()) {
                case WAIT -> { }
                case CANDIDATE -> rememberCandidate(lookahead.size() - 1);
                case KEEP -> { return; }
                case DETACH -> {
                    detachDots(null);
                    return;
                }
                case MERGE -> {
                    detachDots(lookahead.peekLast());
                    return;
                }
            }
        }

        detachDots(null); // end of input
    }

    /**
     * Consume the char at the read cursor.
     */
    private void skip()
    {
        if (numberPreviewLength > 0) {
            System.arraycopy(numberPreview, 1, numberPreview, 0, --numberPreviewLength);
        }
        else {
            bufferIndex++;
        }
        offset++;
    }

    /**
     * Test the first non-space character of the surface term for sentence-start
     * evidence, independently of editorial normalization.
     *
     * @param source token state to inspect
     * @return {@code true} for a number or a token beginning with uppercase/titlecase
     */
    private static boolean startsSentence(final AttributeSource source)
    {
        final CharSequence term = source.getAttribute(CharTermAttribute.class);
        final int length = term.length();
        int i = 0;
        while (i < length && Char.isSpace(term.charAt(i))) i++;
        if (i == length) return false;

        final int props = Char.props(term.charAt(i));
        if ((props & SENTENCE_START) != 0) return true;
        return (props & Prop.MINUS_SIGN.mask) != 0 && i + 1 < length && Char.isDigit(term.charAt(i + 1));
    }
}

/*
 * Alix, A Lucene Indexer for XML documents.
 *
 * Copyright 2016 Frédéric Glorieux <frederic.glorieux@fictif.org>
 * Copyright 2009 Pierre Dittgen <pierre@dittgen.org>
 *                Frédéric Glorieux <frederic.glorieux@fictif.org>
 *
 * Alix is a java library to index and search XML text documents
 * with Lucene https://lucene.apache.org/core/
 * including linguistic tools for French,
 * available under Apache license.
 *
 * Alix has been started in 2009 under the javacrim project
 * https://sf.net/projects/javacrim/
 * for a java course at Inalco  http://www.lat-mosaique.com/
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
package com.github.oeuvres.alix.lucene.analysis.fr;

import java.io.IOException;

import org.apache.lucene.analysis.CharArrayMap;
import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.KeywordAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.util.AttributeSource;

import com.github.oeuvres.alix.common.Upos;
import com.github.oeuvres.alix.lucene.analysis.TokenStateQueue;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.BoundaryAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;

/**
 * Splits French elided prefixes and hyphenated clitics into successive tokens.
 * The input must use canonical ASCII apostrophes and hyphens. Offsets refer
 * to the source spans. A preceding boundary and position increment belong
 * only to the first emitted part of the original token. XML and keyword
 * tokens are passed through unchanged, including protected mathematical forms.
 *
 * <p>Standalone elided prefixes, which can occur at inline markup boundaries,
 * retain their lexical value instead of losing their apostrophe. Ambiguous
 * standalone l' and s' are retained for subsequent linguistic analysis.</p>
 *
 * <p>Known unsupported combinations include donne-m'en, emmène-m'y and
 * dessine-m'en.</p>
 */
public class FrenchCliticSplitFilter extends TokenFilter
{
    /** Maximum number of queued split parts. */
    private static final int MAX_SPLITS = 8;

    private final CharTermAttribute termAtt = addAttribute(CharTermAttribute.class);
    private final OffsetAttribute offsetAtt = addAttribute(OffsetAttribute.class);
    private final PosAttribute posAtt = addAttribute(PosAttribute.class);
    private final KeywordAttribute keywordAtt = addAttribute(KeywordAttribute.class);
    private final BoundaryAttribute boundaryAtt = addAttribute(BoundaryAttribute.class);
    private TokenStateQueue queue;
    private AttributeSource original;
    private AttributeSource scratch;
    private CharTermAttribute scratchTerm;
    private OffsetAttribute scratchOffset;
    private PositionIncrementAttribute scratchPosInc;
    private BoundaryAttribute scratchBoundary;

    /** Lexicalized forms that must remain intact. */
    private static final CharArraySet KEEP_AS_IS = new CharArraySet(32, true);
    static {
        KEEP_AS_IS.add("c'est-à-dire");
        KEEP_AS_IS.add("d'abord");
        KEEP_AS_IS.add("d'accord");
        KEEP_AS_IS.add("d'ailleurs");
        KEEP_AS_IS.add("d'après");
        KEEP_AS_IS.add("d'autant");
        KEEP_AS_IS.add("d'autre");
        KEEP_AS_IS.add("d'autres");
        KEEP_AS_IS.add("d'avec");
        KEEP_AS_IS.add("d'emblée");
        KEEP_AS_IS.add("d'entre");
        KEEP_AS_IS.add("d'ici");
        KEEP_AS_IS.add("l'on");
        KEEP_AS_IS.add("n'empêche");
        KEEP_AS_IS.add("n'est-ce");
        KEEP_AS_IS.add("n'importe");
        KEEP_AS_IS.add("qu'est-ce");
        KEEP_AS_IS.add("qu'en-dira-t-on");
        KEEP_AS_IS.add("quelqu'un");
    }

    /** Expansion of s' before il or ils. */
    private static final char[] SI = "si".toCharArray();

    /** Elided prefix mappings. */
    private static final CharArrayMap<char[]> PREFIX = new CharArrayMap<>(30, true);
    static {
        PREFIX.put("c'", "ce".toCharArray());
        PREFIX.put("d'", "de".toCharArray());
        PREFIX.put("j'", "je".toCharArray());
        PREFIX.put("jusqu'", "jusque".toCharArray());
        PREFIX.put("l'", "l'".toCharArray());
        PREFIX.put("lorsqu'", "lorsque".toCharArray());
        PREFIX.put("m'", "me".toCharArray());
        PREFIX.put("n'", "ne".toCharArray());
        PREFIX.put("presqu'", "presque".toCharArray());
        PREFIX.put("puisqu'", "puisque".toCharArray());
        PREFIX.put("qu'", "que".toCharArray());
        PREFIX.put("quoiqu'", "quoique".toCharArray());
        PREFIX.put("s'", "se".toCharArray());
        PREFIX.put("t'", "te".toCharArray());
        PREFIX.put("très-", "très".toCharArray());
    }

    /** Apostrophe suffix mappings; null means the suffix is not emitted. */
    private static final CharArrayMap<char[]> APOS_SUFFIX = new CharArrayMap<>(4, true);
    static {
        APOS_SUFFIX.put("'s", null);
    }

    /** Hyphen suffix mappings; null means the suffix is not emitted. */
    private static final CharArrayMap<char[]> SUFFIX = new CharArrayMap<>(30, true);
    static {
        SUFFIX.put("-ce", "ce".toCharArray());
        SUFFIX.put("-ci", null);
        SUFFIX.put("-elle", "elle".toCharArray());
        SUFFIX.put("-elles", "elles".toCharArray());
        SUFFIX.put("-en", "en".toCharArray());
        SUFFIX.put("-eux", "eux".toCharArray());
        SUFFIX.put("-il", "il".toCharArray());
        SUFFIX.put("-ils", "ils".toCharArray());
        SUFFIX.put("-je", "je".toCharArray());
        SUFFIX.put("-la", "la".toCharArray());
        SUFFIX.put("-là", null);
        SUFFIX.put("-le", "le".toCharArray());
        SUFFIX.put("-les", "les".toCharArray());
        SUFFIX.put("-leur", "leur".toCharArray());
        SUFFIX.put("-lui", "lui".toCharArray());
        SUFFIX.put("-me", "me".toCharArray());
        SUFFIX.put("-moi", "moi".toCharArray());
        SUFFIX.put("-nous", "nous".toCharArray());
        SUFFIX.put("-on", "on".toCharArray());
        SUFFIX.put("-t", null);
        SUFFIX.put("-te", "te".toCharArray());
        SUFFIX.put("-toi", "toi".toCharArray());
        SUFFIX.put("-tu", "tu".toCharArray());
        SUFFIX.put("-vous", "vous".toCharArray());
        SUFFIX.put("-y", "y".toCharArray());
    }

    /**
     * Creates a clitic splitter.
     * @param input upstream token stream with canonical apostrophes and hyphens
     */
    public FrenchCliticSplitFilter(final TokenStream input)
    {
        super(input);
    }

    /**
     * Emits the next token or split part, retaining protected upstream annotations.
     * @return true if a token is emitted, false at end of input
     * @throws IOException if the upstream stream cannot advance
     */
    @Override
    public final boolean incrementToken() throws IOException
    {
        ensureQueue();
        if (!queue.isEmpty()) {
            clearAttributes();
            queue.removeFirst(this);
        }
        else if (!input.incrementToken()) return false;

        if (keywordAtt.isKeyword() || posAtt.getPos() == Upos.XML.ordinal()) return true;

        final int termLength = termAtt.length();
        if (termLength > 1) {
            final char last = termAtt.charAt(termLength - 1);
            if (last == '\'' || last == '\u2019') {
                // Standalone clitics may precede an inline XML tag or a space.
                // Unlike ordinary trailing quotation marks, they are lexical.
                final char[] buf = termAtt.buffer();
                if (last == '\u2019') buf[termLength - 1] = '\'';
                final char[] value = PREFIX.get(buf, 0, termLength);
                if (value != null) {
                    if (!(termLength == 2 && (buf[0] == 's' || buf[0] == 'S'))) {
                        termAtt.copyBuffer(value, 0, value.length);
                    }
                    return true;
                }
                termAtt.setLength(termLength - 1);
                offsetAtt.setOffset(offsetAtt.startOffset(), offsetAtt.endOffset() - 1);
            }
        }
        if (keepAsIs()) return true;
        this.copyTo(original);

        while (true) {
            final int len = termAtt.length();
            if (len <= 1) return true;
            final char[] buf = termAtt.buffer();
            final int hyphLast = lastIndex(buf, len, '-');
            final int aposFirst = firstAposIndex(buf, len);
            if (aposFirst < 0 && hyphLast < 0) return true;
            if (aposFirst == len - 1) return true;

            if (aposFirst > 0) {
                final int prefixLen = aposFirst + 1;
                char[] value = PREFIX.get(buf, 0, prefixLen);
                if (value != null) {
                    if (prefixLen == 2 && (buf[0] == 's' || buf[0] == 'S')
                            && isIlOrIls(buf, prefixLen, len - prefixLen)) value = SI;
                    if (queue.size() >= MAX_SPLITS) {
                        rollbackToOriginal();
                        return true;
                    }
                    final int startOffset = offsetAtt.startOffset();
                    bufferFromCurrent(buf, prefixLen, len - prefixLen,
                        startOffset + prefixLen, offsetAtt.endOffset(), false);
                    termAtt.copyBuffer(value, 0, value.length);
                    offsetAtt.setOffset(startOffset, startOffset + prefixLen);
                    return true;
                }
            }

            final int aposLast = aposFirst < 0 ? -1 : lastIndex(buf, len, '\'');
            if (aposLast > 0) {
                final int suffixLen = len - aposLast;
                if (APOS_SUFFIX.containsKey(buf, aposLast, suffixLen)) {
                    final char[] value = APOS_SUFFIX.get(buf, aposLast, suffixLen);
                    if (value != null) {
                        if (queue.size() >= MAX_SPLITS) {
                            rollbackToOriginal();
                            return true;
                        }
                        bufferFromCurrent(value, 0, value.length,
                            offsetAtt.startOffset() + aposLast, offsetAtt.endOffset(), true);
                    }
                    offsetAtt.setOffset(offsetAtt.startOffset(), offsetAtt.startOffset() + aposLast);
                    termAtt.setLength(aposLast);
                    continue;
                }
            }

            if (hyphLast > 0) {
                final int suffixLen = len - hyphLast;
                if (SUFFIX.containsKey(buf, hyphLast, suffixLen)) {
                    final char[] value = SUFFIX.get(buf, hyphLast, suffixLen);
                    if (value != null) {
                        if (queue.size() >= MAX_SPLITS) {
                            rollbackToOriginal();
                            return true;
                        }
                        bufferFromCurrent(value, 0, value.length,
                            offsetAtt.startOffset() + hyphLast, offsetAtt.endOffset(), true);
                    }
                    offsetAtt.setOffset(offsetAtt.startOffset(), offsetAtt.startOffset() + hyphLast);
                    termAtt.setLength(hyphLast);
                    continue;
                }
            }
            return true;
        }
    }

    /**
     * Resets the filter and buffered token states.
     * @throws IOException if the upstream stream cannot reset
     */
    @Override
    public void reset() throws IOException
    {
        super.reset();
        if (queue != null) queue.clear();
    }

    /**
     * Buffers a split-off part with its own source offsets and one position.
     * Neither the original leading gap nor its boundary is duplicated.
     * @param buf split part characters
     * @param off first character
     * @param len number of characters
     * @param startOffset start of the source span
     * @param endOffset end of the source span
     * @param first true to insert before other buffered parts (a suffix)
     */
    private void bufferFromCurrent(final char[] buf, final int off, final int len,
        final int startOffset, final int endOffset, final boolean first)
    {
        this.copyTo(scratch);
        scratchTerm.copyBuffer(buf, off, len);
        scratchOffset.setOffset(startOffset, endOffset);
        scratchPosInc.setPositionIncrement(1);
        scratchBoundary.setBoundary(BoundaryAttribute.NONE);
        if (first) queue.addFirst(scratch);
        else queue.addLast(scratch);
    }

    /** Initializes the queue and reusable attribute snapshots on first use. */
    private void ensureQueue()
    {
        if (queue != null) return;
        queue = new TokenStateQueue(MAX_SPLITS, MAX_SPLITS,
            TokenStateQueue.OverflowPolicy.THROW, this);
        scratch = this.cloneAttributes();
        scratch.clearAttributes();
        scratchTerm = scratch.getAttribute(CharTermAttribute.class);
        scratchOffset = scratch.getAttribute(OffsetAttribute.class);
        scratchPosInc = scratch.getAttribute(PositionIncrementAttribute.class);
        scratchBoundary = scratch.getAttribute(BoundaryAttribute.class);
        original = this.cloneAttributes();
        original.clearAttributes();
    }

    /**
     * Finds the first canonical apostrophe.
     * @param buf token buffer
     * @param len token length
     * @return character index, or -1 if absent
     */
    private static int firstAposIndex(final char[] buf, final int len)
    {
        for (int i = 0; i < len; i++) if (buf[i] == '\'') return i;
        return -1;
    }

    /**
     * Tests whether a remainder is il or ils, ignoring case.
     * @param buf token buffer
     * @param off start of the remainder
     * @param len remainder length
     * @return true for il or ils
     */
    private static boolean isIlOrIls(final char[] buf, final int off, final int len)
    {
        if (len != 2 && len != 3) return false;
        if ((buf[off] != 'i' && buf[off] != 'I')
                || (buf[off + 1] != 'l' && buf[off + 1] != 'L')) return false;
        return len == 2 || buf[off + 2] == 's' || buf[off + 2] == 'S';
    }

    /**
     * Tests whether the token is a lexicalized exception.
     * @return true if it must not be split
     */
    private boolean keepAsIs()
    {
        return termAtt.length() > 0 && KEEP_AS_IS.contains(termAtt.buffer(), 0, termAtt.length());
    }

    /**
     * Finds the last occurrence of a delimiter.
     * @param buf token buffer
     * @param len token length
     * @param delimiter character to find
     * @return character index, or -1 if absent
     */
    private static int lastIndex(final char[] buf, final int len, final char delimiter)
    {
        for (int i = len - 1; i >= 0; i--) if (buf[i] == delimiter) return i;
        return -1;
    }

    /** Restores the unsplit token if the split budget is exceeded. */
    private void rollbackToOriginal()
    {
        if (queue != null) queue.clear();
        original.copyTo(this);
    }
}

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
 * for a java course at Inalco http://www.er-tim.fr/
 * Alix continues the concepts of SDX under another licence
 * «Système de Documentation XML»
 * 2000-2010 Ministère de la culture et de la communication (France), AJLSM.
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
import java.util.Objects;

import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.KeywordAttribute;

import com.github.oeuvres.alix.lucene.analysis.tokenattributes.LemmaAttribute;
import com.github.oeuvres.alix.lucene.analysis.util.TermProbe;
import com.github.oeuvres.alix.util.Char;
import com.github.oeuvres.alix.util.CharsMap;

/**
 * Applies whole-token dictionary replacements to the surface term or canonical lemma.
 *
 * <p>In {@link Mode#TERM} mode, the filter reads and replaces the current
 * {@link CharTermAttribute}. This is suitable for orthographic normalization
 * before POS tagging and lemmatization.</p>
 *
 * <p>In {@link Mode#LEMMA} mode, the filter reads the resolved
 * {@link LemmaAttribute}, or the term if no lemma is available, and writes
 * the replacement to {@code LemmaAttribute}. This is suitable for corpus-specific
 * lexical reduction after lemmatization. A nonempty lemma is authoritative:
 * a failed lemma lookup does not trigger a surface-form lookup.</p>
 *
 * <p>Both modes try an exact match first, then a lowercase lookup if the
 * first character is uppercase. Keywords and empty input values are preserved.
 * Each token undergoes at most one replacement; mappings are not followed
 * recursively. POS, offsets, positions and other token attributes are unchanged.
 * The map must not be modified during analysis.</p>
 */
public final class ReplaceFilter extends TokenFilter
{
    /** Selects the input and output attributes for dictionary replacement. */
    public enum Mode
    {
        /** Read and replace the surface term. */
        TERM,
        /** Read the canonical value and write the replacement to the lemma. */
        LEMMA
    }

    /** Whole-token replacement table. */
    private final CharsMap map;

    /** Selected replacement mode. */
    private final Mode mode;

    /** Current surface term. */
    private final CharTermAttribute termAtt = addAttribute(CharTermAttribute.class);

    /** Keyword protection shared with upstream filters. */
    private final KeywordAttribute keywordAtt = addAttribute(KeywordAttribute.class);

    /** Canonical output attribute, registered only in lemma mode. */
    private final LemmaAttribute lemmaAtt;

    /** Reusable lowercase lookup buffer. */
    private final TermProbe probe = new TermProbe();

    /**
     * Creates a surface-term replacement filter, preserving the original API.
     * @param input upstream token stream
     * @param map whole-token replacement table
     */
    public ReplaceFilter(final TokenStream input, final CharsMap map)
    {
        this(input, map, Mode.TERM);
    }

    /**
     * Creates a replacement filter for the selected attribute channel.
     * @param input upstream token stream
     * @param map whole-token replacement table
     * @param mode surface-term or canonical-lemma replacement
     * @throws NullPointerException if any argument is null
     */
    public ReplaceFilter(final TokenStream input, final CharsMap map, final Mode mode)
    {
        super(Objects.requireNonNull(input, "input"));
        this.map = Objects.requireNonNull(map, "map");
        this.mode = Objects.requireNonNull(mode, "mode");
        lemmaAtt = mode == Mode.LEMMA ? addAttribute(LemmaAttribute.class) : null;
    }

    /**
     * Advances the stream and replaces the selected lexical value if mapped.
     * @return true if a token is available, false at end of stream
     * @throws IOException if the upstream stream cannot advance
     * @throws IllegalStateException if a lemma mapping has an empty replacement
     */
    @Override
    public boolean incrementToken() throws IOException
    {
        if (!input.incrementToken()) return false;
        if (keywordAtt.isKeyword()) return true;

        final boolean hasLemma = lemmaAtt != null && lemmaAtt.length() != 0;
        final char[] src = hasLemma ? lemmaAtt.buffer() : termAtt.buffer();
        final int len = hasLemma ? lemmaAtt.length() : termAtt.length();
        final int valueOrd = lookup(src, len);
        if (valueOrd < 0) return true;

        final int valueLen = map.len(valueOrd);
        if (mode == Mode.LEMMA) {
            if (valueLen == 0) {
                throw new IllegalStateException("Empty lemma replacement for " + new String(src, 0, len));
            }
            map.copy(valueOrd, lemmaAtt.resizeBuffer(valueLen), 0);
            lemmaAtt.setLength(valueLen);
        }
        else {
            map.copy(valueOrd, termAtt.resizeBuffer(valueLen), 0);
            termAtt.setLength(valueLen);
        }
        return true;
    }

    /**
     * Resolves a replacement using the existing exact-then-lowercase policy.
     * @param src source character buffer
     * @param len significant length of the source buffer
     * @return mapped value ordinal, or a negative value when no mapping exists
     */
    private int lookup(final char[] src, final int len)
    {
        if (len == 0) return -1;
        final int valueOrd = map.valueOrd(src, 0, len);
        if (valueOrd >= 0 || mode == Mode.LEMMA || !Char.isUpperCase(src[0])) return valueOrd;
        probe.copyFrom(src, 0, len).toLowerCase();
        return map.valueOrd(probe);
    }
}

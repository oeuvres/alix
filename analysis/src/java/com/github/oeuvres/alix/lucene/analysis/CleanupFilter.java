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

import static com.github.oeuvres.alix.lucene.analysis.tokenattributes.TokenFlags.NONWORD;

import java.io.IOException;
import java.util.Objects;

import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.FlagsAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;

import com.github.oeuvres.alix.common.Upos;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.LemmaAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;

/**
 * Final field-aware cleanup and projection of annotated tokens.
 *
 * <p>Markup and dictionary-listed noise are removed without adding positional
 * gaps. Punctuation, symbols, empty terms, rejected lexical entries and tokens
 * marked NONWORD are removed with their positional increments preserved,
 * except where an existing skip rule takes precedence.</p>
 *
 * <p>Lexical exclusions use the resolved lemma, or the surface term when no
 * lemma is present. Word2Vec fields project numerical categories to semantic
 * markers using the authoritative upstream POS. Recognized quantity dimensions
 * and ages keep their canonical values. Taxonomic annotations become a shared
 * marker. Other fields retain their existing canonical representations.</p>
 *
 * <p>Grammatical interpretation belongs to upstream filters. No POS is
 * assigned or inferred here.</p>
 */
public class CleanupFilter extends TokenFilter
{
    /** Field being analyzed, available to field-specific policy overrides. */
    protected final String fieldName;
    /** Shared token control flags, including lexical rejection. */
    private final FlagsAttribute flagsAtt = addAttribute(FlagsAttribute.class);
    /** Resolved lemma, when distinct from the term. */
    private final LemmaAttribute lemmaAtt = addAttribute(LemmaAttribute.class);
    /** POS annotation established upstream. */
    private final PosAttribute posAtt = addAttribute(PosAttribute.class);
    /** Position increment of the current token. */
    private final PositionIncrementAttribute posIncrAtt = addAttribute(PositionIncrementAttribute.class);
    /** Sum of position increments from rejected tokens. */
    private int pendingHoles;
    /** Optional lexical exclusions that preserve positional gaps. */
    public final CharArraySet rejected;
    /** Optional noise exclusions that collapse positions. */
    public final CharArraySet skipped;
    /** Surface or canonical term provided by the upstream stream. */
    private final CharTermAttribute termAtt = addAttribute(CharTermAttribute.class);
    /** Whether the field is a Word2Vec training field. */
    private final boolean word2vec;
    /** Generic numerical notation marker for Word2Vec training. */
    protected static final String NUMBER_MARKER = "[chiffre]";
    /** Inclusive lower bound of the calendar-year projection heuristic. */
    private static final int YEAR_MIN = 1800;
    /** Inclusive upper bound of the calendar-year projection heuristic. */
    private static final int YEAR_MAX = 2099;

    /**
     * Creates a field-aware cleanup filter.
     * @param input annotated upstream stream
     * @param fieldName name supplied by the analyzer
     * @param skipped optional noise dictionary, with positions collapsed
     * @param rejected optional lexical exclusion dictionary, with gaps preserved
     */
    public CleanupFilter(final TokenStream input, final String fieldName,
        final CharArraySet skipped, final CharArraySet rejected)
    {
        super(input);
        this.fieldName = Objects.requireNonNull(fieldName, "fieldName");
        this.word2vec = fieldName.startsWith("word2vec");
        this.skipped = skipped;
        this.rejected = rejected;
    }

    /**
     * Preserves trailing gaps at end of input.
     * @throws IOException if the upstream stream cannot finish
     */
    @Override
    public void end() throws IOException
    {
        super.end();
        posIncrAtt.setPositionIncrement(posIncrAtt.getPositionIncrement() + pendingHoles);
        pendingHoles = 0;
    }

    /**
     * Emits the next accepted token, applying projection and pending gaps.
     * @return true if a token is emitted, false at end of input
     * @throws IOException if the upstream stream cannot advance
     */
    @Override
    public final boolean incrementToken() throws IOException
    {
        while (input.incrementToken()) {
            final Upos pos = Upos.get(posAtt.getPos());
            if (pos == null) {
                throw new IllegalStateException("Invalid upstream POS: " + posAtt.getPos());
            }
            if (termAtt.length() == 0) {
                pendingHoles += posIncrAtt.getPositionIncrement();
                continue;
            }
            if (skip(pos)) continue;
            if (!accept(pos)) {
                pendingHoles += posIncrAtt.getPositionIncrement();
                continue;
            }
            rewriteTerm(pos);
            posIncrAtt.setPositionIncrement(posIncrAtt.getPositionIncrement() + pendingHoles);
            pendingHoles = 0;
            return true;
        }
        return false;
    }

    /**
     * Resets the filter for another input stream.
     * @throws IOException if the upstream stream cannot be reset
     */
    @Override
    public void reset() throws IOException
    {
        super.reset();
        pendingHoles = 0;
    }

    /**
     * Determines whether a token is emitted or rejected with a positional gap.
     * @param pos upstream grammatical annotation
     * @return true to emit the token
     */
    protected boolean accept(final Upos pos)
    {
        final Upos base = pos.base();
        return (flagsAtt.getFlags() & NONWORD) == 0
            && (!word2vec || pos != Upos.NUMref)
            && base != Upos.PUNCT && base != Upos.SYM && !contains(rejected);
    }

    /**
     * Determines whether a token is removed without propagating its position.
     * @param pos upstream grammatical annotation
     * @return true to collapse the token's position
     */
    protected boolean skip(final Upos pos)
    {
        if (pos == Upos.XML) return true;
        final Upos base = pos.base();
        if (base == Upos.PUNCT || base == Upos.SYM) return false;
        return contains(skipped);
    }

    /**
     * Selects the lemma or surface representation for Word2Vec training.
     * Canonical indexing always uses the available lemma.
     * @param pos upstream POS ordinal
     * @return true to project the lemma
     */
    protected boolean useLemma(final int pos)
    {
        return true;
    }

    /**
     * Tests a lexical exclusion set against the canonical lexical form.
     * @param set optional exclusion set
     * @return true if the resolved lemma or fallback term is in the set
     */
    private boolean contains(final CharArraySet set)
    {
        if (set == null) return false;
        if (lemmaAtt.length() != 0) {
            return set.contains(lemmaAtt.buffer(), 0, lemmaAtt.length());
        }
        return set.contains(termAtt.buffer(), 0, termAtt.length());
    }

    /**
     * Recognizes a probable calendar year from four literal ASCII digits.
     * Measurements and references have already been classified upstream.
     * @param term original numerical form
     * @return true for a value in the configured historical interval
     */
    private static boolean probableYear(final CharSequence term)
    {
        if (term.length() != 4) return false;
        int year = 0;
        for (int i = 0; i < term.length(); i++) {
            final char c = term.charAt(i);
            if (c < '0' || c > '9') return false;
            year = year * 10 + c - '0';
        }
        return year >= YEAR_MIN && year <= YEAR_MAX;
    }

    /**
     * Projects the canonical token without altering POS or lemma. For training,
     * the numerical categories already established by NumberFilter take
     * precedence over the generic numerical marker. QuantityFilter supplies
     * the dimension lemma directly; there is no second dimension dictionary.
     * @param pos upstream grammatical annotation
     */
    private void rewriteTerm(final Upos pos)
    {
        if (word2vec) {
            if (pos == Upos.NUMword) {
                termAtt.setEmpty().append("[nombre]");
                return;
            }
            if (pos.base() == Upos.NUM && pos != Upos.NUMdate) {
                final String marker = probableYear(termAtt) ? "[année]" : NUMBER_MARKER;
                termAtt.setEmpty().append(marker);
                return;
            }
            if (pos == Upos.NOUNtaxon) {
                termAtt.setEmpty().append("[taxon]");
                return;
            }
            if (pos == Upos.NOUNqty) {
                if (lemmaAtt.length() == 0) termAtt.setEmpty().append(NUMBER_MARKER);
                else termAtt.copyBuffer(lemmaAtt.buffer(), 0, lemmaAtt.length());
                return;
            }
        }
        if (lemmaAtt.length() != 0 && (!word2vec || useLemma(pos.ordinal()))) {
            termAtt.copyBuffer(lemmaAtt.buffer(), 0, lemmaAtt.length());
        }
    }
}

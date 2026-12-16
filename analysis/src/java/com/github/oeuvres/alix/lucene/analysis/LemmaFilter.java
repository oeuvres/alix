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

import static com.github.oeuvres.alix.lucene.analysis.tokenattributes.TokenFlags.RECOGNIZED;
import static com.github.oeuvres.alix.util.LemmaLexicon.NO_LEMMA;

import java.io.IOException;
import java.util.Objects;

import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.FlagsAttribute;
import org.apache.lucene.analysis.tokenattributes.KeywordAttribute;
import org.apache.lucene.analysis.tokenattributes.TypeAttribute;

import com.github.oeuvres.alix.common.Upos;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.LemmaAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;
import com.github.oeuvres.alix.lucene.analysis.util.TermProbe;
import com.github.oeuvres.alix.util.Char;
import com.github.oeuvres.alix.util.LemmaLexicon;

/**
 * Looks up lexical lemmas after POS tagging and establishes lexical recognition.
 * Existing annotations, numerical candidate resolution, sparse lemmas and
 * recognition flags are preserved. Lowercase lookup of capitalized words is
 * limited to sentence starts and attested closed-class readings. Exact-case
 * entries and protected uppercase words take precedence. The surface term is
 * never changed by lexical lookup. Statistical POS predictions are not changed.
 */
public final class LemmaFilter extends TokenFilter
{
    private final LemmaLexicon lexicon;
    private final CharArraySet propn;
    private final CharArraySet ucwords;
    private final TermProbe probe = new TermProbe();
    private final CharTermAttribute termAtt = addAttribute(CharTermAttribute.class);
    private final FlagsAttribute flagsAtt = addAttribute(FlagsAttribute.class);
    private final KeywordAttribute keywordAtt = addAttribute(KeywordAttribute.class);
    private final PosAttribute posAtt = addAttribute(PosAttribute.class);
    private final TypeAttribute typeAtt = addAttribute(TypeAttribute.class);
    private final LemmaAttribute lemmaAtt = addAttribute(LemmaAttribute.class);
    private boolean sentenceStart = true;

    /**
     * Creates a lemmatization side-channel filter without a proper-name set.
     * @param input input token stream
     * @param lexicon lemma lexicon
     * @throws NullPointerException if input or lexicon is null
     */
    public LemmaFilter(final TokenStream input, final LemmaLexicon lexicon)
    {
        this(input, lexicon, null);
    }

    /**
     * Creates a lemmatization side-channel filter.
     * @param input input token stream
     * @param lexicon lemma lexicon
     * @param propn optional proper-name set
     * @throws NullPointerException if input or lexicon is null
     */
    public LemmaFilter(final TokenStream input, final LemmaLexicon lexicon,
        final CharArraySet propn)
    {
        this(input, lexicon, propn, null);
    }

    /**
     * Creates a lemmatizer with shared name and uppercase protections.
     * @param input input token stream
     * @param lexicon lemma lexicon
     * @param propn optional proper-name set
     * @param ucwords optional protected-uppercase set
     * @throws NullPointerException if input or lexicon is null
     */
    public LemmaFilter(final TokenStream input, final LemmaLexicon lexicon,
        final CharArraySet propn, final CharArraySet ucwords)
    {
        super(Objects.requireNonNull(input, "input"));
        this.lexicon = Objects.requireNonNull(lexicon, "lexicon");
        this.propn = propn;
        this.ucwords = ucwords;
    }

    /**
     * Resolves the next token's lemma and lexical recognition.
     * @return true if a token is available, false at end of stream
     * @throws IOException if the upstream stream cannot advance
     */
    @Override
    public boolean incrementToken() throws IOException
    {
        lemmaAtt.setEmpty();
        if (!input.incrementToken()) return false;
        final Upos pos = Upos.get(posAtt.getPos());
        if (pos == null) throw new IllegalStateException("Invalid upstream POS: " + posAtt.getPos());
        final Upos base = pos.base();
        final boolean boundary = isSentenceBoundary(pos.ordinal());
        if (boundary) sentenceStart = true;
        if (pos == Upos.XML || base == Upos.PUNCT || boundary) {
            recognize();
            return true;
        }
        if (termAtt.length() == 0) return true;
        final boolean atSentenceStart = sentenceStart;
        sentenceStart = false;
        if (keywordAtt.isKeyword() || MweFilter.TYPE_MWE.equals(typeAtt.type())
                || pos.isA(Upos.NUMcard) || pos == Upos.NUMdate || pos == Upos.ADJord
                || pos == Upos.NOUNage || pos == Upos.NOUNqty || base == Upos.SYM) {
            recognize();
            return true;
        }
        final NumberFilter.Candidate candidate = NumberFilter.resolveCandidate(termAtt, lemmaAtt, posAtt);
        if (candidate == NumberFilter.Candidate.ACCEPTED) {
            recognize();
            return true;
        }
        if (lemmaAtt.length() != 0 || base == Upos.NUM) {
            recognize();
            return true;
        }
        final int surfaceId = lexicon.ord(termAtt);
        final boolean fallback = candidate == NumberFilter.Candidate.NONE;
        final int termId = lexicalOrd(pos, atSentenceStart, surfaceId, fallback);
        if (termId < 0) {
            recognizeSurface();
            return true;
        }
        recognize();
        final int lemmaId = lookup(termId, pos, fallback);
        if (lemmaId >= 0 && lemmaId != surfaceId) copyLemma(lemmaId);
        return true;
    }

    /**
     * Resets sentence-position state for a reused token stream.
     * @throws IOException if the upstream stream cannot be reset
     */
    @Override
    public void reset() throws IOException
    {
        super.reset();
        sentenceStart = true;
        probe.clear();
    }

    /**
     * Copies an interned lexicon entry to the lemma output attribute.
     * @param lemmaId lexicon ordinal of the lemma
     */
    private void copyLemma(final int lemmaId)
    {
        final int len = lexicon.length(lemmaId);
        final char[] dst = lemmaAtt.resizeBuffer(len);
        lexicon.copy(lemmaId, dst, 0);
        lemmaAtt.setLength(len);
    }

    /**
     * Identifies closed-class categories eligible for internal case normalization.
     * Adverbs and interjections are excluded because they can carry lexical meaning.
     * @param pos base grammatical category, possibly null
     * @return true for a closed-class category
     */
    private static boolean isCaseNeutral(final Upos pos)
    {
        return pos == Upos.ADP || pos == Upos.AUX || pos == Upos.CCONJ
            || pos == Upos.DET || pos == Upos.PART || pos == Upos.PRON
            || pos == Upos.SCONJ;
    }

    /**
     * Resolves the surface ordinal for ordinary lemmatization.
     * @param pos upstream grammatical tag
     * @param atSentenceStart whether the token begins a sentence
     * @param exact original surface ordinal
     * @param fallback whether POS-independent mappings may be used
     * @return form ordinal, or a negative value when lookup is bypassed or fails
     */
    private int lexicalOrd(final Upos pos, final boolean atSentenceStart,
        final int exact, final boolean fallback)
    {
        if (pos.base() == Upos.PROPN) return -1;
        if (!Char.isUpperOrTitleCase(termAtt.charAt(0))) return exact;
        if (lookup(exact, pos, fallback) >= 0) return exact;
        if (ucwords != null && ucwords.contains(termAtt)) return -1;
        if (!atSentenceStart && (!isCaseNeutral(pos.base())
                || (propn != null && propn.contains(termAtt)))) return -1;
        probe.copyFrom(termAtt).toLowerCase();
        final int ord = lexicon.ord(probe);
        if (lookup(ord, pos, atSentenceStart && fallback) < 0) return -1;
        return ord;
    }

    /**
     * Looks up a lemma using exact POS, base POS, and optional POS-independent mapping.
     * @param termId interned surface form
     * @param pos upstream grammatical tag
     * @param fallback whether a POS-independent mapping may be used
     * @return lemma ordinal, or NO_LEMMA
     */
    private int lookup(final int termId, final Upos pos, final boolean fallback)
    {
        final Upos base = pos.base();
        int lemmaId = NO_LEMMA;
        if (base != null) {
            lemmaId = lexicon.lemmaId(termId, pos.ordinal());
            if (lemmaId == NO_LEMMA && base != pos) lemmaId = lexicon.lemmaId(termId, base.ordinal());
        }
        if (lemmaId == NO_LEMMA && fallback) lemmaId = lexicon.lemmaId(termId);
        return lemmaId;
    }

    /** Records recognition without overwriting existing flags. */
    private void recognize()
    {
        flagsAtt.setFlags(flagsAtt.getFlags() | RECOGNIZED);
    }

    /** Checks dictionary recognition without changing the surface or lemma. */
    private void recognizeSurface()
    {
        if (knownComponent(termAtt.buffer(), 0, termAtt.length()) || knownCompound()) recognize();
    }

    /**
     * Tests whether every component of a hyphenated surface form is attested.
     * @return true for a compound of at least two known components
     */
    private boolean knownCompound()
    {
        final char[] buffer = termAtt.buffer();
        final int length = termAtt.length();
        int start = 0;
        for (int i = 0; i < length; i++) {
            if (buffer[i] != '-') continue;
            if (!knownComponent(buffer, start, i - start)) return false;
            start = i + 1;
        }
        return start != 0 && knownComponent(buffer, start, length - start);
    }

    /**
     * Checks a component in the common-word and proper-name dictionaries.
     * @param buffer surface token buffer
     * @param offset component start
     * @param length component length
     * @return true if the component is attested
     */
    private boolean knownComponent(final char[] buffer, final int offset, final int length)
    {
        if (length == 0) return false;
        if (lexicon.ord(buffer, offset, length) >= 0
                || (propn != null && propn.contains(buffer, offset, length))) return true;
        if (!Char.isUpperOrTitleCase(buffer[offset])) return false;
        probe.copyFrom(buffer, offset, length).toLowerCase();
        return lexicon.ord(probe) >= 0 || (propn != null && propn.contains(probe));
    }

    /**
     * Tests whether a structural POS code starts a new sentence context.
     * @param posId POS code
     * @return true for a sentence or structural boundary
     */
    private static boolean isSentenceBoundary(final int posId)
    {
        return posId == Upos.PUNCTsent.ordinal() || posId == Upos.PUNCTpara.ordinal()
            || posId == Upos.PUNCTsection.ordinal() || posId == Upos.PUNCTstruct.ordinal();
    }
}

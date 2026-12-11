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
import static com.github.oeuvres.alix.util.LemmaLexicon.AMBIGUOUS_POS;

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
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.ProbAttribute;
import com.github.oeuvres.alix.lucene.analysis.util.TermProbe;
import com.github.oeuvres.alix.util.Char;
import com.github.oeuvres.alix.util.LemmaLexicon;

/**
 * Looks up lexical lemmas after POS tagging and establishes lexical recognition.
 *
 * <p>Confirmed numerical annotations, canonical ages and quantities, symbols,
 * keywords, proper names and canonical MWEs are protected. Ambiguous numerical
 * candidates are resolved by {@link NumberFilter#resolveCandidate} before
 * lexical lookup.</p>
 *
 * <p>Lexical lookup tries the exact POS, its standard UPOS base, then the
 * POS-independent mapping. The last fallback is not used for rejected numeric
 * candidates, so an unrelated dictionary sense cannot restore the candidate.
 * Other upstream lemma overrides are preserved.</p>
 *
 * <p>Authoritative keyword and MWE annotations, validated numeric candidates,
 * retained upstream lemmas and lexical dictionary membership establish the
 * {@link com.github.oeuvres.alix.lucene.analysis.tokenattributes.TokenFlags#RECOGNIZED}
 * flag. An identity lemma remains sparse. Final punctuation, symbol and number
 * categories are exempt from nonword testing. A predicted proper name does not
 * establish recognition. Unknown hyphenated compounds are recognized if every component belongs to the
 * lexical or proper-name dictionary. Existing upstream flags are preserved.</p>
 *
 * <p>Known capitalized common words are normalized to lowercase, except
 * acronyms and protected proper names. Unknown capitalized forms are retained.
 * Sentence boundaries reset the sentence-start state. XML and punctuation do
 * not consume it. At a sentence start, an unprotected statistical PROPN may
 * be corrected using a lowercase lexical entry: a unique POS is assigned,
 * while multiple POS mappings leave the token unresolved. Accepted numerical
 * candidates are refined to NUMcard, NUMword or ADJord.</p>
 */
public final class LemmaFilter extends TokenFilter
{
    /** Lemma lexicon for common-word forms. */
    private final LemmaLexicon lexicon;

    /** Optional set of proper names protected from common-word lemmatization. */
    private final CharArraySet propn;

    /** Reusable probe for lowercase dictionary lookup. */
    private final TermProbe probe = new TermProbe();

    /** Current surface token. */
    private final CharTermAttribute termAtt = addAttribute(CharTermAttribute.class);

    /** Shared token recognition flags. */
    private final FlagsAttribute flagsAtt = addAttribute(FlagsAttribute.class);

    /** Keyword marker used to suppress lemmatization. */
    private final KeywordAttribute keywordAtt = addAttribute(KeywordAttribute.class);

    /** Current POS supplied by upstream analysis. */
    private final PosAttribute posAtt = addAttribute(PosAttribute.class);

    /** Statistical POS score, cleared when the model label is corrected. */
    private final ProbAttribute probAtt = addAttribute(ProbAttribute.class);

    /** Token type identifies already canonical multiword expressions. */
    private final TypeAttribute typeAtt = addAttribute(TypeAttribute.class);

    /** Sparse output lemma channel. */
    private final LemmaAttribute lemmaAtt = addAttribute(LemmaAttribute.class);

    /** Whether the next lexical token is sentence-initial. */
    private boolean sentenceStart = true;

    /**
     * Creates a lemmatization side-channel filter without a proper-name set.
     *
     * @param input input token stream
     * @param lexicon lemma lexicon used to resolve forms and lemmas
     * @throws NullPointerException if {@code input} or {@code lexicon} is null
     */
    public LemmaFilter(final TokenStream input, final LemmaLexicon lexicon)
    {
        this(input, lexicon, null);
    }

    /**
     * Creates a lemmatization side-channel filter.
     *
     * @param input input token stream
     * @param lexicon lemma lexicon used to resolve common-word forms and lemmas
     * @param propn optional set of protected proper-name surface forms
     * @throws NullPointerException if {@code input} or {@code lexicon} is null
     */
    public LemmaFilter(
        final TokenStream input,
        final LemmaLexicon lexicon,
        final CharArraySet propn
    ) {
        super(Objects.requireNonNull(input, "input"));
        this.lexicon = Objects.requireNonNull(lexicon, "lexicon");
        this.propn = propn;
    }

    /**
     * Advances the stream by one token, resolves a distinct or case-normalized
     * lemma when possible, and marks established lexical recognition.
     *
     * @return {@code true} if a token is available; {@code false} at end of stream
     * @throws IOException if the input stream throws while advancing
     */
    @Override
    public boolean incrementToken() throws IOException
    {
        lemmaAtt.setEmpty();
        if (!input.incrementToken()) return false;

        final Upos pos = Upos.get(posAtt.getPos());
        if (pos == null) {
            throw new IllegalStateException("Invalid upstream POS: " + posAtt.getPos());
        }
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

        if (atSentenceStart && pos == Upos.PROPN
                && candidate == NumberFilter.Candidate.NONE && recoverInitialPropn()) {
            return true;
        }

        final int termId = lexicalOrd(pos, atSentenceStart);
        if (termId < 0) {
            recognizeSurface();
            return true;
        }
        recognize();
        final int lemmaId = lookup(termId, pos, candidate == NumberFilter.Candidate.NONE);
        if (lemmaId >= 0 && lemmaId != termId) copyLemma(lemmaId);
        return true;
    }

    /**
     * Resets sentence-position state for a reused token stream.
     *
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
     * Copies one interned lexicon entry to the lemma output attribute.
     *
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
     * Resolves the surface ordinal for ordinary lemmatization. Proper-name
     * predictions, acronyms and known sentence-internal names bypass
     * lemmatization but do not thereby establish lexical recognition.
     * Capitalized common words are lowercased only after a successful lookup.
     *
     * @param pos upstream grammatical tag
     * @param atSentenceStart whether the token begins a sentence
     * @return form ordinal, or a negative value if lexical lookup is bypassed
     * or unsuccessful
     */
    private int lexicalOrd(final Upos pos, final boolean atSentenceStart)
    {
        if (pos.base() == Upos.PROPN) return -1;
        if (!Char.isUpperOrTitleCase(termAtt.charAt(0))) return lexicon.ord(termAtt);
        if (termAtt.length() > 1 && Char.isUpperCase(termAtt.charAt(1))) return -1;
        if (!atSentenceStart && propn != null && propn.contains(termAtt)) return -1;
        probe.copyFrom(termAtt).toLowerCase();
        final int ord = lexicon.ord(probe);
        if (ord >= 0) termAtt.setEmpty().append(probe);
        return ord;
    }

    /**
     * Looks up a lemma using the exact POS, its standard base and optionally
     * the POS-independent mapping.
     * @param termId interned surface form
     * @param pos upstream grammatical tag
     * @param fallback whether a POS-independent mapping may be used
     * @return lemma ordinal, or {@link LemmaLexicon#NO_LEMMA}
     */
    private int lookup(final int termId, final Upos pos, final boolean fallback)
    {
        final Upos base = pos.base();
        int lemmaId = NO_LEMMA;
        if (base != null) {
            lemmaId = lexicon.lemmaId(termId, pos.ordinal());
            if (lemmaId == NO_LEMMA && base != pos) {
                lemmaId = lexicon.lemmaId(termId, base.ordinal());
            }
        }
        if (lemmaId == NO_LEMMA && fallback) lemmaId = lexicon.lemmaId(termId);
        return lemmaId;
    }

    /**
     * Corrects an unprotected capital-initial proper-name prediction using the
     * complete common-word lexicon. No arbitrary POS-independent lemma is used
     * when several grammatical categories are attested.
     * @return true if the surface and POS have been corrected
     */
    private boolean recoverInitialPropn()
    {
        if (!Char.isUpperCase(termAtt.charAt(0))) return false;
        if (termAtt.length() > 1 && Char.isUpperCase(termAtt.charAt(1))) return false;
        if (propn != null && propn.contains(termAtt)) return false;
        probe.copyFrom(termAtt).toLowerCase();
        final int formId = lexicon.ord(probe);
        final int posId = lexicon.uniquePos(formId);
        if (posId == LemmaLexicon.ANY_POS) return false;
        if (posId == AMBIGUOUS_POS) {
            termAtt.setEmpty().append(probe);
            posAtt.setPos(Upos.TOKEN.ordinal());
            probAtt.setProb(0.0);
            recognize();
            return true;
        }
        final Upos lexicalPos = Upos.get(posId);
        if (lexicalPos == null || lexicalPos.base() == null || lexicalPos.base() == Upos.PROPN) {
            return false;
        }
        final int lemmaId = lexicon.lemmaId(formId, posId);
        if (lemmaId < 0) return false;
        termAtt.setEmpty().append(probe);
        posAtt.setPos(posId);
        probAtt.setProb(0.0);
        if (lemmaId != formId) copyLemma(lemmaId);
        recognize();
        return true;
    }

    /** Records recognition without overwriting flags from other components. */
    private void recognize()
    {
        flagsAtt.setFlags(flagsAtt.getFlags() | RECOGNIZED);
    }

    /**
     * Checks dictionary recognition on a path that deliberately bypasses
     * lemmatization. Does not change the surface or the lemma.
     */
    private void recognizeSurface()
    {
        if (knownComponent(termAtt.buffer(), 0, termAtt.length()) || knownCompound()) {
            recognize();
        }
    }

    /**
     * Tests whether every component of a hyphenated surface form is attested.
     * Empty components are rejected. The token and its lemma are not changed.
     *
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
     * Checks a component in the common-word and proper-name dictionaries,
     * trying lowercase for capitalized forms when exact lookup fails.
     *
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
     *
     * @param posId POS code
     * @return {@code true} for sentence, paragraph, section, or structural boundaries
     */
    private static boolean isSentenceBoundary(final int posId)
    {
        return posId == Upos.PUNCTsent.ordinal()
            || posId == Upos.PUNCTpara.ordinal()
            || posId == Upos.PUNCTsection.ordinal()
            || posId == Upos.PUNCTstruct.ordinal();
    }
}

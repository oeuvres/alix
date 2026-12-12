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

import static com.github.oeuvres.alix.common.Upos.PUNCTpara;
import static com.github.oeuvres.alix.common.Upos.PUNCTsection;
import static com.github.oeuvres.alix.common.Upos.PUNCTsent;
import static com.github.oeuvres.alix.common.Upos.PUNCTstruct;
import static com.github.oeuvres.alix.common.Upos.PUNCT;
import static com.github.oeuvres.alix.common.Upos.PROPN;
import static com.github.oeuvres.alix.common.Upos.TOKEN;
import static com.github.oeuvres.alix.common.Upos.XML;
import static com.github.oeuvres.alix.lucene.analysis.tokenattributes.TokenFlags.RECOGNIZED;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.FlagsAttribute;
import org.apache.lucene.analysis.tokenattributes.KeywordAttribute;
import org.apache.lucene.util.AttributeSource;

import com.github.oeuvres.alix.common.Upos;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.LemmaAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.ProbAttribute;
import com.github.oeuvres.alix.util.LemmaLexicon;

import opennlp.tools.util.Sequence;

/**
 * Completes unassigned POS annotations in sentence-sized chunks.
 * Existing grammatical tags constrain decoding without being overwritten.
 * Sentence-initial capitalized common words are lowercased for model input
 * only, except protected proper names. A unique lexical POS constrains
 * decoding; ambiguous forms and protected names remain unconstrained.
 * Sentence starts are supplied by upstream sentence-boundary events.
 * Unprotected capitalized grammatical words with a unique POS, and words
 * explicitly authorized by a reviewed common-case lexicon, receive the same
 * treatment inside a sentence. Acronyms, single letters, keywords and
 * upstream annotations are not subjected to this lexical preparation.
 * Terms, lemmas, offsets and positions are unchanged. A failed decode leaves
 * the upstream annotations intact.
 */
public class PosTaggingFilter extends TokenFilter
{
    /** Maximum number of Lucene tokens buffered in one tagging chunk. */
    public static final int SENTMAX = 300;

    private final PosAttribute posAtt = addAttribute(PosAttribute.class);
    private TokenStateQueue queue;
    private final int[] queueToTagIndex = new int[SENTMAX];
    private boolean sentenceStart = true;
    private final PosTagger tagger;
    private final LemmaLexicon lexicon;
    private final CharArraySet propn;
    private final CharArraySet commonCase;

    /**
     * Creates a POS filter without lexical input preparation.
     * @param input upstream token stream
     * @param tagger shared POS decoder
     */
    public PosTaggingFilter(final TokenStream input, final PosTagger tagger)
    {
        this(input, tagger, null, null);
    }

    /**
     * Creates a POS filter with optional lexical input preparation.
     * @param input upstream token stream
     * @param tagger shared POS decoder
     * @param lexicon common-word lemma lexicon, or null to disable preparation
     * @param propn proper-name set, or null if unavailable
     * @throws NullPointerException if tagger is null
     */
    public PosTaggingFilter(final TokenStream input, final PosTagger tagger,
        final LemmaLexicon lexicon, final CharArraySet propn)
    {
        this(input, tagger, lexicon, propn, null);
    }

    /**
     * Creates a POS filter with optional reviewed common-word capitalization rules.
     * @param input upstream token stream
     * @param tagger shared POS decoder
     * @param lexicon common-word lemma lexicon, or null to disable preparation
     * @param propn proper-name set, or null if unavailable
     * @param commonCase capitalized common forms eligible for sentence-internal
     *        preparation, or null for the original policy
     * @throws NullPointerException if tagger is null
     */
    public PosTaggingFilter(final TokenStream input, final PosTagger tagger,
        final LemmaLexicon lexicon, final CharArraySet propn, final CharArraySet commonCase)
    {
        super(input);
        this.tagger = Objects.requireNonNull(tagger, "tagger");
        this.lexicon = lexicon;
        this.propn = propn;
        this.commonCase = commonCase;
        addAttribute(CharTermAttribute.class);
        addAttribute(FlagsAttribute.class);
        addAttribute(LemmaAttribute.class);
        addAttribute(KeywordAttribute.class);
        addAttribute(ProbAttribute.class);
    }

    /**
     * Emits the next buffered and POS-tagged token.
     * @return true when a token is emitted, false at end of stream
     * @throws IOException if the upstream token stream cannot be read
     */
    @Override
    public final boolean incrementToken() throws IOException
    {
        ensureQueue();
        if (!queue.isEmpty()) {
            clearAttributes();
            queue.removeFirst(this);
            return true;
        }
        fillQueue();
        if (queue.isEmpty()) return false;
        tagBufferedQueue();
        clearAttributes();
        queue.removeFirst(this);
        return true;
    }

    /**
     * Resets the filter for another input stream.
     * @throws IOException if the upstream stream cannot be reset
     */
    @Override
    public void reset() throws IOException
    {
        super.reset();
        ensureQueue();
        queue.clear();
        sentenceStart = true;
    }

    /** Creates the token-state queue on first use. */
    private void ensureQueue()
    {
        if (queue == null) queue = new TokenStateQueue(SENTMAX, this);
    }

    /**
     * Buffers tokens up to a boundary, the chunk limit, or end of input.
     * @throws IOException if the upstream token stream cannot be read
     */
    private void fillQueue() throws IOException
    {
        while (queue.size() < SENTMAX) {
            clearAttributes();
            if (!input.incrementToken()) return;
            queue.addLast(this);
            if (isSentenceBoundary(posAtt.getPos())) return;
        }
    }

    /**
     * Identifies POS categories establishing deterministic recognition.
     * @param tag upstream category
     * @return true for an authoritative structural or specialized category
     */
    private static boolean isRecognizedCategory(final Upos tag)
    {
        final Upos base = tag.base();
        return tag == XML || base == Upos.PUNCT || base == Upos.SYM
            || base == Upos.NUM || tag == Upos.ADJord || tag == Upos.NOUNage
            || tag == Upos.NOUNqty || tag == Upos.NOUNtaxon;
    }

    /**
     * Tests whether a tag ends a sentence-sized tagging unit.
     * @param pos upstream POS code
     * @return true for a structural or sentence boundary
     */
    private static boolean isSentenceBoundary(final int pos)
    {
        return pos == PUNCTsection.ordinal() || pos == PUNCTpara.ordinal()
            || pos == PUNCTsent.ordinal() || pos == PUNCTstruct.ordinal();
    }

    /**
     * Identifies grammatical categories eligible for sentence-internal preparation.
     * @param pos unique lexical base POS, possibly null
     * @return true for the selected grammatical categories
     */
    private static boolean isGrammatical(final Upos pos)
    {
        return pos == Upos.ADP || pos == Upos.AUX || pos == Upos.CCONJ
            || pos == Upos.DET || pos == Upos.INTJ || pos == Upos.PART
            || pos == Upos.PRON || pos == Upos.SCONJ || pos == Upos.ADV;
    }

    /**
     * Prepares one unassigned capitalized word without modifying its token state.
     * Protected proper names retain their spelling and remain unconstrained.
     * Reviewed common-case forms may be prepared inside sentences, provided
     * lowercase POS evidence exists. Other words with a unique lexical POS
     * may constrain decoding under the existing policy.
     * @param word model input word
     * @param atSentenceStart true at a sentence start
     * @param forcedTags parallel model constraints
     * @param index model token index
     * @return prepared model input word
     */
    private String prepareWord(final String word, final boolean atSentenceStart,
        final String[] forcedTags, final int index)
    {
        if (lexicon == null || word.length() < 2
                || !(Character.isUpperCase(word.charAt(0)) || Character.isTitleCase(word.charAt(0)))
                || Character.isUpperCase(word.charAt(1))) return word;
        if (propn != null && propn.contains(word)) return word;
        final String lower = word.toLowerCase(Locale.ROOT);
        final int posId = lexicon.uniquePos(lexicon.ord(lower));
        if (posId == LemmaLexicon.ANY_POS) return word;
        final Upos lexical = posId > 0 ? Upos.get(posId) : null;
        final Upos base = lexical == null ? null : lexical.base();
        if (base == PROPN) return word;
        final boolean reviewed = commonCase != null && commonCase.contains(word);
        if (!atSentenceStart && !isGrammatical(base) && !reviewed) return word;
        // Explicit case-sensitive name mappings also take precedence over new rules.
        if (reviewed && lexicon.lemmaId(lexicon.ord(word), PROPN.ordinal()) >= 0) return word;
        if (base != null && base != Upos.X && base != Upos.PUNCT
                && base != Upos.SYM) forcedTags[index] = base.name();
        return lower;
    }

    /**
     * Decodes the buffered tokens with upstream and lexical constraints, then
     * writes model predictions only to unassigned tokens.
     */
    private void tagBufferedQueue()
    {
        final int n = queue.size();
        final String[] sentence = new String[n];
        final String[] forcedTags = new String[n];
        Arrays.fill(queueToTagIndex, 0, n, -1);
        int count = 0;
        boolean unresolved = false;
        for (int i = 0; i < n; i++) {
            final AttributeSource slot = queue.get(i);
            final Upos tag = Upos.get(slot.getAttribute(PosAttribute.class).getPos());
            if (tag == null) {
                throw new IllegalStateException("Invalid upstream POS: "
                    + slot.getAttribute(PosAttribute.class).getPos());
            }
            if (isRecognizedCategory(tag)) {
                final FlagsAttribute flags = slot.getAttribute(FlagsAttribute.class);
                flags.setFlags(flags.getFlags() | RECOGNIZED);
            }
            final Upos base = tag.base();
            if (base != null || tag == XML) slot.getAttribute(ProbAttribute.class).setProb(1.0);
            if (tag == XML) continue;
            if (isSentenceBoundary(tag.ordinal())) {
                sentence[count] = ".";
                forcedTags[count++] = PUNCT.name();
                sentenceStart = true;
                continue;
            }
            final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
            if (term.length() == 0) continue;
            final LemmaAttribute lemma = slot.getAttribute(LemmaAttribute.class);
            final boolean keyword = slot.getAttribute(KeywordAttribute.class).isKeyword();
            String word = keyword && lemma.length() != 0 ? lemma.value() : term.toString();
            forcedTags[count] = base == null ? null : base.name();
            if (base != PUNCT) {
                if (tag == TOKEN && !keyword) {
                    word = prepareWord(word, sentenceStart, forcedTags, count);
                }
                sentenceStart = false;
            }
            if (tag == TOKEN) {
                queueToTagIndex[i] = count;
                unresolved = true;
            }
            sentence[count++] = word;
        }
        if (!unresolved) return;
        final String[] words = count == n ? sentence : Arrays.copyOf(sentence, count);
        final String[] constraints = count == n ? forcedTags : Arrays.copyOf(forcedTags, count);
        final Sequence sequence = tagger.tag(words, constraints);
        if (sequence == null) return;
        final List<String> tags = sequence.getOutcomes();
        final double[] probabilities = sequence.getProbs();
        if (tags.size() != count || probabilities.length != count) return;
        for (int i = 0; i < count; i++) {
            if (constraints[i] != null && !constraints[i].equals(tags.get(i))) return;
        }
        for (int i = 0; i < n; i++) {
            final int index = queueToTagIndex[i];
            if (index < 0) continue;
            final Upos predicted = Upos.get(tags.get(index));
            if (predicted == null || predicted.base() == null) continue;
            final AttributeSource slot = queue.get(i);
            slot.getAttribute(PosAttribute.class).setPos(predicted.ordinal());
            slot.getAttribute(ProbAttribute.class).setProb(probabilities[index]);
        }
    }
}

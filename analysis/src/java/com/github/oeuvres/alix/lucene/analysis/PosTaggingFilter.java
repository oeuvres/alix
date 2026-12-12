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
 * Capitalized words are prepared from the complete lemma lexicon, independent
 * of sentence position. Exact-case lexical evidence and protected names
 * take precedence over lowercase evidence. A unique grammatical reading
 * constrains decoding. Open-class lowercase matches are evidence for model
 * input preparation, not proof against an unknown proper-name reading.
 * All-uppercase spellings are prepared only if a grammatical reading exists
 * and there is no explicit uppercase protection.
 * Keywords and upstream annotations are not subjected to this preparation.
 * Sentence boundaries are supplied by upstream events.
 * Terms, lemmas, offsets and positions are unchanged. A failed decode leaves
 * the upstream annotations intact.
 */
public class PosTaggingFilter extends TokenFilter
{
    /** Maximum number of Lucene tokens buffered in one tagging chunk. */
    public static final int SENTMAX = 300;

    /** Standard POS categories stored by the French lemma lexicon. */
    private static final Upos[] STANDARD_POS = Arrays.stream(Upos.values())
        .filter(tag -> tag.base() == tag).toArray(Upos[]::new);

    private final PosAttribute posAtt = addAttribute(PosAttribute.class);
    private TokenStateQueue queue;
    private final int[] queueToTagIndex = new int[SENTMAX];
    private final PosTagger tagger;
    private final LemmaLexicon lexicon;
    private final CharArraySet propn;
    private final CharArraySet ucwords;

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
     * Creates a POS filter with optional protected-uppercase forms.
     * @param input upstream token stream
     * @param tagger shared POS decoder
     * @param lexicon common-word lemma lexicon, or null to disable preparation
     * @param propn proper-name set, or null if unavailable
     * @param ucwords explicit uppercase exceptions, or null if unavailable
     * @throws NullPointerException if tagger is null
     */
    public PosTaggingFilter(final TokenStream input, final PosTagger tagger,
        final LemmaLexicon lexicon, final CharArraySet propn, final CharArraySet ucwords)
    {
        super(input);
        this.tagger = Objects.requireNonNull(tagger, "tagger");
        this.lexicon = lexicon;
        this.propn = propn;
        this.ucwords = ucwords;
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
     * Identifies grammatical categories eligible for uppercase preparation.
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
     * Tests for a POS-specific common lexical reading of an ambiguous form.
     * @param formId interned lowercase form
     * @return true if at least one ordinary lexical POS is attested
     */
    private boolean hasCommon(final int formId)
    {
        for (final Upos tag : STANDARD_POS) {
            if (isCommon(tag) && lexicon.lemmaId(formId, tag.ordinal()) >= 0) return true;
        }
        return false;
    }

    /**
     * Tests whether a lexical form has a grammatical reading.
     * The lemma lexicon stores standard UPOS tags.
     * @param formId interned lowercase form
     * @param unique unique lexical POS, or null for an ambiguous form
     * @return true if at least one attested reading is grammatical
     */
    private boolean hasGrammatical(final int formId, final Upos unique)
    {
        if (unique != null) return isGrammatical(unique);
        for (final Upos tag : STANDARD_POS) {
            if (isGrammatical(tag) && lexicon.lemmaId(formId, tag.ordinal()) >= 0) return true;
        }
        return false;
    }

    /**
     * Tests whether a standard POS can establish a common lexical reading.
     * @param pos lexical standard POS
     * @return true for a common-word grammatical category
     */
    private static boolean isCommon(final Upos pos)
    {
        return pos != null && pos != PROPN && pos != Upos.X
            && pos != PUNCT && pos != Upos.SYM;
    }

    /**
     * Prepares one unassigned capitalized word using the full lemma lexicon.
     * Protected names and uppercase exceptions are never forced. An exact
     * POS-specific capitalized entry takes precedence over lowercase lookup.
     * @param word model input word
     * @param forcedTags parallel model constraints
     * @param index model token index
     * @return prepared model input word
     */
    private String prepareWord(final String word, final String[] forcedTags, final int index)
    {
        if (lexicon == null || word.length() < 2
                || !(Character.isUpperCase(word.charAt(0)) || Character.isTitleCase(word.charAt(0)))) {
            return word;
        }
        if ((propn != null && propn.contains(word)) || (ucwords != null && ucwords.contains(word))) return word;

        final int exact = lexicon.ord(word);
        final int exactPos = lexicon.uniquePos(exact);
        if (lexicon.lemmaId(exact, PROPN.ordinal()) >= 0) return word;
        if (exactPos != LemmaLexicon.ANY_POS) {
            final Upos tag = exactPos > 0 ? Upos.get(exactPos) : null;
            if (tag != null && isCommon(tag.base())) forcedTags[index] = tag.base().name();
            return word;
        }

        final String lower = word.toLowerCase(Locale.ROOT);
        final int formId = lexicon.ord(lower);
        final int posId = lexicon.uniquePos(formId);
        if (posId == LemmaLexicon.ANY_POS || lexicon.lemmaId(formId, PROPN.ordinal()) >= 0) return word;
        final Upos lexical = posId > 0 ? Upos.get(posId) : null;
        final Upos base = lexical == null ? null : lexical.base();
        if (base != null && !isCommon(base)) return word;
        if (base == null && !hasCommon(formId)) return word;
        if (word.codePoints().noneMatch(Character::isLowerCase)
                && !hasGrammatical(formId, base)) return word;
        // A lowercase common noun/verb/adjective may be a genuine capitalized surname.
        // Leave the contextual decoder free to select PROPN for those homographs.
        if (isGrammatical(base)) forcedTags[index] = base.name();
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
                continue;
            }
            final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
            if (term.length() == 0) continue;
            final LemmaAttribute lemma = slot.getAttribute(LemmaAttribute.class);
            final boolean keyword = slot.getAttribute(KeywordAttribute.class).isKeyword();
            String word = keyword && lemma.length() != 0 ? lemma.value() : term.toString();
            forcedTags[count] = base == null ? null : base.name();
            if (tag == TOKEN && !keyword) {
                word = prepareWord(word, forcedTags, count);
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

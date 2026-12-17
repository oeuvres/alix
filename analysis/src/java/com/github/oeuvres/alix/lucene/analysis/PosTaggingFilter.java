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
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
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
 * Lowercase model input is limited to sentence starts; grammatical constraints
 * may also use lowercase lexical evidence inside sentences.
 * Exact-case lexical evidence and protected names take precedence. Internal
 * capitalization remains visible to the model, even for unknown proper names.
 * Attested grammatical readings constrain decoding, including ambiguous readings.
 * Unresolved listed dotted abbreviations and personal initials retain
 * their spelling and remain unassigned (TOKEN). They may participate in model
 * context but no predicted POS is written back for them.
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
    private final CharArraySet gramwords;
    private final CharArraySet brevidots;
    /** Sentence position persists across size-limited tagging chunks. */
    private boolean sentenceStart = true;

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
        this(input, tagger, lexicon, propn, ucwords, null);
    }

    /**
     * Creates a POS filter with shared lexical and grammatical resources.
     * @param input upstream token stream
     * @param tagger shared decoder
     * @param lexicon common-word lemma lexicon
     * @param propn protected proper names
     * @param ucwords protected uppercase forms
     * @param gramwords grammatical-word set, or null for lexical evidence alone
     */
    public PosTaggingFilter(final TokenStream input, final PosTagger tagger,
        final LemmaLexicon lexicon, final CharArraySet propn, final CharArraySet ucwords,
        final CharArraySet gramwords)
    {
        this(input, tagger, lexicon, propn, ucwords, gramwords, null);
    }

    /**
     * Creates a POS filter with lexical resources and known dotted abbreviations.
     * @param input upstream token stream
     * @param tagger shared decoder
     * @param lexicon common-word lemma lexicon
     * @param propn protected proper names
     * @param ucwords protected uppercase forms
     * @param gramwords grammatical-word set
     * @param brevidots lexical abbreviations with their final dot
     */
    public PosTaggingFilter(final TokenStream input, final PosTagger tagger,
        final LemmaLexicon lexicon, final CharArraySet propn, final CharArraySet ucwords,
        final CharArraySet gramwords, final CharArraySet brevidots)
    {
        super(input);
        this.tagger = Objects.requireNonNull(tagger, "tagger");
        this.lexicon = lexicon;
        this.propn = propn;
        this.ucwords = ucwords;
        this.gramwords = gramwords;
        this.brevidots = brevidots;
        addAttribute(CharTermAttribute.class);
        addAttribute(FlagsAttribute.class);
        addAttribute(LemmaAttribute.class);
        addAttribute(KeywordAttribute.class);
        addAttribute(ProbAttribute.class);
        addAttribute(OffsetAttribute.class);
        addAttribute(PositionIncrementAttribute.class);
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
     * Identifies grammatical categories eligible for uppercase preparation.
     * @param pos unique lexical base POS, possibly null
     * @return true for the selected grammatical categories
     */
    private static boolean isGrammatical(final Upos pos)
    {
        return pos != null && ((pos.isClosedClass() && pos != Upos.NUM)
            || pos == Upos.ADV || pos == Upos.INTJ);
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
     * Returns attested POS constraints for a grammatical candidate. A lexical
     * homograph outside the grammatical resource is constrained only when all
     * its attested readings are grammatical. No first-reading preference is used.
     * @param formId interned lexical form
     * @param word lookup spelling
     * @return admissible labels, or null for unrestricted decoding
     */
    private String[] grammaticalTags(final int formId, final String word)
    {
        if (formId < 0 || lexicon.lemmaId(formId, PROPN.ordinal()) >= 0) return null;
        final int unique = lexicon.uniquePos(formId);
        if (unique > 0) {
            final Upos tag = Upos.get(unique);
            return tag != null && isGrammatical(tag.base()) ? new String[] {tag.base().name()} : null;
        }
        if (unique != LemmaLexicon.AMBIGUOUS_POS) return null;
        final String[] labels = new String[STANDARD_POS.length];
        int count = 0;
        boolean grammatical = false;
        boolean other = false;
        for (final Upos tag : STANDARD_POS) {
            if (lexicon.lemmaId(formId, tag.ordinal()) < 0) continue;
            if (!isCommon(tag)) return null;
            labels[count++] = tag.name();
            if (isGrammatical(tag)) grammatical = true;
            else other = true;
        }
        if (!grammatical || (other && (gramwords == null || !gramwords.contains(word)))) return null;
        return Arrays.copyOf(labels, count);
    }

    /**
     * Protects a possible capitalized particle between adjacent name-shaped
     * words. A conjunction or a verb is not a name particle.
     * @param labels admissible lexical POS
     * @param index token queue position
     * @return true for a possible personal-name particle
     */
    private boolean nameParticle(final String[] labels, final int index)
    {
        if (labels == null || !titlecaseAt(index) || !titlecaseAt(index + 1)) return false;
        boolean particle = false;
        for (final String label : labels) {
            if (label.equals(Upos.ADP.name()) || label.equals(Upos.DET.name())) particle = true;
            else if (!label.equals(Upos.PRON.name())) return false;
        }
        if (!particle || !titlecaseAt(index - 1)) return false;
        final AttributeSource previous = queue.get(index - 1);
        final Upos tag = Upos.get(previous.getAttribute(PosAttribute.class).getPos());
        if (tag != null && tag.base() == PROPN) return true;
        final CharTermAttribute term = previous.getAttribute(CharTermAttribute.class);
        if (propn != null && propn.contains(term)) return true;
        // An unknown title-case forename is evidence, not an automatic name tag.
        final String lower = term.toString().toLowerCase(Locale.ROOT);
        return lexicon.uniquePos(lexicon.ord(lower)) == LemmaLexicon.ANY_POS;
    }

    /**
     * Tests an immediately adjacent token for an ordinary title-case spelling.
     * Boundaries, symbols, and uppercase labels cannot provide name context.
     * @param index queue position
     * @return true for a capital-initial lexical token with a lowercase continuation
     */
    private boolean titlecaseAt(final int index)
    {
        if (index < 0 || index >= queue.size()) return false;
        final AttributeSource slot = queue.get(index);
        final Upos tag = Upos.get(slot.getAttribute(PosAttribute.class).getPos());
        if (tag != TOKEN && (tag == null || tag.base() != PROPN)) return false;
        final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
        return term.length() > 1 && Character.isUpperCase(term.charAt(0))
            && Character.isLowerCase(term.charAt(1));
    }

    /**
     * Tests whether a standard POS can establish a common lexical reading.
     * @param pos lexical standard POS
     * @return true for a common-word grammatical category
     */
    private static boolean isCommon(final Upos pos)
    {
        return pos != null && pos != PROPN && (pos.isOpenClass() || pos.isClosedClass());
    }

    /**
     * Prepares lexical model input without altering the surface token.
     * @param word model input word
     * @param allowedTags parallel admissible POS constraints
     * @param index model token index
     * @param queueIndex original buffered token index
     * @param atSentenceStart whether the token begins a sentence
     * @return prepared model input
     */
    private String prepareWord(final String word, final String[][] allowedTags,
        final int index, final int queueIndex, final boolean atSentenceStart)
    {
        if (lexicon == null || word.isEmpty()) return word;
        final boolean capitalized = Character.isUpperCase(word.charAt(0))
            || Character.isTitleCase(word.charAt(0));
        if ((capitalized && propn != null && propn.contains(word))
                || (ucwords != null && ucwords.contains(word))) return word;
        final int exact = lexicon.ord(word);
        if (lexicon.lemmaId(exact, PROPN.ordinal()) >= 0) return word;
        if (!capitalized) {
            allowedTags[index] = grammaticalTags(exact, word);
            return word;
        }
        if (lexicon.uniquePos(exact) != LemmaLexicon.ANY_POS) {
            allowedTags[index] = grammaticalTags(exact, word);
            if (nameParticle(allowedTags[index], queueIndex)) allowedTags[index] = null;
            return word;
        }
        final String lower = word.toLowerCase(Locale.ROOT);
        final int formId = lexicon.ord(lower);
        final int posId = lexicon.uniquePos(formId);
        if (posId == LemmaLexicon.ANY_POS || lexicon.lemmaId(formId, PROPN.ordinal()) >= 0) return word;
        allowedTags[index] = grammaticalTags(formId, lower);
        if (allowedTags[index] != null) {
            if (nameParticle(allowedTags[index], queueIndex)) {
                allowedTags[index] = null;
                return word;
            }
            // Constrain POS without hiding internal capitalization from the model.
            return atSentenceStart ? lower : word;
        }
        if (!atSentenceStart) return word;
        // Preserve the established case policy for open-class homographs.
        final Upos lexical = posId > 0 ? Upos.get(posId) : null;
        final Upos base = lexical == null ? null : lexical.base();
        if (base != null && !isCommon(base)) return word;
        if (base == null && !hasCommon(formId)) return word;
        return lower;
    }

    /**
     * Recognizes a listed abbreviation with its dot either attached or separated
     * by inline markup. The latter case preserves both original token spans and
     * the upstream sentence-boundary event; no dot is fabricated or consumed.
     * @param term original surface token
     * @param index buffered token index
     * @return true for a listed dotted abbreviation
     */
    private boolean isAbbreviation(final CharTermAttribute term, final int index)
    {
        if (brevidots == null || term.length() == 0) return false;
        final int length = term.length();
        if (term.charAt(length - 1) == '.') return brevidots.contains(term.buffer(), 0, length);
        if (index + 1 >= queue.size()) return false;
        final AttributeSource current = queue.get(index);
        final AttributeSource next = queue.get(index + 1);
        final CharTermAttribute dot = next.getAttribute(CharTermAttribute.class);
        final Upos pos = Upos.get(next.getAttribute(PosAttribute.class).getPos());
        return dot.length() == 1 && dot.charAt(0) == '.' && pos != null && pos.base() == PUNCT
            && next.getAttribute(PositionIncrementAttribute.class).getPositionIncrement() == 1
            && next.getAttribute(OffsetAttribute.class).startOffset()
                > current.getAttribute(OffsetAttribute.class).endOffset()
            && brevidots.contains(term.toString() + ".");
    }

    /**
     * Recognizes single uppercase Latin initials and dotted or hyphenated
     * initial chains. An attached dot is mandatory after each letter; existing
     * acronym lemmas and protected uppercase entries are handled by the caller.
     * @param term surface spelling
     * @return true for an initial-shaped token such as J., J.P. or J.-C.
     */
    private static boolean isInitial(final CharSequence term)
    {
        final int length = term.length();
        if (length < 2 || term.charAt(length - 1) != '.') return false;
        int i = 0;
        while (i < length) {
            final int cp = Character.codePointAt(term, i);
            if (!Character.isUpperCase(cp) || Character.UnicodeScript.of(cp) != Character.UnicodeScript.LATIN) return false;
            i += Character.charCount(cp);
            while (i < length) {
                final int mark = Character.codePointAt(term, i);
                final int type = Character.getType(mark);
                if (type != Character.NON_SPACING_MARK && type != Character.COMBINING_SPACING_MARK) break;
                i += Character.charCount(mark);
            }
            if (i >= length || term.charAt(i++) != '.') return false;
            if (i == length) return true;
            if ("-‐‑".indexOf(term.charAt(i)) >= 0 && ++i == length) return false;
        }
        return false;
    }

    /**
     * Decodes the buffered tokens with upstream and lexical constraints, then
     * writes model predictions only to unassigned tokens.
     */
    private void tagBufferedQueue()
    {
        final int n = queue.size();
        final String[] sentence = new String[n];
        final String[][] allowedTags = new String[n][];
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
                sentenceStart = true;
                sentence[count] = ".";
                allowedTags[count++] = new String[] {PUNCT.name()};
                continue;
            }
            final CharTermAttribute term = slot.getAttribute(CharTermAttribute.class);
            if (term.length() == 0) continue;
            final boolean atSentenceStart = sentenceStart;
            if (base != PUNCT) sentenceStart = false;
            final LemmaAttribute lemma = slot.getAttribute(LemmaAttribute.class);
            final KeywordAttribute keywordAtt = slot.getAttribute(KeywordAttribute.class);
            final boolean neutral = tag == TOKEN && lemma.length() == 0
                && (isAbbreviation(term, i) || ((ucwords == null || !ucwords.contains(term)) && isInitial(term)));
            if (neutral) keywordAtt.setKeyword(true);
            final boolean keyword = keywordAtt.isKeyword();
            String word = keyword && lemma.length() != 0 ? lemma.value() : term.toString();
            allowedTags[count] = base == null ? null : new String[] {base.name()};
            if (tag == TOKEN && !keyword && (lemma.length() == 0
                    || NumberFilter.numericCandidate(lemma) != null)) {
                word = prepareWord(word, allowedTags, count, i, atSentenceStart);
            }
            if (tag == TOKEN && !neutral) {
                queueToTagIndex[i] = count;
                unresolved = true;
            }
            sentence[count++] = word;
        }
        if (!unresolved) return;
        final String[] words = count == n ? sentence : Arrays.copyOf(sentence, count);
        final String[][] constraints = count == n ? allowedTags : Arrays.copyOf(allowedTags, count);
        final Sequence sequence = tagger.tagAllowed(words, constraints);
        if (sequence == null) return;
        final List<String> tags = sequence.getOutcomes();
        final double[] probabilities = sequence.getProbs();
        if (tags.size() != count || probabilities.length != count) return;
        for (int i = 0; i < count; i++) {
            if (constraints[i] != null && !Arrays.asList(constraints[i]).contains(tags.get(i))) return;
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

package com.github.oeuvres.alix.lucene.analysis;

import static com.github.oeuvres.alix.common.Upos.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.junit.jupiter.api.Test;

import com.github.oeuvres.alix.common.Upos;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.ProbAttribute;
import com.github.oeuvres.alix.lucene.analysis.util.LexiconHelper;
import com.github.oeuvres.alix.util.LemmaLexicon;

import opennlp.tools.postag.POSModel;
import opennlp.tools.util.Sequence;

/** Regression tests for capitalization and sentence-initial lexical constraints. */
public class PosTaggingFilterCapitalizationTest
{
    private static final POSModel MODEL = LexiconHelper.loadPosModel(
        PosTaggingFilterCapitalizationTest.class,
        "/com/github/oeuvres/alix/fr/opennlp-fr-ud-gsd-pos-1.3-2.5.4.bin");

    /** Surface spelling and upstream POS. */
    private record Token(String form, Upos pos) {}

    /** Observed spelling, decoded POS and model probability. */
    private record Tagged(String form, Upos pos, double probability) {}

    /** Upstream fixture with explicit sentence boundaries. */
    private static final class Fixture extends TokenStream
    {
        private final Token[] tokens;
        private final CharTermAttribute term = addAttribute(CharTermAttribute.class);
        private final PosAttribute pos = addAttribute(PosAttribute.class);
        private int index;

        /**
         * Creates a repeatable stream.
         * @param tokens tokens to emit
         */
        Fixture(final Token[] tokens)
        {
            this.tokens = tokens;
        }

        /**
         * Emits the next fixture token.
         * @return true if a token is available
         */
        @Override
        public boolean incrementToken()
        {
            if (index == tokens.length) return false;
            clearAttributes();
            final Token token = tokens[index++];
            term.append(token.form());
            pos.setPos(token.pos().ordinal());
            return true;
        }

        /**
         * Restarts the fixture.
         * @throws IOException if resetting fails
         */
        @Override
        public void reset() throws IOException
        {
            super.reset();
            index = 0;
        }
    }

    /**
     * Verifies that a new size-limited chunk is not a new sentence, while a
     * structural boundary really does enable the initial-verb constraint.
     * @throws IOException if the token stream fails
     */
    @Test
    public void chunkBoundary() throws IOException
    {
        final PosTagger tagger = new PosTagger(MODEL);
        final LemmaLexicon lexicon = lexicon();
        final Token[] tokens = new Token[PosTaggingFilter.SENTMAX + 12];
        Arrays.fill(tokens, 0, PosTaggingFilter.SENTMAX, new Token("mot", NOUN));
        final Token[] suffix = {
            new Token("Dira", TOKEN), new Token("celui", TOKEN), new Token("qui", TOKEN),
            new Token("veut", TOKEN), new Token(".", PUNCTsent),
            new Token("<p>", XML), new Token("«", PUNCTclause),
            new Token("Dira", TOKEN), new Token("celui", TOKEN), new Token("qui", TOKEN),
            new Token("veut", TOKEN), new Token(".", PUNCTsent)
        };
        System.arraycopy(suffix, 0, tokens, PosTaggingFilter.SENTMAX, suffix.length);
        try (TokenStream stream = new PosTaggingFilter(new Fixture(tokens), tagger, lexicon, null)) {
            for (int pass = 0; pass < 2; pass++) {
                final List<Tagged> actual = read(stream);
                assertEquals(tokens.length, actual.size());
                assertDecoding(tagger, actual.get(PosTaggingFilter.SENTMAX),
                    new String[] {"Dira", "celui", "qui", "veut", "."},
                    new String[][] {null, null, null, null, {"PUNCT"}}, 0, null);
                assertDecoding(tagger, actual.get(PosTaggingFilter.SENTMAX + 7),
                    new String[] {"«", "Dira", "celui", "qui", "veut", "."},
                    new String[][] {{"PUNCT"}, {"VERB"}, null, null, null, {"PUNCT"}}, 1, VERB);
            }
        }
    }

    /**
     * Verifies capitalization is preserved even when a lexical constraint is applied,
     * and that ambiguous or protected words do not receive a new verbal constraint.
     * @throws IOException if the token stream fails
     */
    @Test
    public void lexicalConstraints() throws IOException
    {
        final PosTagger tagger = new PosTagger(MODEL);
        final LemmaLexicon lexicon = lexicon();
        assertSentence(tagger, lexicon, null, new String[] {"Or", "il", "se", "trouve", "que", "cela", "change", "."},
            new String[][] {null, null, null, null, null, null, null, {"PUNCT"}}, 0, CCONJ);
        assertSentence(tagger, lexicon, null, new String[] {"Notre", "or", "brille", "."},
            new String[][] {null, null, null, {"PUNCT"}}, 1, NOUN);
        assertSentence(tagger, lexicon, null, new String[] {"Laissons", "cela", "."},
            new String[][] {{"VERB"}, null, {"PUNCT"}}, 0, VERB);
        assertSentence(tagger, lexicon, null, new String[] {"Dira", "celui", "qui", "veut", "."},
            new String[][] {{"VERB"}, null, null, null, {"PUNCT"}}, 0, VERB);
        assertSentence(tagger, lexicon, null, new String[] {"Va", "à", "Paris", "."},
            new String[][] {{"VERB"}, null, null, {"PUNCT"}}, 0, VERB);
        assertSentence(tagger, lexicon, null, new String[] {"Avez", "vous", "compris", "."},
            new String[][] {{"AUX", "VERB"}, null, null, {"PUNCT"}}, 0, null);
        assertSentence(tagger, lexicon, null, new String[] {"Gardons", "espoir", "."},
            new String[][] {null, null, {"PUNCT"}}, 0, null);
        assertSentence(tagger, lexicon, new CharArraySet(List.of("Va"), true),
            new String[] {"Va", "à", "Paris", "."},
            new String[][] {null, null, null, {"PUNCT"}}, 0, null);
    }

    /**
     * Compares one filter prediction with direct decoding of the original spelling.
     * @param tagger shared decoder
     * @param actual filter prediction
     * @param words original model tokens
     * @param allowed expected constraints
     * @param index token index
     * @param expected optional expected UPOS
     */
    private static void assertDecoding(final PosTagger tagger, final Tagged actual,
        final String[] words, final String[][] allowed, final int index, final Upos expected)
    {
        final Sequence sequence = tagger.tagAllowed(words, allowed);
        assertNotNull(sequence);
        assertEquals(words[index], actual.form());
        assertEquals(Upos.get(sequence.getOutcomes().get(index)), actual.pos());
        assertEquals(sequence.getProbs()[index], actual.probability(), 1e-12);
        if (expected != null) assertEquals(expected, actual.pos());
    }

    /**
     * Tests a sentence with an explicit final boundary.
     * @param tagger shared decoder
     * @param lexicon lexical readings
     * @param names optional protected names
     * @param words original model tokens
     * @param allowed expected constraints
     * @param index target token index
     * @param expected optional expected target POS
     * @throws IOException if the stream fails
     */
    private static void assertSentence(final PosTagger tagger, final LemmaLexicon lexicon,
        final CharArraySet names, final String[] words, final String[][] allowed,
        final int index, final Upos expected)
        throws IOException
    {
        final Token[] tokens = new Token[words.length];
        for (int i = 0; i < words.length; i++) {
            tokens[i] = new Token(words[i], i == words.length - 1 ? PUNCTsent : TOKEN);
        }
        try (TokenStream stream = new PosTaggingFilter(new Fixture(tokens), tagger, lexicon, names)) {
            final List<Tagged> actual = read(stream);
            assertEquals(words.length, actual.size());
            assertDecoding(tagger, actual.get(index), words, allowed, index, expected);
        }
    }

    /**
     * Creates the relevant base-UPOS readings from the French lexicon.
     * @return lexical test fixture
     */
    private static LemmaLexicon lexicon()
    {
        final LemmaLexicon lexicon = new LemmaLexicon(32);
        lexicon.put("or", NOUN.ordinal(), "or");
        lexicon.put("or", CCONJ.ordinal(), "or_CCONJ");
        lexicon.put("laissons", VERB.ordinal(), "laisser");
        lexicon.put("dira", VERB.ordinal(), "dire");
        lexicon.put("va", VERB.ordinal(), "aller");
        lexicon.put("avez", VERB.ordinal(), "avoir_VERB");
        lexicon.put("avez", AUX.ordinal(), "avoir_AUX");
        lexicon.put("gardons", NOUN.ordinal(), "gardon");
        lexicon.put("gardons", VERB.ordinal(), "garder");
        return lexicon;
    }

    /**
     * Reads the filter's spelling and model annotations.
     * @param stream token stream
     * @return observed sequence
     * @throws IOException if the stream fails
     */
    private static List<Tagged> read(final TokenStream stream) throws IOException
    {
        final CharTermAttribute term = stream.addAttribute(CharTermAttribute.class);
        final PosAttribute pos = stream.addAttribute(PosAttribute.class);
        final ProbAttribute probability = stream.addAttribute(ProbAttribute.class);
        final List<Tagged> result = new ArrayList<>();
        stream.reset();
        while (stream.incrementToken()) {
            final Upos tag = Upos.get(pos.getPos());
            assertNotNull(tag);
            if (tag != TOKEN) assertTrue(probability.getProb() > 0.0);
            result.add(new Tagged(term.toString(), tag, probability.getProb()));
        }
        stream.end();
        return result;
    }
}

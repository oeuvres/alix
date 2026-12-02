package com.github.oeuvres.alix.lucene.analysis;

import static com.github.oeuvres.alix.common.Upos.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.KeywordAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionLengthAttribute;
import org.junit.jupiter.api.Test;

import com.github.oeuvres.alix.common.Upos;
import com.github.oeuvres.alix.lucene.analysis.fr.FrenchCliticSplitFilter;
import com.github.oeuvres.alix.lucene.analysis.fr.FrenchMathVariableFilter;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.BoundaryAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.LemmaAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;

/** Tests variable recognition and the interaction with tokenization and clitic splitting. */
public class MathVariableFilterTest
{
    /** Checks contextual labels, including coordinated lists and boundaries.
     * @throws IOException if token analysis fails
     */
    @Test
    public void contextualLabels() throws IOException
    {
        check("classe A", "A");
        check("relation entre A et B", "A B");
        check("A , B et C", "A B C");
        check("Aₙ ou A'ₙ", "Aₙ A'ₙ");
        check("A₁ B² xₙ A′", "A₁ B² xₙ A′");
        check("xᵢ yⱼ A⁹ B⁗", "xᵢ yⱼ A⁹ B⁗");
        check("xⁿ = yᵏ", "xⁿ yᵏ");
        check("A = B.", "A B.");
        check("I et V", "");
        check("classe | A", "");
        check("A , | B", "");
    }

    /** Checks explicit mathematical contexts, including chains and coefficients.
     * @throws IOException if token analysis fails
     */
    @Test
    public void formulas() throws IOException
    {
        check("A + A = 2 A", "A A A");
        check("a + a = b", "a a b");
        check("A < B < C", "A B C");
        check("A₁ = B²", "A₁ B²");
        check("2 a = b", "a b");
        check("α = β", "α β");
        check("A = 1", "A");
        check("1 = a", "a");
        check("a = a . A + B", "a a A B");
    }

    /** Checks the real tokenizer, operators, primes, editorial keys and a split paragraph start.
     * @throws IOException if token analysis fails
     */
    @Test
    public void pipeline() throws IOException
    {
        final String xml = "<p>A′ + B A' + B A∈B Aₙ </p><p>l'enfant "
            + "<persName key=\"[sujet]\">Sto</persName></p>";
        final MarkupTokenizer tokenizer = new MarkupTokenizer();
        tokenizer.setReader(new StringReader(xml));
        try (TokenStream stream = new FrenchCliticSplitFilter(math(new MarkupBoundaryFilter(tokenizer)))) {
            final CharTermAttribute term = stream.addAttribute(CharTermAttribute.class);
            final PosAttribute pos = stream.addAttribute(PosAttribute.class);
            final KeywordAttribute keyword = stream.addAttribute(KeywordAttribute.class);
            final BoundaryAttribute boundary = stream.addAttribute(BoundaryAttribute.class);
            final LemmaAttribute lemma = stream.addAttribute(LemmaAttribute.class);
            final List<String> variables = new ArrayList<>();
            boolean prefixSeen = false;
            boolean remainderSeen = false;
            boolean subjectSeen = false;
            stream.reset();
            while (stream.incrementToken()) {
                final String word = term.toString();
                if (keyword.isKeyword() && pos.getPos() == SYMmath.ordinal()) variables.add(word);
                if ("l'".equals(word)) {
                    assertEquals(BoundaryAttribute.PARAGRAPH, boundary.getBoundary());
                    prefixSeen = true;
                }
                if ("enfant".equals(word)) {
                    assertEquals(BoundaryAttribute.NONE, boundary.getBoundary());
                    remainderSeen = true;
                }
                if (pos.getPos() == PROPNpers.ordinal()) {
                    assertEquals("[sujet]", lemma.value());
                    assertTrue(keyword.isKeyword());
                    subjectSeen = true;
                }
            }
            stream.end();
            assertEquals(List.of("A′", "B", "A'", "B", "A", "B", "Aₙ"), variables);
            assertTrue(prefixSeen && remainderSeen && subjectSeen);
        }
    }

    /** Checks that ordinary prose, initials, and unsupported notation stay unchanged.
     * @throws IOException if token analysis fails
     */
    @Test
    public void prose() throws IOException
    {
        check("il a compris", "");
        check("A a répondu", "");
        check("la classe a changé", "");
        check("chapitre I", "");
        check("a ) une réponse", "");
        check("de 3 à 5 ans", "");
        check("B. Inhelder", "");
        check("Mᵐᵉ Mᵉ Dʳ ʹ", "");
        check("1 + 2 m", "");
        check("A + | B", "");
        check("A + le", "");
    }

    /**
     * Runs a fixture twice to verify annotations, token preservation and reset.
     * @param input whitespace-separated tokens; a vertical bar marks a boundary
     * @param expected space-separated protected variables
     * @throws IOException if token analysis fails
     */
    private static void check(final String input, final String expected) throws IOException
    {
        try (TokenStream stream = math(new Fixture(input))) {
            final CharTermAttribute term = stream.addAttribute(CharTermAttribute.class);
            final PosAttribute pos = stream.addAttribute(PosAttribute.class);
            final KeywordAttribute keyword = stream.addAttribute(KeywordAttribute.class);
            for (int run = 0; run < 2; run++) {
                final List<String> words = new ArrayList<>();
                final List<String> variables = new ArrayList<>();
                stream.reset();
                while (stream.incrementToken()) {
                    words.add(term.toString());
                    if (keyword.isKeyword()) {
                        assertEquals(SYMmath.ordinal(), pos.getPos());
                        variables.add(term.toString());
                    }
                }
                stream.end();
                assertEquals(input.replace("| ", ""), String.join(" ", words));
                assertEquals(expected, String.join(" ", variables), input);
            }
        }
    }

    /**
     * Creates the recognizer with representative French context words.
     * @param input upstream token stream
     * @return configured recognizer
     */
    private static FrenchMathVariableFilter math(final TokenStream input)
    {
        return new FrenchMathVariableFilter(input,
            new CharArraySet(List.of("classe", "relation"), true),
            new CharArraySet(List.of("entre", "de"), true),
            new CharArraySet(List.of("et", "ou"), true));
    }

    /** Explicit token fixture simulating tokenizer annotations and boundaries. */
    private static final class Fixture extends TokenStream
    {
        private final String[] words;
        private int index;
        private final CharTermAttribute term = addAttribute(CharTermAttribute.class);
        private final PosAttribute pos = addAttribute(PosAttribute.class);
        private final KeywordAttribute keyword = addAttribute(KeywordAttribute.class);
        private final BoundaryAttribute boundary = addAttribute(BoundaryAttribute.class);
        private final PositionIncrementAttribute incr = addAttribute(PositionIncrementAttribute.class);
        private final PositionLengthAttribute len = addAttribute(PositionLengthAttribute.class);

        /**
         * Creates a token fixture.
         * @param input space-separated tokens
         */
        Fixture(final String input) { words = input.split(" "); }

        /**
         * Emits an explicit token and its annotation.
         * @return true if a token is available
         */
        @Override
        public boolean incrementToken()
        {
            if (index == words.length) return false;
            clearAttributes();
            String word = words[index++];
            if ("|".equals(word)) {
                boundary.setBoundary(BoundaryAttribute.SENTENCE);
                word = words[index++];
            }
            final Upos tag = word.matches("[0-9]+") ? NUM
                : "=+<>−×÷∈".contains(word) ? SYMmath
                : ".".equals(word) ? PUNCTsent : ",)".contains(word) ? PUNCTclause : TOKEN;
            term.append(word);
            pos.setPos(tag.ordinal());
            keyword.setKeyword(false);
            incr.setPositionIncrement(1);
            len.setPositionLength(1);
            return true;
        }

        /**
         * Rewinds the fixture.
         * @throws IOException if resetting fails
         */
        @Override
        public void reset() throws IOException { super.reset(); index = 0; }
    }
}

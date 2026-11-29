package com.github.oeuvres.alix.lucene.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static com.github.oeuvres.alix.common.Upos.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.KeywordAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionLengthAttribute;
import org.junit.jupiter.api.Test;

import com.github.oeuvres.alix.common.Upos;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.BoundaryAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;

/** Tests contextual protection of variables without invoking a statistical POS model. */
public class MathVariableFilterTest
{
    /** Checks explicit mathematical contexts, including chains and coefficients. */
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

    /** Checks that ordinary lexical context and unsupported notation stay unchanged. */
    @Test
    public void prose() throws IOException
    {
        check("il a compris", "");
        check("A a répondu", "");
        check("chapitre I", "");
        check("a ) une réponse", "");
        check("de 3 à 5 ans", "");
        check("B. Inhelder", "");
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
        try (TokenStream stream = new MathVariableFilter(new Fixture(input))) {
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
                assertEquals(expected, String.join(" ", variables));
            }
        }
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
                : "=+<>−×÷".contains(word) ? SYMmath
                : ".".equals(word) ? PUNCTsent : ")".equals(word) ? PUNCTclause : TOKEN;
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

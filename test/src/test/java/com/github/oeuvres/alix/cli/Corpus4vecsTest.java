package com.github.oeuvres.alix.cli;

import static com.github.oeuvres.alix.common.Upos.*;
import static com.github.oeuvres.alix.lucene.analysis.tokenattributes.BoundaryAttribute.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.StringWriter;

import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.junit.jupiter.api.Test;

import com.github.oeuvres.alix.common.Upos;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.BoundaryAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;

/** Checks numerical cleanup of training sequences without changing the analyzer. */
public class Corpus4vecsTest
{
    /** Projected token and its preceding boundary. */
    private record Token(String term, Upos pos, int boundary) {}

    /**
     * Verifies that diagnostic sequences preserve mathematical notation, numeric-only
     * lines, repeated numbers and the last sentence.
     * @throws IOException if a stream fails
     */
    @Test
    public void debugSequences() throws IOException
    {
        final Token[] input = {
            new Token("A", TOKEN, NONE), new Token("+", SYMmath, NONE),
            new Token("A", TOKEN, NONE), new Token("=", SYMmath, NONE),
            new Token("2", NUM, NONE), new Token("A", TOKEN, NONE),
            new Token(".", PUNCTsent, NONE),
            new Token("2", NUM, SENTENCE), new Token("2", NUM, NONE)
        };
        final StringWriter buffer = new StringWriter();
        try (TokenStream tokens = new Fixture(input); BufferedWriter out = new BufferedWriter(buffer)) {
            Corpus4vecs.writeSequences(tokens, out, true);
        }
        assertEquals("A + A = 2 A .\n2 2\n", buffer.toString().replace("\r\n", "\n"));
    }

    /**
     * Tests numerical-only sequences, adjacent duplicates, boundary isolation,
     * distinct markers, lexical repetitions and the final nonempty sequence.
     * @throws IOException if a stream fails
     */
    @Test
    public void sequences() throws IOException
    {
        final Token[] input = {
            new Token("[chiffre]", NUMcard, NONE),
            new Token("[%]", NOUNqty, NONE),
            new Token("valeur", NOUN, SENTENCE),
            new Token("[chiffre]", NUMcard, NONE),
            new Token("[chiffre]", NUMcard, NONE),
            new Token("[%]", NOUNqty, NONE),
            new Token("[%]", NOUNqty, NONE),
            new Token("[âge]", NOUNage, PARAGRAPH),
            new Token("[chiffre]", NUMcard, NONE),
            new Token("[chiffre]", NUMcard, SENTENCE),
            new Token("enfant", NOUN, NONE),
            new Token("enfant", NOUN, NONE),
            new Token("[chiffre]", NUMcard, NONE),
            new Token("[nombre]", NUMcard, NONE),
            new Token("[nombre]", NUMcard, NONE),
            new Token("faire partie", VERB, NONE),
            new Token("[nombre]", NUMcard, NONE),
            new Token("[âge]", NOUNage, SENTENCE)
        };
        final StringWriter buffer = new StringWriter();
        try (TokenStream tokens = new Fixture(input); BufferedWriter out = new BufferedWriter(buffer)) {
            Corpus4vecs.writeSequences(tokens, out);
        }
        assertEquals("valeur [chiffre] [%]\n[chiffre] enfant enfant [chiffre] [nombre] faire_partie [nombre]\n",
            buffer.toString().replace("\r\n", "\n"));
    }

    /** Deterministic projected tokens, without a model or analyzer. */
    private static final class Fixture extends TokenStream
    {
        private final CharTermAttribute term = addAttribute(CharTermAttribute.class);
        private final PosAttribute pos = addAttribute(PosAttribute.class);
        private final BoundaryAttribute boundary = addAttribute(BoundaryAttribute.class);
        private final Token[] tokens;
        private int index;

        /**
         * Creates a stream of explicit tokens.
         * @param tokens tokens to emit
         */
        Fixture(final Token[] tokens) { this.tokens = tokens; }

        /**
         * Emits the next fixture token.
         * @return true if another token exists
         */
        @Override
        public boolean incrementToken()
        {
            if (index == tokens.length) return false;
            clearAttributes();
            final Token t = tokens[index++];
            term.append(t.term());
            pos.setPos(t.pos().ordinal());
            boundary.setBoundary(t.boundary());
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

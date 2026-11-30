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

/** Tests paragraph-based training export and diagnostic sequences. */
public class Corpus4vecsTest
{
    /** Projected token and its preceding boundary. */
    private record Token(String term, Upos pos, int boundary) {}

    /**
     * Debug mode retains short paragraphs, repeated numbers, symbols and punctuation.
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
            new Token("2", NUM, SENTENCE), new Token("2", NUM, NONE),
            new Token("A", TOKEN, PARAGRAPH)
        };
        assertEquals("A + A = 2 A . 2 2\n\nA\n\n", export(input, true));
    }

    /**
     * Rejects numeric-only and short paragraphs after deduplication, retains exactly
     * five tokens, resets numeric deduplication at sentence boundaries, and flushes EOF.
     * @throws IOException if a stream fails
     */
    @Test
    public void sequences() throws IOException
    {
        final Token[] input = {
            new Token("[chiffre]", NUMcard, NONE), new Token("[%]", NOUNqty, NONE),
            new Token("[année]", NUMdate, NONE), new Token("[durée]", NOUNqty, NONE),
            new Token("[âge]", NOUNage, NONE),
            new Token("valeur", NOUN, PARAGRAPH),
            new Token("[chiffre]", NUMcard, NONE), new Token("[chiffre]", NUMcard, NONE),
            new Token("le", DET, NONE), new Token("nombre", NOUN, NONE),
            new Token("enfant", NOUN, PARAGRAPH),
            new Token("[chiffre]", NUMcard, NONE), new Token("[chiffre]", NUMcard, NONE),
            new Token("[chiffre]", NUMcard, SENTENCE), new Token("faire partie", VERB, NONE),
            new Token("[âge]", NOUNage, NONE),
            new Token("le", DET, PARAGRAPH), new Token("enfant", NOUN, NONE),
            new Token("avoir", VERB, NONE), new Token("[âge]", NOUNage, NONE),
            new Token("environ", ADV, NONE)
        };
        assertEquals("enfant [chiffre] [chiffre] faire_partie [âge]\n\n"
            + "le enfant avoir [âge] environ\n\n", export(input, false));
    }

    /**
     * Exports a fixture to a string with normalized line endings.
     * @param input projected tokens
     * @param debug true for diagnostic output
     * @return emitted text
     * @throws IOException if writing fails
     */
    private static String export(final Token[] input, final boolean debug) throws IOException
    {
        final StringWriter buffer = new StringWriter();
        try (TokenStream tokens = new Fixture(input); BufferedWriter out = new BufferedWriter(buffer)) {
            Corpus4vecs.writeSequences(tokens, out, debug);
        }
        return buffer.toString().replace("\r\n", "\n");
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

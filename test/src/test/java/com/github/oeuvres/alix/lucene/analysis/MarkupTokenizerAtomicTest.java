package com.github.oeuvres.alix.lucene.analysis;

import static com.github.oeuvres.alix.common.Upos.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.KeywordAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionLengthAttribute;
import org.apache.lucene.util.AttributeSource;
import org.junit.jupiter.api.Test;

import com.github.oeuvres.alix.common.Upos;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.LemmaAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;

/** Regression tests for authoritative lexical annotations in XML and HTML. */
public class MarkupTokenizerAtomicTest
{
    /** Complete emitted token annotation. */
    private record Token(String term, String lemma, Upos pos, boolean keyword, int start, int end) {}

    /**
     * Tests an annotated token across the tokenizer IO buffer boundary.
     * @throws IOException if the stream cannot be read
     */
    @Test
    public void bufferBoundary() throws IOException
    {
        final String atom = "<data class='date' value='XVIIe'>XVII<sup>e</sup></data>";
        final String prefix = " ".repeat(32760);
        final Token token = tokenize(prefix + atom).get(0);
        assertEquals(new Token(atom, "XVIIe", NUMdate, true, prefix.length(), prefix.length() + atom.length()), token);
    }

    /**
     * Exercises both direct and buffered keyword barriers, including overriding canJoin.
     * @throws IOException if the stream cannot be read
     */
    @Test
    public void compoundBarrier() throws IOException
    {
        final String atom = "<data class='w' value='un'>une</data>";
        final MarkupTokenizer tokenizer = new MarkupTokenizer();
        tokenizer.setReader(new StringReader("avant " + atom + " après"));
        try (TokenStream stream = new CompoundFilterBase(tokenizer, 2) {
            @Override
            protected boolean mayStart(final AttributeSource token) { return true; }
            @Override
            protected boolean canJoin(final AttributeSource token) { return true; }
            @Override
            protected boolean compound() throws IOException {
                if (at(1) == null) return false;
                merge(2, true);
                return true;
            }
        }) {
            final List<Token> tokens = read(stream);
            assertEquals(3, tokens.size());
            assertEquals(atom, tokens.get(1).term());
            assertEquals("un", tokens.get(1).lemma());
            assertTrue(tokens.get(1).keyword());
        }
        tokenizer.setReader(new StringReader(atom + " après"));
        try (TokenStream stream = new CompoundFilterBase(tokenizer, 2) {
            @Override
            protected boolean mayStart(final AttributeSource token) { return true; }
            @Override
            protected boolean compound() { throw new AssertionError("Protected head reached compound()"); }
        }) {
            // Read only the protected head: the following ordinary token may be compounded.
            stream.reset();
            assertTrue(stream.incrementToken());
            assertEquals(atom, stream.getAttribute(CharTermAttribute.class).toString());
        }
    }

    /**
     * Keeps XML, canonical value, POS, protection and offsets in one token.
     * @throws IOException if the stream cannot be read
     */
    @Test
    public void normalizedElements() throws IOException
    {
        check("<data class='date' value='XVIIe'>XVII<sup>e</sup></data>", "XVIIe", NUMdate);
        check("<data class=\"num ordinal\" value=\"17e\">XVII<sup>e</sup></data>", "17e", ADJord);
        check("<data value='3e' class='num'>3e</data>", "3e", ADJord);
        check("<tei:num value='42'>quarante-deux</tei:num>", "42", NUMcard);
        check("<data class='persName' value='Jean-Jacques Rousseau'><i>J.-J.</i> Rousseau</data>", "Jean-Jacques Rousseau", PROPNpers);
        check("<data class='placeName' value='Genève'>Geneva</data>", "Genève", PROPNplace);
        check("<data class='orgName' value='BIE'>Bureau international d’éducation</data>", "BIE", PROPNorg);
        check("<data class='measure' value='12 kg'>douze kilogrammes</data>", "12 kg", NOUNqty);
        check("<data class='w' value='aller'>vais</data>", "aller", TOKEN);
        check("<data value='A &amp; B &quot;x&quot; &#233; &#x1F600;'>A &amp; B</data>", "A & B \"x\" é 😀", TOKEN);
        check("<data class='term' value='a &gt; b' title='x > y'><![CDATA[a < b]]><!-- > --><i/>b</data>", "a > b", TOKEN);
        check("<data value='outer'>a <data value='inner'>b</data></data>", "outer", TOKEN);
        check("<data value='M.'>Monsieur</data>", "M.", TOKEN);
    }

    /**
     * Tests normal offset ordering and no stale lemma/keyword on adjacent words.
     * @throws IOException if the stream cannot be read
     */
    @Test
    public void offsetsAndReset() throws IOException
    {
        final String atom = "<data class='date' value='XVIIe'>XVII<sup>e</sup></data>";
        final MarkupTokenizer tokenizer = new MarkupTokenizer();
        tokenizer.setReader(new StringReader("avant " + atom + " après"));
        try (tokenizer) {
            final List<Token> tokens = read(tokenizer);
            assertEquals(3, tokens.size());
            assertEquals(new Token(atom, "XVIIe", NUMdate, true, 6, 6 + atom.length()), tokens.get(1));
            assertEquals("", tokens.get(2).lemma());
            assertEquals(false, tokens.get(2).keyword());
        }
        tokenizer.setReader(new StringReader("mot"));
        try (tokenizer) {
            assertEquals(List.of(new Token("mot", "", TOKEN, false, 0, 3)), read(tokenizer));
        }
    }

    /**
     * Does not treat unrelated value attributes or missing/blank values as annotations.
     * @throws IOException if the stream cannot be read
     */
    @Test
    public void ordinaryMarkup() throws IOException
    {
        for (String element : List.of("<data>x</data>", "<data value=''>x</data>",
                "<data value='   '>x</data>", "<li value='2'>x</li>",
                "<data data-noindex='' value='x'>x</data>")) {
            final List<Token> tokens = tokenize(element);
            assertEquals(3, tokens.size(), element);
            assertEquals(XML, tokens.get(0).pos());
            assertEquals("x", tokens.get(1).term());
            assertEquals(false, tokens.get(1).keyword());
            assertEquals(XML, tokens.get(2).pos());
        }
        assertEquals(XML, tokenize("<data value='x'/>").get(0).pos());
    }

    /**
     * Checks opaque tokens in excluded zones and protects against hidden nested exclusions.
     * @throws IOException if the stream cannot be read
     */
    @Test
    public void zones() throws IOException
    {
        final MarkupTokenizer tokenizer = new MarkupTokenizer();
        tokenizer.setReader(new StringReader("<p>avant <span data-noindex=''><data class='date' value='1874'>1874</data></span> <data class='date' value='1901'>1901</data> après</p>"));
        try (TokenStream stream = new MarkupZoneFilter(tokenizer, "@data-noindex", MarkupZoneFilter.Mode.EXCLUDE)) {
            final List<Token> tokens = read(stream);
            assertEquals(List.of("<p>", "avant", "<data class='date' value='1901'>1901</data>", "après", "</p>"),
                tokens.stream().map(Token::term).toList());
        }
        assertThrows(IOException.class, () -> tokenize("<data value='x'><span data-noindex=''>hidden</span>x</data>"));
        assertThrows(IOException.class, () -> tokenize("<data value='x'><i>x</data>"));
        assertThrows(IOException.class, () -> tokenize("<data value='x'>x"));
    }

    /** Checks that a normalized token also works as evidence in pending-dot lookahead.
     * @throws IOException if the stream cannot be read
     */
    @Test
    public void trailingDotLookahead() throws IOException
    {
        final String atom = "<data class='date' value='1874'>1874</data>";
        final List<Token> tokens = tokenize("bonjour. " + atom + " après");
        assertEquals(List.of("bonjour", ".", atom, "après"), tokens.stream().map(Token::term).toList());
        assertEquals(PUNCTsent, tokens.get(1).pos());
        assertEquals(NUMdate, tokens.get(2).pos());
        assertEquals("1874", tokens.get(2).lemma());
        assertTrue(tokens.get(2).keyword());
    }

    /** Checks a complete lexical element against its expected token. */
    private static void check(final String xml, final String lemma, final Upos pos) throws IOException
    {
        assertEquals(List.of(new Token(xml, lemma, pos, true, 0, xml.length())), tokenize(xml));
    }

    /** Reads a tokenizer stream and checks that every lexical unit occupies one position. */
    private static List<Token> read(final TokenStream stream) throws IOException
    {
        final CharTermAttribute term = stream.addAttribute(CharTermAttribute.class);
        final LemmaAttribute lemma = stream.addAttribute(LemmaAttribute.class);
        final PosAttribute pos = stream.addAttribute(PosAttribute.class);
        final KeywordAttribute keyword = stream.addAttribute(KeywordAttribute.class);
        final OffsetAttribute offsets = stream.addAttribute(OffsetAttribute.class);
        final PositionIncrementAttribute inc = stream.addAttribute(PositionIncrementAttribute.class);
        final PositionLengthAttribute length = stream.addAttribute(PositionLengthAttribute.class);
        final List<Token> result = new ArrayList<>();
        stream.reset();
        while (stream.incrementToken()) {
            assertEquals(1, inc.getPositionIncrement());
            assertEquals(1, length.getPositionLength());
            result.add(new Token(term.toString(), lemma.value(), Upos.get(pos.getPos()), keyword.isKeyword(), offsets.startOffset(), offsets.endOffset()));
        }
        stream.end();
        return result;
    }

    /** Tokenizes a source string in XML mode. */
    private static List<Token> tokenize(final String text) throws IOException
    {
        final MarkupTokenizer tokenizer = new MarkupTokenizer();
        tokenizer.setReader(new StringReader(text));
        try (tokenizer) { return read(tokenizer); }
    }
}

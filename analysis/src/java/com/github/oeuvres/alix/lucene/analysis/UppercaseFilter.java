package com.github.oeuvres.alix.lucene.analysis;

import java.io.IOException;
import java.util.Objects;

import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.KeywordAttribute;

import com.github.oeuvres.alix.common.Upos;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;
import com.github.oeuvres.alix.util.Char;

/**
 * Normalizes unannotated all-uppercase words to initial capitals.
 * Established grammatical annotations, keywords, initials, dotted
 * abbreviations, configured exceptions and short uppercase forms are
 * preserved. No token is removed or emptied by this filter.
 */
public final class UppercaseFilter extends TokenFilter
{
    private final CharArraySet ucWords;
    private final KeywordAttribute keywordAtt = addAttribute(KeywordAttribute.class);
    private final CharTermAttribute termAtt = addAttribute(CharTermAttribute.class);
    private final PosAttribute posAtt = addAttribute(PosAttribute.class);
    private final int minUcLetters;

    /**
     * Creates an uppercase token filter.
     * @param input source token stream
     * @param ucWords uppercase forms exempt from rewriting
     * @param minUcLetters minimum uppercase letter count for case normalization
     */
    public UppercaseFilter(final TokenStream input, final CharArraySet ucWords,
        final int minUcLetters)
    {
        super(input);
        this.ucWords = Objects.requireNonNull(ucWords, "ucWords");
        this.minUcLetters = minUcLetters;
    }

    /**
     * Reads one token and normalizes its case when applicable.
     * @return true if a token is available, false at end of input
     * @throws IOException if the upstream stream cannot advance
     */
    @Override
    public boolean incrementToken() throws IOException
    {
        if (!input.incrementToken()) return false;
        if (keywordAtt.isKeyword()) return true;
        final Upos pos = Upos.get(posAtt.getPos());
        if (pos != null && pos.base() != null) return true;
        final int len = termAtt.length();
        final char[] chars = termAtt.buffer();
        int letters = 0;
        int dots = 0;
        for (int i = 0; i < len; i++) {
            final char c = chars[i];
            if (Char.isLetter(c)) {
                letters++;
                if (Char.isLowerCase(c)) return true;
            }
            else if (c == '.') dots++;
        }
        if (letters <= 1 || letters < minUcLetters || dots >= letters - 1
                || ucWords.contains(chars, 0, len)) return true;
        boolean toLower = true;
        for (int i = 1; i < len; i++) {
            final char c = chars[i];
            if (c == '-') {
                toLower = false;
                continue;
            }
            if (!toLower) {
                toLower = true;
                continue;
            }
            chars[i] = Char.toLower(c);
        }
        return true;
    }
}

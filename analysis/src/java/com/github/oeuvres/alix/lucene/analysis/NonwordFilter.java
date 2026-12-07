package com.github.oeuvres.alix.lucene.analysis;

import java.io.IOException;
import java.util.Objects;
import java.util.function.Predicate;

import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.KeywordAttribute;
import org.apache.lucene.analysis.tokenattributes.TypeAttribute;

import com.github.oeuvres.alix.common.Upos;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.LemmaAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.NonwordAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;
import com.github.oeuvres.alix.util.LemmaLexicon;

/**
 * Annotates unknown lexical candidates with nonword suspicion scores. Place after
 * LemmaFilter and before the final field-dependent cleanup. Known forms, explicit
 * keyword annotations, canonical MWEs and deterministic numerical categories are
 * protected. Ordinary predicted POS, including PROPN, is not treated as lexical proof.
 * Unsupported spellings and short words receive NaN. No token, position, surface,
 * lemma, offset, or POS is modified. Exclusion is the responsibility of a later filter.
 */
public final class NonwordFilter extends TokenFilter
{
    private final NonwordModel model;
    private final LemmaLexicon lexicon;
    private final CharArraySet protectedWords;
    private final StringBuilder scratch = new StringBuilder(64);
    private final Predicate<CharSequence> known = this::knownWord;
    private final CharTermAttribute termAtt = addAttribute(CharTermAttribute.class);
    private final LemmaAttribute lemmaAtt = addAttribute(LemmaAttribute.class);
    private final KeywordAttribute keywordAtt = addAttribute(KeywordAttribute.class);
    private final TypeAttribute typeAtt = addAttribute(TypeAttribute.class);
    private final PosAttribute posAtt = addAttribute(PosAttribute.class);
    private final NonwordAttribute nonwordAtt = addAttribute(NonwordAttribute.class);

    /**
     * Creates a scoring-only filter.
     * @param input fully analyzed upstream stream
     * @param model shared immutable nonword model
     * @param lexicon shared lexical dictionary
     * @param protectedWords optional exact spelling protection set, for example known proper names
     */
    public NonwordFilter(final TokenStream input, final NonwordModel model,
        final LemmaLexicon lexicon, final CharArraySet protectedWords)
    {
        super(input);
        this.model = Objects.requireNonNull(model, "model");
        this.lexicon = Objects.requireNonNull(lexicon, "lexicon");
        this.protectedWords = protectedWords;
    }

    /**
     * Emits one upstream token with a score if eligible. The score is cleared explicitly
     * after advancing upstream, since reusable buffered token states may carry attributes.
     * @return true when a token was emitted
     * @throws IOException if the input cannot advance
     */
    @Override
    public boolean incrementToken() throws IOException
    {
        if (!input.incrementToken()) return false;
        nonwordAtt.setScore(Float.NaN);
        if (termAtt.length() == 0 || keywordAtt.isKeyword() || MweFilter.TYPE_MWE.equals(typeAtt.type())) return true;
        final Upos pos = Upos.get(posAtt.getPos());
        if (pos != null && isProtectedCategory(pos)) return true;
        // Do not infer confidence from a predicted POS, or from mere presence of a lemma.
        if (knownWord(termAtt) || (lemmaAtt.length() != 0 && knownWord(lemmaAtt))) return true;
        final CharSequence canonical = lemmaAtt.length() == 0 ? termAtt : lemmaAtt;
        nonwordAtt.setScore(model.score(canonical, known, scratch));
        return true;
    }

    /**
     * Tests deterministic upstream categories and structural non-words. The ordinary
     * POS tagger does not supply these project-specific numerical/semantic subcategories.
     * @param pos upstream category
     * @return true if statistical spelling evaluation is inappropriate
     */
    private static boolean isProtectedCategory(final Upos pos)
    {
        return pos == Upos.XML || pos.base() == Upos.PUNCT || pos.base() == Upos.SYM
            || pos.isA(Upos.NUMcard) || pos == Upos.NUMdate || pos == Upos.NUMref
            || pos == Upos.ADJord || pos == Upos.NOUNage || pos == Upos.NOUNqty || pos == Upos.NOUNtaxon;
    }

    /**
     * Tests lexical membership independently of grammatical tagging.
     * @param form surface, canonical or candidate correction
     * @return true for an attested or explicitly protected spelling
     */
    private boolean knownWord(final CharSequence form)
    {
        return lexicon.ord(form) >= 0 || (protectedWords != null && protectedWords.contains(form));
    }
}

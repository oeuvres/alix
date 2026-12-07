package com.github.oeuvres.alix.lucene.analysis.tokenattributes;

import org.apache.lucene.util.Attribute;

/**
 * Statistical suspicion of lexical corruption. NaN means not evaluated or protected;
 * otherwise a value in [0,1] ranks the evidence of a nonword. The score is a diagnostic
 * percentile, not a calibrated probability. It neither changes POS nor removes tokens.
 */
public interface NonwordAttribute extends Attribute
{
    /**
     * Returns the current token's nonword score.
     * @return suspicion percentile, or NaN when the model abstains
     */
    float getScore();

    /**
     * Sets the current token's nonword score.
     * @param score percentile in [0,1], or NaN for abstention
     */
    void setScore(float score);
}

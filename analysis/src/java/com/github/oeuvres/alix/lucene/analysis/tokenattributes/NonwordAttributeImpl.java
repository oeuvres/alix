package com.github.oeuvres.alix.lucene.analysis.tokenattributes;

import org.apache.lucene.util.AttributeImpl;
import org.apache.lucene.util.AttributeReflector;

/**
 * Primitive implementation of {@link NonwordAttribute}; capture and replay preserve
 * the score, while clearing a token restores the abstention state.
 */
public final class NonwordAttributeImpl extends AttributeImpl implements NonwordAttribute
{
    private float score = Float.NaN;

    /** Restores the unevaluated state. */
    @Override
    public void clear()
    {
        score = Float.NaN;
    }

    /**
     * Copies the score to another attribute implementation.
     * @param target target attribute
     */
    @Override
    public void copyTo(final AttributeImpl target)
    {
        ((NonwordAttribute) target).setScore(score);
    }

    /**
     * Returns the current score.
     * @return suspicion percentile or NaN
     */
    @Override
    public float getScore()
    {
        return score;
    }

    /**
     * Publishes the score for Lucene diagnostics.
     * @param reflector diagnostic reflector
     */
    @Override
    public void reflectWith(final AttributeReflector reflector)
    {
        reflector.reflect(NonwordAttribute.class, "score", score);
    }

    /**
     * Stores a nonword score.
     * @param score percentile in [0,1], or NaN for abstention
     * @throws IllegalArgumentException if the score is outside the defined range
     */
    @Override
    public void setScore(final float score)
    {
        if (!Float.isNaN(score) && (score < 0.0f || score > 1.0f)) {
            throw new IllegalArgumentException("Invalid nonword score: " + score);
        }
        this.score = score;
    }
}

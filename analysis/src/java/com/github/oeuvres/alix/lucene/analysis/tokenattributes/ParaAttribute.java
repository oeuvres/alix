package com.github.oeuvres.alix.lucene.analysis.tokenattributes;

import org.apache.lucene.util.Attribute;

/**
 * Identifies the eligible prose unit containing a token.
 * Zero means outside prose; positive identifiers are local to a token stream.
 * Gaps in identifiers after filtering are valid. All tokens produced from
 * one lexical token retain its membership; compounds must not cross units.
 */
public interface ParaAttribute extends Attribute
{
    /**
     * Returns the current prose unit identifier.
     * @return zero outside prose, otherwise a positive identifier
     */
    int getPara();

    /**
     * Sets the current prose unit identifier.
     * @param para zero outside prose, otherwise a positive identifier
     */
    void setPara(int para);
}

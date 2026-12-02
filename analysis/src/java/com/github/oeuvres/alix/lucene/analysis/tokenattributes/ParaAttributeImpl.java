package com.github.oeuvres.alix.lucene.analysis.tokenattributes;

import org.apache.lucene.util.AttributeImpl;
import org.apache.lucene.util.AttributeReflector;

/** Default Lucene implementation of document-local prose membership. */
public final class ParaAttributeImpl extends AttributeImpl implements ParaAttribute
{
    private int para;

    /** Clears membership before reading the next token. */
    @Override
    public void clear()
    {
        para = 0;
    }

    /**
     * Copies membership, including when a token is buffered or split.
     * @param target destination attribute
     */
    @Override
    public void copyTo(final AttributeImpl target)
    {
        ((ParaAttribute) target).setPara(para);
    }

    /** @return current prose unit identifier */
    @Override
    public int getPara()
    {
        return para;
    }

    /**
     * Exposes membership for Lucene diagnostics.
     * @param reflector attribute reflector
     */
    @Override
    public void reflectWith(final AttributeReflector reflector)
    {
        reflector.reflect(ParaAttribute.class, "para", para);
    }

    /**
     * Sets membership.
     * @param para nonnegative prose unit identifier
     */
    @Override
    public void setPara(final int para)
    {
        this.para = para;
    }
}

package com.github.oeuvres.alix.lucene.analysis;

import java.io.IOException;
import java.util.Objects;
import java.util.function.Consumer;

import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.util.ArrayUtil;
import org.apache.lucene.util.BytesRef;

import com.github.oeuvres.alix.lucene.analysis.tokenattributes.ParaAttribute;
import com.github.oeuvres.alix.lucene.fluc.FlucText;

/**
 * Records the indexed coordinates of contiguous nonempty prose runs in the
 * final analyzer stream. The binary vector is delivered at {@link #end()}.
 * Place this filter after lexical projection and cleanup so its positions
 * and offsets describe the terms actually submitted to Lucene.
 */
public final class ParaBoundsFilter extends TokenFilter
{
    private final ParaAttribute paraAtt;
    private final OffsetAttribute offsetAtt = addAttribute(OffsetAttribute.class);
    private final PositionIncrementAttribute posAtt = addAttribute(PositionIncrementAttribute.class);
    private final Consumer<BytesRef> destination;
    private int[] bounds = new int[64];
    private int size;
    private int position;
    private int para;
    private int startPos;
    private int startOff;
    private int endPos;
    private int endOff;

    /**
     * Wraps the final lexical stream and supplies its paragraph bounds to a receiver.
     * @param input final analyzer stream
     * @param destination receiver of the encoded vector at end of input
     * @throws IllegalArgumentException if the upstream stream lacks ParaAttribute
     */
    public ParaBoundsFilter(final TokenStream input, final Consumer<BytesRef> destination)
    {
        super(input);
        if (!input.hasAttribute(ParaAttribute.class)) {
            throw new IllegalArgumentException("ParaBoundsFilter requires ParaAttribute");
        }
        this.paraAtt = getAttribute(ParaAttribute.class);
        this.destination = Objects.requireNonNull(destination, "destination");
    }

    /**
     * Finishes the last prose run and encodes the accumulated coordinates.
     * @throws IOException if the upstream stream cannot finish
     */
    @Override
    public void end() throws IOException
    {
        super.end();
        finish();
        destination.accept(FlucText.paraEncode(bounds, size));
    }

    /**
     * Advances the upstream stream and records the current indexed coordinates.
     * @return true if another token is available
     * @throws IOException if the upstream stream cannot advance
     */
    @Override
    public boolean incrementToken() throws IOException
    {
        if (!input.incrementToken()) return false;
        position += posAtt.getPositionIncrement();
        final int id = paraAtt.getPara();
        if (id != para) {
            finish();
            para = id;
            if (para > 0) {
                startPos = position;
                startOff = offsetAtt.startOffset();
                endOff = offsetAtt.endOffset();
            }
        }
        if (para > 0) {
            endPos = position + 1;
            endOff = Math.max(endOff, offsetAtt.endOffset());
        }
        return true;
    }

    /**
     * Clears document-local coordinates for another stream.
     * @throws IOException if the upstream stream cannot reset
     */
    @Override
    public void reset() throws IOException
    {
        super.reset();
        size = 0;
        position = -1;
        para = 0;
    }

    /** Appends the current nonempty prose run to the coordinate vector. */
    private void finish()
    {
        if (para <= 0) return;
        bounds = ArrayUtil.grow(bounds, size + FlucText.PARA_STRIDE);
        bounds[size++] = startPos;
        bounds[size++] = startOff;
        bounds[size++] = endPos;
        bounds[size++] = endOff;
        para = 0;
    }
}

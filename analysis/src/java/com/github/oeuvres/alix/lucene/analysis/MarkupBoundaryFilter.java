/*
 * Alix, A Lucene Indexer for XML documents.
 *
 * Copyright 2026 Frédéric Glorieux <frederic.glorieux@fictif.org> & Unige
 * Copyright 2016 Frédéric Glorieux <frederic.glorieux@fictif.org>
 * Copyright 2009 Pierre Dittgen <pierre@dittgen.org>
 * Licensed under the Apache License, Version 2.0.
 */
package com.github.oeuvres.alix.lucene.analysis;

import static com.github.oeuvres.alix.common.Upos.*;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Objects;

import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;

import com.github.oeuvres.alix.common.Upos;
import com.github.oeuvres.alix.lucene.analysis.MarkupTokenizer.MarkupMode;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.ElementAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.ParaAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;

/**
 * Removes markup, inserts sentence barriers at block boundaries, and assigns
 * positive identifiers to contiguous runs of eligible prose. Lexical tokens
 * outside prose remain available for indexing, with paragraph identifier zero.
 * In TEXT mode a run of blank lines starts a new prose unit. In XML mode only
 * element events define prose units. Sentence punctuation is not a paragraph
 * boundary. No lexical position or offset is assigned by this filter.
 *
 * <p>Nested paragraphs own their text. A quotation inside a prose unit is
 * inline by default, whereas a quote outside prose may be a prose unit.
 * Excluded containers suppress membership, not lexical indexing. A parent
 * prose unit resumed after other visible content receives a new identifier,
 * so every positive identifier denotes one contiguous run.</p>
 */
public final class MarkupBoundaryFilter extends TokenFilter
{
    /** Shared block names for tokenizer dot resolution and sentence barriers. */
    public static final String SENTENCE_ELEMENTS = MarkupTokenizer.BLOCK_TAGS;
    /** Prose-bearing elements; TEI quote is handled contextually. */
    public static final String PARA_ELEMENTS = "p, ab, blockquote";
    /** Containers whose content is not part of prose segmentation. */
    public static final String EXCLUDED_ELEMENTS =
        "table, row, cell, td, th, tr, figure, figcaption, caption, ul, ol, dl, list, li, item, "
        + "head, h1, h2, h3, h4, h5, h6, teiHeader, nav, listBibl, bibl, note, formula";
    /** Synthetic sentence delimiter for an XML block transition. */
    public static final String BLOCK_MARK = "¶";

    private final CharTermAttribute termAtt = addAttribute(CharTermAttribute.class);
    private final ElementAttribute elemAtt = addAttribute(ElementAttribute.class);
    private final ParaAttribute paraAtt = addAttribute(ParaAttribute.class);
    private final PosAttribute posAtt = addAttribute(PosAttribute.class);
    private final MarkupMode mode;
    private final CharArraySet sentenceElements;
    private final CharArraySet paraElements;
    private final CharArraySet excludedElements;
    private final ArrayDeque<Frame> stack = new ArrayDeque<>();
    private Frame lastOwner;
    private int nextPara;
    private int currentPara;
    private boolean pendingSentence;

    /** XML element context; owner is the innermost eligible prose element. */
    private static final class Frame
    {
        final String name;
        final boolean blocked;
        final boolean barrier;
        final Frame owner;

        /**
         * Creates an element frame.
         * @param name local element name
         * @param parent parent frame, or null
         * @param excluded whether this element excludes prose
         * @param eligible whether this element can own prose
         * @param barrier whether its edges delimit sentences
         */
        Frame(final String name, final Frame parent, final boolean excluded,
            final boolean eligible, final boolean barrier)
        {
            this.name = name;
            this.blocked = excluded || (parent != null && parent.blocked);
            this.barrier = barrier;
            this.owner = blocked ? null : eligible ? this : parent == null ? null : parent.owner;
        }
    }

    /**
     * Creates an XML filter with the default structural policy.
     * @param input upstream tokenizer or zone-filtered stream
     */
    public MarkupBoundaryFilter(final TokenStream input)
    {
        this(input, MarkupMode.XML);
    }

    /**
     * Creates a filter with the default structural policy.
     * @param input upstream stream
     * @param mode tokenizer mode
     */
    public MarkupBoundaryFilter(final TokenStream input, final MarkupMode mode)
    {
        this(input, mode, SENTENCE_ELEMENTS, PARA_ELEMENTS, EXCLUDED_ELEMENTS);
    }

    /**
     * Creates a filter with explicit comma-separated element policies.
     * The sentence element configuration should match the tokenizer's block list.
     * @param input upstream stream
     * @param mode tokenizer mode
     * @param sentenceElements elements that delimit linguistic sequences
     * @param paraElements elements that may own significant prose
     * @param excludedElements elements that suppress prose membership
     */
    public MarkupBoundaryFilter(final TokenStream input, final MarkupMode mode,
        final String sentenceElements, final String paraElements, final String excludedElements)
    {
        super(Objects.requireNonNull(input, "input"));
        this.mode = Objects.requireNonNull(mode, "mode");
        this.sentenceElements = MarkupTokenizer.compileBlockTags(sentenceElements);
        this.paraElements = MarkupTokenizer.compileBlockTags(paraElements);
        this.excludedElements = MarkupTokenizer.compileBlockTags(excludedElements);
    }

    /**
     * Emits the next token, or a sentence delimiter derived from a block tag.
     * @return true if a token is available
     * @throws IOException if the input cannot advance
     */
    @Override
    public boolean incrementToken() throws IOException
    {
        while (input.incrementToken()) {
            if (posAtt.getPos() == XML.ordinal()) {
                if (mode != MarkupMode.XML) continue;
                if (!markupBarrier() || !pendingSentence) continue;
                pendingSentence = false;
                termAtt.setEmpty().append(BLOCK_MARK);
                posAtt.setPos(PUNCTsent.ordinal());
                elemAtt.setEmpty();
                elemAtt.setEvent(ElementAttribute.NONE);
                paraAtt.setPara(currentPara);
                return true;
            }
            final Upos pos = Upos.get(posAtt.getPos());
            if (mode == MarkupMode.TEXT) {
                if (pos == PUNCTsent && termAtt.length() >= 2 && termAtt.charAt(0) == '↵') {
                    paraAtt.setPara(currentPara);
                    currentPara = 0;
                    pendingSentence = false;
                    return true;
                }
                if (currentPara == 0) currentPara = ++nextPara;
            }
            else {
                final Frame top = stack.peek();
                final Frame owner = top == null ? null : top.owner;
                if (owner != lastOwner) {
                    currentPara = owner == null ? 0 : ++nextPara;
                    lastOwner = owner;
                }
            }
            paraAtt.setPara(currentPara);
            if (pos == PUNCTsent) pendingSentence = false;
            else if (pos != null && pos.base() != PUNCT && termAtt.length() != 0) pendingSentence = true;
            return true;
        }
        return false;
    }

    /**
     * Clears all structural state for analyzer reuse.
     * @throws IOException if the input cannot reset
     */
    @Override
    public void reset() throws IOException
    {
        super.reset();
        stack.clear();
        lastOwner = null;
        nextPara = currentPara = 0;
        pendingSentence = false;
        paraAtt.setPara(0);
    }

    /**
     * Updates XML context using the tokenizer's element event. Closing tags
     * not present in the retained stream are ignored; a mismatched closing tag
     * with a matching ancestor closes that ancestor and its open descendants.
     * @return true when the current tag requests a sentence barrier
     */
    private boolean markupBarrier()
    {
        final byte event = elemAtt.getEvent();
        if (event == ElementAttribute.NONE) {
            throw new IllegalStateException("XML token without ElementAttribute: " + termAtt);
        }
        if (event == ElementAttribute.OTHER) return false;
        final String name = elemAtt.toString();
        if (event == ElementAttribute.CLOSE) {
            Frame match = null;
            for (Frame frame : stack) {
                if (frame.name.equals(name)) {
                    match = frame;
                    break;
                }
            }
            if (match == null) return false;
            boolean barrier = false;
            while (!stack.isEmpty()) {
                final Frame frame = stack.pop();
                barrier |= frame.barrier;
                if (frame == match) break;
            }
            return barrier;
        }
        final Frame parent = stack.peek();
        final boolean blockQuote = "quote".equalsIgnoreCase(name)
            && (parent == null || parent.owner == null);
        final boolean eligible = paraElements.contains(name) || blockQuote;
        final boolean barrier = sentenceElements.contains(name) || eligible;
        if (event == ElementAttribute.OPEN) {
            stack.push(new Frame(name, parent, excludedElements.contains(name), eligible, barrier));
        }
        return barrier;
    }
}

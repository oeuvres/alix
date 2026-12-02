/*
 * Alix, A Lucene Indexer for XML documents.
 *
 * Copyright 2026 Frédéric Glorieux <frederic.glorieux@fictif.org> & Unige
 * Copyright 2016 Frédéric Glorieux <frederic.glorieux@fictif.org>
 * Copyright 2009 Pierre Dittgen <pierre@dittgen.org>
 * Licensed under the Apache License, Version 2.0.
 */
package com.github.oeuvres.alix.lucene.analysis;

import static com.github.oeuvres.alix.common.Upos.XML;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;

import com.github.oeuvres.alix.lucene.analysis.tokenattributes.ElementAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;

/**
 * Selects XML zones using the element events supplied by MarkupTokenizer.
 * Expressions are an OR-list of local element names, attribute presence tests
 * ({@code @name}), or exact quoted attribute tests ({@code @name='value'}).
 * Namespace prefixes are ignored, names and values are case-sensitive.
 * Matching start and end tags are retained in INCLUDE mode and removed in
 * EXCLUDE mode, together with their contents. Empty elements do not open a
 * scope. The zone filter never assigns linguistic or paragraph boundaries.
 */
public final class MarkupZoneFilter extends TokenFilter
{
    /** Whether matching zones are retained or removed. */
    public enum Mode { INCLUDE, EXCLUDE }

    private static final Pattern OR_SPLIT = Pattern.compile("\\s*\\|\\s*");
    private static final Pattern ATTR_ATOM = Pattern.compile("^@([^\\s=]+)(?:\\s*=\\s*(['\"])(.*?)\\2)?$");
    private final CharTermAttribute termAtt = addAttribute(CharTermAttribute.class);
    private final PosAttribute posAtt = addAttribute(PosAttribute.class);
    private final ElementAttribute elemAtt = addAttribute(ElementAttribute.class);
    private final Mode mode;
    private final char[][] elemNames;
    private final AttrTest[] attrTests;
    private boolean[] matchStack = new boolean[32];
    private int depth;
    private int matchDepth;

    /** A compiled attribute test; null value denotes a presence test. */
    private record AttrTest(char[] name, char[] value) {}

    /**
     * Compiles a zone selection expression.
     * @param input upstream element-annotated token stream
     * @param matchExpr pipe-separated local element names and attribute tests
     * @param mode whether to retain or remove matching zones
     */
    public MarkupZoneFilter(final TokenStream input, final String matchExpr, final Mode mode)
    {
        super(input);
        this.mode = Objects.requireNonNull(mode, "mode");
        final List<char[]> names = new ArrayList<>();
        final List<AttrTest> attrs = new ArrayList<>();
        for (String raw : OR_SPLIT.split(Objects.requireNonNull(matchExpr, "matchExpr").trim(), -1)) {
            final String atom = raw.trim();
            if (atom.isEmpty()) continue;
            if (atom.charAt(0) == '@') {
                final Matcher m = ATTR_ATOM.matcher(atom);
                if (!m.matches()) throw new IllegalArgumentException("Bad attribute atom: " + atom);
                attrs.add(new AttrTest(localName(m.group(1)).toCharArray(),
                    m.group(3) == null ? null : m.group(3).toCharArray()));
            }
            else {
                final String name = localName(atom);
                if (!name.isEmpty()) names.add(name.toCharArray());
            }
        }
        if (names.isEmpty() && attrs.isEmpty()) {
            throw new IllegalArgumentException("matchExpr has no usable atoms: " + matchExpr);
        }
        elemNames = names.toArray(char[][]::new);
        attrTests = attrs.toArray(AttrTest[]::new);
    }

    /**
     * Emits the next token satisfying the zone selection.
     * @return true if a retained token is available
     * @throws IOException if reading the upstream stream fails
     */
    @Override
    public boolean incrementToken() throws IOException
    {
        while (input.incrementToken()) {
            final boolean xml = posAtt.getPos() == XML.ordinal();
            final byte event = xml ? elemAtt.getEvent() : ElementAttribute.NONE;
            if (xml && event == ElementAttribute.NONE) {
                throw new IllegalStateException("XML token without ElementAttribute: " + termAtt);
            }
            if (event == ElementAttribute.OPEN) push(matchesStartTag());
            final boolean keep = mode == Mode.INCLUDE ? matchDepth > 0 : matchDepth == 0;
            if (event == ElementAttribute.CLOSE) pop();
            if (keep) return true;
        }
        return false;
    }

    /**
     * Clears the zone stack for analyzer reuse.
     * @throws IOException if resetting the input fails
     */
    @Override
    public void reset() throws IOException
    {
        super.reset();
        depth = matchDepth = 0;
    }

    /**
     * Compares a local name or attribute value without allocating a string.
     * @param source source buffer
     * @param start inclusive start
     * @param end exclusive end
     * @param needle expected characters
     * @return true for an exact match
     */
    private static boolean regionEquals(final char[] source, final int start,
        final int end, final char[] needle)
    {
        if (end - start != needle.length) return false;
        for (int i = 0; i < needle.length; i++) {
            if (source[start + i] != needle[i]) return false;
        }
        return true;
    }

    /**
     * Returns the local name of a qualified name.
     * @param name qualified name
     * @return name without its namespace prefix
     */
    private static String localName(final String name)
    {
        return name.substring(name.lastIndexOf(':') + 1);
    }

    /**
     * Tests XML whitespace.
     * @param c source character
     * @return true for an XML whitespace character
     */
    private static boolean isSpace(final char c)
    {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }

    /**
     * Matches the start tag using its existing local-name annotation, then
     * scans raw attributes only when attribute rules are configured.
     * @return true when any configured atom matches
     */
    private boolean matchesStartTag()
    {
        for (char[] name : elemNames) {
            if (regionEquals(elemAtt.buffer(), 0, elemAtt.length(), name)) return true;
        }
        if (attrTests.length == 0) return false;
        final char[] tag = termAtt.buffer();
        final int n = termAtt.length();
        int i = 1;
        // Skip the qualified element name to locate the first attribute.
        while (i < n && isSpace(tag[i])) i++;
        while (i < n && !isSpace(tag[i]) && tag[i] != '>' && tag[i] != '/') i++;
        while (i < n) {
            while (i < n && isSpace(tag[i])) i++;
            if (i >= n || tag[i] == '>' || tag[i] == '/') break;
            int localStart = i;
            while (i < n) {
                final char c = tag[i];
                if (c == ':') localStart = i + 1;
                if (isSpace(c) || c == '=' || c == '>' || c == '/') break;
                i++;
            }
            final int nameEnd = i;
            if (nameEnd <= localStart) { i++; continue; }
            while (i < n && isSpace(tag[i])) i++;
            boolean hasValue = false;
            int vStart = 0, vEnd = 0;
            if (i < n && tag[i] == '=') {
                hasValue = true;
                i++;
                while (i < n && isSpace(tag[i])) i++;
                if (i >= n) break;
                final char q = tag[i];
                if (q == '"' || q == '\'') {
                    vStart = ++i;
                    while (i < n && tag[i] != q) i++;
                    vEnd = i;
                    if (i < n) i++;
                }
                else {
                    vStart = i;
                    while (i < n && !isSpace(tag[i]) && tag[i] != '>' && tag[i] != '/') i++;
                    vEnd = i;
                }
            }
            for (AttrTest test : attrTests) {
                if (!regionEquals(tag, localStart, nameEnd, test.name())) continue;
                if (test.value() == null || (hasValue && regionEquals(tag, vStart, vEnd, test.value()))) return true;
            }
        }
        return false;
    }

    /** Removes the most recently opened element from the selection stack. */
    private void pop()
    {
        if (depth != 0 && matchStack[--depth]) matchDepth--;
    }

    /**
     * Records a newly opened element.
     * @param matched whether its start tag matched a selection rule
     */
    private void push(final boolean matched)
    {
        if (depth == matchStack.length) matchStack = Arrays.copyOf(matchStack, depth * 2);
        matchStack[depth++] = matched;
        if (matched) matchDepth++;
    }
}

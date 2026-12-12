/*
 * Alix, A Lucene Indexer for XML documents.
 * 
 * Copyright 2026 Frédéric Glorieux <frederic.glorieux@fictif.org> & Unige
 * Copyright 2016 Frédéric Glorieux <frederic.glorieux@fictif.org>
 * Copyright 2009 Pierre Dittgen <pierre@dittgen.org> 
 *                Frédéric Glorieux <frederic.glorieux@fictif.org>
 *
 * Alix is a java library to index and search XML text documents
 * with Lucene https://lucene.apache.org/core/
 * including linguistic expertness for French,
 * available under Apache license.
 * 
 * Alix has been started in 2009 under the javacrim project
 * https://sf.net/projects/javacrim/
 * for a java course at Inalco  http://www.er-tim.fr/
 * Alix continues the concepts of SDX under another licence
 * «Système de Documentation XML»
 * 2000-2010  Ministère de la culture et de la communication (France), AJLSM.
 * http://savannah.nongnu.org/projects/sdx/
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.github.oeuvres.alix.lucene.analysis;

import static com.github.oeuvres.alix.lucene.analysis.tokenattributes.TokenFlags.*;

import java.io.IOException;
import java.util.Collection;
import java.util.Objects;
import java.util.TreeSet;

import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.FlagsAttribute;
import org.apache.lucene.util.BytesRef;
import org.apache.lucene.util.automaton.Automata;
import org.apache.lucene.util.automaton.CharacterRunAutomaton;

import com.github.oeuvres.alix.util.Char;

/**
 * Marks unrecognized tokens failing lexical acceptability tests.
 *
 * <p>Recognized tokens are exempt. Unrecognized capitalized spellings must
 * consist of Unicode Latin letters (excluding script letters), combining marks,
 * and lexical separators. They are exempt from the French suffix and length
 * constraints, but isolated unrecognized letters and runs of the same letter
 * are not lexical names. Lowercase candidates retain the existing Latin suffix and
 * prefix tests. No spelling is repaired or split.</p>
 *
 * <p>The filter reads a shared reversed-suffix automaton directly from the
 * token buffer, then checks the remaining prefix with {@link Char#isLatin(char)}.
 * Suffix letters are validated at compilation time. Input is expected to be
 * normalized upstream. No token is removed or rewritten; only the
 * {@code NONWORD} bit is updated. Downstream filters decide whether to retain
 * the token.</p>
 */
public final class NonwordFilter extends TokenFilter
{
    /** Minimum length of an unrecognized, noncapitalized token. */
    private static final int MIN_LENGTH = 4;

    /** Shared deterministic automaton of reversed Latin suffixes. */
    private final CharacterRunAutomaton automaton;

    /** Current token spelling. */
    private final CharTermAttribute termAtt = addAttribute(CharTermAttribute.class);

    /** Recognition and acceptability flags. */
    private final FlagsAttribute flagsAtt = addAttribute(FlagsAttribute.class);

    /**
     * Creates a nonword annotation filter using a shared suffix automaton.
     *
     * @param input upstream recognized and normalized token stream
     * @param automaton automaton produced by {@link #compile(Collection)}
     * @throws NullPointerException if either argument is null
     */
    public NonwordFilter(final TokenStream input, final CharacterRunAutomaton automaton)
    {
        super(Objects.requireNonNull(input, "input"));
        this.automaton = Objects.requireNonNull(automaton, "automaton");
    }

    /**
     * Compiles a list of ordinary written suffixes into a deterministic
     * automaton recognizing their reversals. The suffixes must be nonempty
     * BMP Latin letter sequences. Duplicate entries are ignored. Compile
     * once and share the returned automaton among token streams.
     *
     * @param suffixes nonempty collection of suffixes in normal reading order
     * @return shared deterministic character automaton
     * @throws NullPointerException if the collection or an entry is null
     * @throws IllegalArgumentException if the collection is empty or a suffix
     * is empty or contains a non-Latin character
     */
    public static CharacterRunAutomaton compile(final Collection<String> suffixes)
    {
        Objects.requireNonNull(suffixes, "suffixes");
        if (suffixes.isEmpty()) throw new IllegalArgumentException("Empty suffix list");
        final TreeSet<BytesRef> reversed = new TreeSet<>();
        for (final String suffix : suffixes) {
            Objects.requireNonNull(suffix, "suffix");
            if (suffix.isEmpty()) throw new IllegalArgumentException("Empty suffix");
            for (int i = 0; i < suffix.length(); i++) {
                if (!Char.isLatin(suffix.charAt(i))) {
                    throw new IllegalArgumentException("Non-Latin suffix: " + suffix);
                }
            }
            reversed.add(new BytesRef(new StringBuilder(suffix).reverse().toString()));
        }
        return new CharacterRunAutomaton(Automata.makeStringUnion(reversed));
    }

    /**
     * Emits one upstream token and updates only its nonword flag.
     *
     * @return true if a token is available, false at end of stream
     * @throws IOException if the upstream stream cannot advance
     */
    @Override
    public boolean incrementToken() throws IOException
    {
        if (!input.incrementToken()) return false;
        int flags = flagsAtt.getFlags() & ~NONWORD;
        if ((flags & RECOGNIZED) == 0 && !accept(termAtt.buffer(), termAtt.length())) {
            flags |= NONWORD;
        }
        flagsAtt.setFlags(flags);
        return true;
    }

    /**
     * Tests an unrecognized spelling against the alphabet, length and suffix
     * constraints, without allocating or modifying the token buffer.
     *
     * @param buffer token character buffer
     * @param length logical token length
     * @return true if the spelling passes the configured constraints
     */
    private boolean accept(final char[] buffer, final int length)
    {
        if (length == 0) return false;
        final int first = Character.codePointAt(buffer, 0, length);
        if (Character.isUpperCase(first) || Character.isTitleCase(first)) {
            return acceptCapitalized(buffer, length);
        }
        if (length < MIN_LENGTH) return false;
        int state = 0;
        for (int i = length - 1; i >= 0; i--) {
            state = automaton.step(state, buffer[i]);
            if (state < 0) return false;
            if (automaton.isAccept(state)) {
                while (--i >= 0) {
                    if (!isLatinOrInternalHyphen(buffer, i, length) && buffer[i] != ' ') return false;
                }
                return true;
            }
        }
        return false;
    }

    /**
     * Validates an unrecognized capitalized spelling without language-specific
     * graphotactics. Retains dotted initials and abbreviations and internal
     * apostrophes, spaces and hyphens, but rejects numbers, script letters,
     * detached marks and incomplete separators.
     * @param buffer token character buffer
     * @param length logical token length
     * @return true for an admissible capitalized spelling
     */
    private static boolean acceptCapitalized(final char[] buffer, final int length)
    {
        final int first = Character.codePointAt(buffer, 0, length);
        if (length == Character.charCount(first) || repeatedLetter(buffer, length)) return false;
        boolean letter = false;
        for (int i = 0; i < length;) {
            final int c = Character.codePointAt(buffer, i, length);
            i += Character.charCount(c);
            if (isNameLetter(c)) {
                letter = true;
                continue;
            }
            final int type = Character.getType(c);
            if (type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK
                    || type == Character.ENCLOSING_MARK) {
                if (!letter) return false;
                continue;
            }
            if (!letter) return false;
            if (c == '.') {
                if (i == length) return true;
                // A hyphen or space may separate dotted initials: J.-J., J. P.
                if (buffer[i] == '-' || buffer[i] == ' ') i++;
            }
            else if (c != '-' && c != '\u2010' && c != '\u2011' && c != '\''
                    && c != '\u2019' && c != ' ') return false;
            if (i == length || !isNameLetter(Character.codePointAt(buffer, i, length))) return false;
            letter = false;
        }
        return letter;
    }

    /**
     * Tests a Unicode Latin lexical letter, excluding typographical script letters.
     * @param c Unicode code point
     * @return true for an ordinary letter or a lexical apostrophe letter
     */
    private static boolean isNameLetter(final int c)
    {
        return Character.isLetter(c) && Character.UnicodeScript.of(c) == Character.UnicodeScript.LATIN
            && (c > Character.MAX_VALUE
                || (!Char.isSubscript((char)c) && !Char.isSuperscript((char)c)));
    }

    /**
     * Detects a run of four or more identical letters, independent of case.
     * @param buffer token character buffer
     * @param length logical token length
     * @return true for a repeated single-letter run
     */
    private static boolean repeatedLetter(final char[] buffer, final int length)
    {
        final int first = Character.toLowerCase(Character.codePointAt(buffer, 0, length));
        int count = 0;
        for (int i = 0; i < length;) {
            final int c = Character.codePointAt(buffer, i, length);
            if (Character.toLowerCase(c) != first) return false;
            count++;
            i += Character.charCount(c);
        }
        return count >= 4;
    }

    /**
     * Tests a Latin letter or a hyphen joining two Latin letters.
     *
     * @param buffer token character buffer
     * @param index character index to test
     * @param length logical token length
     * @return true for a Latin letter or an internal lexical hyphen
     */
    private static boolean isLatinOrInternalHyphen(final char[] buffer,
        final int index, final int length)
    {
        return Char.isLatin(buffer[index])
            || (buffer[index] == '-' && index > 0 && index < length - 1
                && Char.isLatin(buffer[index - 1]) && Char.isLatin(buffer[index + 1]));
    }
}

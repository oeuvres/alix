package com.github.oeuvres.alix.util;

import java.util.Arrays;
import java.util.Objects;

/**
 * Dictionary-backed lemma lexicon with stable integer identifiers.
 * Surface and lemma forms share a {@link CharsDic}. Lemma mappings use
 * packed (formId, posId) keys; POS lookup is strict and does not fall back
 * implicitly to {@link #ANY_POS}.
 * A dense ordinal-indexed array records whether each form has one or
 * several POS-specific mappings. Concurrent reads are safe only when no
 * thread mutates the lexicon.
 */
public final class LemmaLexicon
{
    /** POS-agnostic mapping id; also indicates no POS-specific mapping. */
    public static final int ANY_POS = 0;

    /** Returned when a lemma mapping is absent. */
    public static final int NO_LEMMA = -1;

    /** Returned by uniquePos when several distinct positive POS ids are attested. */
    public static final int AMBIGUOUS_POS = -1;

    /** Interned storage for both surface forms and lemma forms. */
    private final CharsDic forms;

    /** Mapping from packed (formId, posId) key to lemmaId. */
    private final LongIntMap lemmas;

    /** Positive POS id, ANY_POS, or AMBIGUOUS_POS for each surface ordinal. */
    private int[] uniquePos = new int[16];

    /** Default duplicate policy. */
    private OnDuplicate onDuplicate = OnDuplicate.IGNORE;

    /**
     * Creates a lemma lexicon.
     * @param expectedEntries estimated number of lemma mappings
     */
    public LemmaLexicon(final int expectedEntries)
    {
        final int entries = Math.max(8, expectedEntries);
        final int expectedForms = entries > Integer.MAX_VALUE / 2 ? entries : entries * 2;
        this.forms = new CharsDic(expectedForms);
        this.lemmas = new LongIntMap(entries);
    }

    /**
     * Returns an interned form as a new string, for diagnostics rather than hot paths.
     * @param ord form or lemma id
     * @return form string
     */
    public String asString(final int ord)
    {
        return forms.asString(ord);
    }

    /**
     * Copies an interned form into a character array.
     * @param ord form or lemma id
     * @param dst destination array
     * @param off destination offset
     * @return number of copied characters
     */
    public int copy(final int ord, final char[] dst, final int off)
    {
        return forms.copy(ord, dst, off);
    }

    /**
     * Returns the POS-independent lemma for a form.
     * @param formId form id
     * @return lemma id, or NO_LEMMA
     */
    public int lemmaId(final int formId)
    {
        return lemmaId(formId, ANY_POS);
    }

    /**
     * Returns the lemma for an exact (form, POS) pair, without fallback.
     * @param formId form id
     * @param posId POS id
     * @return lemma id, or NO_LEMMA
     */
    public int lemmaId(final int formId, final int posId)
    {
        if (formId < 0) return NO_LEMMA;
        final int v = lemmas.get(formId, posId);
        return v == lemmas.missingValue() ? NO_LEMMA : v;
    }

    /**
     * Returns the POS-independent lemma.
     * @param form source form
     * @param off start offset
     * @param len number of characters
     * @return lemma id, or NO_LEMMA
     */
    public int lemmaId(final char[] form, final int off, final int len)
    {
        return lemmaId(form, off, len, ANY_POS);
    }

    /**
     * Returns the POS-specific lemma, without fallback.
     * @param form source form
     * @param off start offset
     * @param len number of characters
     * @param posId POS id
     * @return lemma id, or NO_LEMMA
     */
    public int lemmaId(final char[] form, final int off, final int len, final int posId)
    {
        return lemmaId(ord(form, off, len), posId);
    }

    /**
     * Returns the POS-independent lemma.
     * @param form source form
     * @return lemma id, or NO_LEMMA
     */
    public int lemmaId(final CharSequence form)
    {
        return lemmaId(form, ANY_POS);
    }

    /**
     * Returns the POS-specific lemma, without fallback.
     * @param form source form
     * @param posId POS id
     * @return lemma id, or NO_LEMMA
     */
    public int lemmaId(final CharSequence form, final int posId)
    {
        return lemmaId(ord(form), posId);
    }

    /**
     * Returns the POS-independent lemma.
     * @param form source form
     * @param off start offset
     * @param len number of characters
     * @return lemma id, or NO_LEMMA
     */
    public int lemmaId(final CharSequence form, final int off, final int len)
    {
        return lemmaId(form, off, len, ANY_POS);
    }

    /**
     * Returns the POS-specific lemma, without fallback.
     * @param form source form
     * @param off start offset
     * @param len number of characters
     * @param posId POS id
     * @return lemma id, or NO_LEMMA
     */
    public int lemmaId(final CharSequence form, final int off, final int len, final int posId)
    {
        return lemmaId(ord(form, off, len), posId);
    }

    /**
     * Returns the length of an interned form.
     * @param id form or lemma id
     * @return length in UTF-16 code units
     */
    public int length(final int id)
    {
        return forms.len(id);
    }

    /**
     * Returns the maximum interned form length.
     * @return maximum length in UTF-16 code units
     */
    public int maxLength()
    {
        return forms.maxTermLength();
    }

    /**
     * Returns the current duplicate policy.
     * @return duplicate policy
     */
    public OnDuplicate onDuplicate()
    {
        return onDuplicate;
    }

    /**
     * Sets the current duplicate policy.
     * @param policy duplicate policy
     */
    public void onDuplicate(final OnDuplicate policy)
    {
        this.onDuplicate = Objects.requireNonNull(policy, "policy");
    }

    /**
     * Looks up an interned form.
     * @param form source form
     * @param off start offset
     * @param len number of characters
     * @return form id, or CharsDic.NOT_IN_DIC
     */
    public int ord(final char[] form, final int off, final int len)
    {
        return forms.ord(form, off, len);
    }

    /**
     * Looks up an interned form.
     * @param form source form
     * @return form id, or CharsDic.NOT_IN_DIC
     */
    public int ord(final CharSequence form)
    {
        return forms.ord(form);
    }

    /**
     * Looks up an interned form.
     * @param form source form
     * @param off start offset
     * @param len number of characters
     * @return form id, or CharsDic.NOT_IN_DIC
     */
    public int ord(final CharSequence form, final int off, final int len)
    {
        return forms.ord(form, off, len);
    }

    /**
     * Inserts a POS-independent mapping using the current duplicate policy.
     * @param form surface form
     * @param lemma lemma form
     * @return lemma id
     */
    public int put(final CharSequence form, final CharSequence lemma)
    {
        return put(form, ANY_POS, lemma);
    }

    /**
     * Inserts a mapping using the current duplicate policy.
     * @param form surface form
     * @param posId POS id
     * @param lemma lemma form
     * @return lemma id
     */
    public int put(final CharSequence form, final int posId, final CharSequence lemma)
    {
        final int formId = forms.add(form);
        final int lemmaId = forms.add(lemma);
        put(formId, posId, lemmaId);
        return lemmaId;
    }

    /**
     * Inserts a mapping from character arrays using the current duplicate policy.
     * @param form source surface array
     * @param formOff surface offset
     * @param formLen surface length
     * @param posId POS id
     * @param lemma source lemma array
     * @param lemmaOff lemma offset
     * @param lemmaLen lemma length
     * @return lemma id
     */
    public int put(
        final char[] form,
        final int formOff,
        final int formLen,
        final int posId,
        final char[] lemma,
        final int lemmaOff,
        final int lemmaLen)
    {
        final int formId = forms.add(form, formOff, formLen);
        final int lemmaId = forms.add(lemma, lemmaOff, lemmaLen);
        put(formId, posId, lemmaId);
        return lemmaId;
    }

    /**
     * Inserts a mapping between already-interned ids using the current policy.
     * @param formId surface form id
     * @param posId POS id
     * @param lemmaId lemma form id
     */
    public void put(final int formId, final int posId, final int lemmaId)
    {
        put(formId, posId, lemmaId, onDuplicate);
    }

    /**
     * Inserts a mapping between already-interned ids with an explicit policy.
     * POS uniqueness is updated only after a successful insertion or replacement.
     * @param formId surface form id
     * @param posId POS id
     * @param lemmaId lemma form id
     * @param policy duplicate policy
     */
    public void put(final int formId, final int posId, final int lemmaId, final OnDuplicate policy)
    {
        Objects.requireNonNull(policy, "policy");
        checkId(formId, "formId");
        checkId(lemmaId, "lemmaId");
        final long key = LongIntMap.packIntPair(formId, posId);
        switch (policy) {
            case IGNORE:
                lemmas.putIfAbsent(key, lemmaId);
                break;
            case REPLACE:
                lemmas.put(key, lemmaId);
                break;
            case ERROR:
                final int previous = lemmas.putIfAbsent(key, lemmaId);
                if (previous != lemmas.missingValue() && previous != lemmaId) {
                    throw new IllegalArgumentException(
                        "Duplicate lemma mapping: formId=" + formId
                            + " \"" + asString(formId) + "\""
                            + ", posId=" + posId
                            + ", previous lemmaId=" + previous
                            + " \"" + asString(previous) + "\""
                            + ", new lemmaId=" + lemmaId
                            + " \"" + asString(lemmaId) + "\"");
                }
                break;
            default:
                throw new AssertionError(policy);
        }
        recordPos(formId, posId);
    }

    /**
     * Returns the number of interned forms.
     * @return number of forms
     */
    public int size()
    {
        return forms.size();
    }

    /** Shrinks internal storage after bulk loading. */
    public void trimToSize()
    {
        forms.trimToSize();
        lemmas.trimToSize();
        uniquePos = Arrays.copyOf(uniquePos, Math.min(uniquePos.length, forms.size()));
    }

    /**
     * Returns the unique positive POS id registered for a form, in constant time.
     * The POS-independent mapping and nonpositive ids do not contribute.
     * Repeated mappings for the same POS do not introduce ambiguity.
     * @param formId interned surface form id
     * @return positive POS id, ANY_POS if no POS-specific mapping exists,
     *         or AMBIGUOUS_POS if more than one exists
     */
    public int uniquePos(final int formId)
    {
        if (formId < 0 || formId >= uniquePos.length) return ANY_POS;
        return uniquePos[formId];
    }

    /** Duplicate handling policy for lemma mappings. */
    public enum OnDuplicate
    {
        /** Keep the existing mapping. */
        IGNORE,
        /** Replace the existing mapping. */
        REPLACE,
        /** Reject conflicting mappings but accept identical ones. */
        ERROR
    }

    /**
     * Validates an interned ordinal.
     * @param id form or lemma id
     * @param name parameter name
     */
    private void checkId(final int id, final String name)
    {
        if (id < 0 || id >= forms.size()) {
            throw new IllegalArgumentException(name + " out of range: " + id + " (size=" + forms.size() + ")");
        }
    }

    /**
     * Records distinct positive POS ids without scanning the lemma map.
     * @param formId interned surface form id
     * @param posId POS id
     */
    private void recordPos(final int formId, final int posId)
    {
        if (posId <= ANY_POS) return;
        if (formId >= uniquePos.length) {
            final int growth = uniquePos.length + (uniquePos.length >>> 1) + 1;
            uniquePos = Arrays.copyOf(uniquePos, Math.max(formId + 1, growth));
        }
        final int previous = uniquePos[formId];
        if (previous == ANY_POS) uniquePos[formId] = posId;
        else if (previous != posId) uniquePos[formId] = AMBIGUOUS_POS;
    }
}

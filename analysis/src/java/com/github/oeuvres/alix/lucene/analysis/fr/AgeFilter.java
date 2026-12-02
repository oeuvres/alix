package com.github.oeuvres.alix.lucene.analysis.fr;

import static com.github.oeuvres.alix.common.Upos.*;

import java.io.IOException;

import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionLengthAttribute;
import org.apache.lucene.util.AttributeSource;

import com.github.oeuvres.alix.lucene.analysis.CompoundFilterBase;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.LemmaAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;

/**
 * Aggregates French age expressions and Piaget's year-month-day notation.
 *
 * <p>Grammar (brackets indicate optional components):</p>
 * <pre>
 * NUMBER   = non-negative cardinal, normalized by NumberFilter
 * UNIT     = an(s) | année(s) | mois | semaine(s) | jour(s)
 * SIMPLE   = NUMBER UNIT [et demi(e)]
 * COMPOUND = SIMPLE [[et] SIMPLE] (descending units)
 * PIAGET   = YEAR ; MONTH [( DAY )] [an(s) | année(s)]
 * AGE      = COMPOUND | PIAGET
 * RANGE    = [de] ENDPOINT (à | - | – | ou | et) ENDPOINT [ ... ]
 *          | entre ENDPOINT et ENDPOINT
 * ENDPOINT = NUMBER | AGE
 * </pre>
 * <p>YEAR, MONTH and DAY in PIAGET are surface decimal integers, respectively
 * 0–18, 0–11 and 0–31. These bounds cannot disambiguate all numerical lists.
 * Shared units are resolved from the nearest explicit unit to the right;
 * an omitted final unit is accepted only in chronological context at a
 * plausible expression boundary. Bare et is accepted only after a unitless
 * endpoint; ou and et retain their meaning in the canonical form.
 * Ordinary temporal quantities receive NOUNqty and the duration lemma
 * unless conventional age notation or a local age cue establishes NOUNage.
 * Ordinal periods remain ordinary lexical tokens. An isolated spelled-out
 * "un jour" requires an explicit temporal cue.</p>
 * <p>Run after NumberFilter and before contextual POS tagging. Numbers are
 * read preferentially from the lemma, otherwise from the term.
 * Ambiguous numerical lemma candidates supplied by NumberFilter are confirmed
 * only when a complete temporal quantity matches. No ordinary token is changed.
 * Matches do not cross structural boundaries or position gaps; punctuation
 * explicitly present in the grammar is allowed. Only the longest accepted
 * expression at the current position is emitted, with the first position
 * increment, the full source offsets, position length one and either an empty age lemma or the duration dimension.</p>
 * <p>The default analytical mode rounds to weeks below one month, half months
 * below six months, months below twelve months, quarters below two years,
 * half years below four years and years thereafter. Conversion between days
 * and months uses the mean Gregorian month (365.25 / 12 days). Nonzero ages
 * below one month receive at least one week. Ranges round
 * their endpoints independently and collapse when the rounded endpoints
 * coincide. Durations are always exact. Cardinal unit suffixes are invariant
 * plural forms.</p>
 */
public final class AgeFilter extends CompoundFilterBase
{
    /** Maximum buffered tokens, including a failed lookahead. */
    private static final int LOOKAHEAD = 32;
    /** Maximum endpoints, including alternative limits such as 7-8 à 11-12 ans. */
    private static final int MAX_ENDPOINTS = 4;
    /** Mean Gregorian month in days, used only for analytical output. */
    private static final double MONTH_DAYS = 365.25 / 12;

    /** Age units in descending size. */
    private enum Unit
    {
        YEAR("ans", 12), MONTH("mois", 1),
        WEEK("semaines", 7 / MONTH_DAYS), DAY("jours", 1 / MONTH_DAYS);

        final String suffix;
        final double months;

        /**
         * Creates a unit and its conversion factor.
         * @param suffix canonical cardinal suffix
         * @param months unit duration in mean months
         */
        Unit(final String suffix, final double months)
        {
            this.suffix = suffix;
            this.months = months;
        }
    }

    /** Parsed endpoint; a null unit denotes a number awaiting a shared unit. */
    private record Age(int end, String text, String number, Unit unit, double months,
                       boolean simple, boolean notation) {}

    /** A complete replacement, with an exclusive end index. */
    private record Match(int end, String text, boolean chronological) {}

    /** Local lexical evidence, recorded only for already emitted tokens. */
    private enum Cue { OTHER, AGE, SUBJECT, OPEN, STAGE, EXPLAIN, DE, A, DURATION, BOUT }

    private Cue previous = Cue.OTHER;
    private Cue beforePrevious = Cue.OTHER;
    private final PositionIncrementAttribute incAtt = addAttribute(PositionIncrementAttribute.class);

    private final LemmaAttribute lemmaAtt = addAttribute(LemmaAttribute.class);
    private final PosAttribute posAtt = addAttribute(PosAttribute.class);
    private final boolean discretize;

    /**
     * Creates a filter using analytical discretization of recognized ages.
     * @param input upstream numeric token stream
     */
    public AgeFilter(final TokenStream input)
    {
        this(input, true);
    }

    /**
     * Creates a filter with optional analytical age discretization.
     * @param input upstream numeric token stream
     * @param discretize true for rounded analytical ages, false for exact forms
     */
    public AgeFilter(final TokenStream input, final boolean discretize)
    {
        super(input, LOOKAHEAD);
        this.discretize = discretize;
    }

    /**
     * Clears the contextual evidence when the stream is reused.
     * @throws IOException if the input cannot reset
     */
    @Override
    public void reset() throws IOException
    {
        super.reset();
        previous = beforePrevious = Cue.OTHER;
    }

    /**
     * Allows age notation punctuation but not structural events or gaps.
     * @param token buffered token
     * @return true if the token may extend an age expression
     */
    @Override
    protected boolean canJoin(final AttributeSource token)
    {
        final int pos = token.getAttribute(PosAttribute.class).getPos();
        return super.canJoin(token) && pos != PUNCTpara.ordinal() && pos != PUNCTsection.ordinal()
            && pos != PUNCTstruct.ordinal() && pos != PUNCTsent.ordinal() && pos != XML.ordinal();
    }

    /**
     * Recognizes and emits an age or duration at the buffered head.
     * @return true if an age is emitted
     * @throws IOException if lookahead fails
     */
    @Override
    protected boolean compound() throws IOException
    {
        if (!mayStart(at(0))) return false;
        final Match match = match();
        if (match == null) return false;
        merge(match.end, false);
        termAtt.setEmpty().append(match.text);
        lemmaAtt.setEmpty();
        if (match.chronological) {
            posAtt.setPos(NOUNage.ordinal());
        }
        else {
            posAtt.setPos(NOUNqty.ordinal());
            lemmaAtt.append("[durée]");
        }
        previous = beforePrevious = Cue.OTHER;
        lenAtt.setPositionLength(1);
        return true;
    }

    /**
     * Tests whether the current token can begin an age.
     * @param token live or buffered token
     * @return true if age recognition is worth attempting
     */
    @Override
    protected boolean mayStart(final AttributeSource token)
    {
        return token.getAttribute(PositionLengthAttribute.class).getPositionLength() == 1
            && token.getAttribute(PositionIncrementAttribute.class).getPositionIncrement() != 0
            && mayStart(token.getAttribute(CharTermAttribute.class), token.getAttribute(LemmaAttribute.class));
    }

    /**
     * Records local context only after an unmatched token has been emitted.
     * @param attempted whether a match was attempted
     */
    @Override
    protected void unmatched(final boolean attempted)
    {
        final var pos = get(posAtt.getPos());
        if (incAtt.getPositionIncrement() != 1 || pos == null || pos == XML
                || termAtt.length() == 0) {
            previous = beforePrevious = Cue.OTHER;
            return;
        }
        // A clause comma may separate a label or a stage from its explanation.
        if (pos == PUNCTclause && eq(termAtt, ",")
                && (previous == Cue.SUBJECT || previous == Cue.STAGE)) return;
        // Parentheses immediately after a subject label introduce an age.
        if (pos.base() == PUNCT && eq(termAtt, "(")
                && (previous == Cue.SUBJECT || previous == Cue.AGE)) {
            beforePrevious = previous;
            previous = Cue.OPEN;
            return;
        }
        if (pos.base() == PUNCT || pos.base() == SYM) {
            previous = beforePrevious = Cue.OTHER;
            return;
        }
        beforePrevious = previous;
        previous = cue(termAtt);
    }

    /**
     * Recognizes a small set of explicit temporal cues without copying tokens.
     * @param term original lexical form
     * @return cue or OTHER
     */
    private static Cue cue(final CharSequence term)
    {
        if (term.length() == 0) return Cue.OTHER;
        return switch (Character.toLowerCase(term.charAt(0))) {
            case 'à' -> eq(term, "à") ? Cue.A : Cue.OTHER;
            case 'â' -> eq(term, "âge") || eq(term, "âgé") || eq(term, "âgée")
                || eq(term, "âgés") || eq(term, "âgées") ? Cue.AGE : Cue.OTHER;
            case 'a' -> eq(term, "après") || eq(term, "avant") ? Cue.DURATION
                : eq(term, "adulte") || eq(term, "adultes") || eq(term, "adolescent")
                || eq(term, "adolescents") || eq(term, "adolescente")
                || eq(term, "adolescentes") ? Cue.AGE : Cue.OTHER;
            case 'b' -> eq(term, "bébé") || eq(term, "bébés") ? Cue.AGE
                : eq(term, "bout") ? Cue.BOUT : Cue.OTHER;
            case 'c' -> eq(term, "c'est-à-dire") ? Cue.EXPLAIN : Cue.OTHER;
            case 'd' -> eq(term, "de") ? Cue.DE
                : eq(term, "dès") ? Cue.A
                : eq(term, "depuis") || eq(term, "durant") || eq(term, "dans") ? Cue.DURATION : Cue.OTHER;
            case 'e' -> eq(term, "enfant") || eq(term, "enfants") ? Cue.AGE
                : eq(term, "en") ? Cue.DURATION : Cue.OTHER;
            case 'f' -> eq(term, "fille") || eq(term, "filles") || eq(term, "fillette")
                || eq(term, "fillettes") ? Cue.AGE : Cue.OTHER;
            case 'g' -> eq(term, "garçon") || eq(term, "garçons") ? Cue.AGE : Cue.OTHER;
            case 'n' -> eq(term, "nourrisson") || eq(term, "nourrissons") ? Cue.AGE : Cue.OTHER;
            case 'p' -> eq(term, "pendant") || eq(term, "pour") ? Cue.DURATION : Cue.OTHER;
            case 's' -> eq(term, "suj") || eq(term, "suj.") ? Cue.SUBJECT
                : eq(term, "sujet") || eq(term, "sujets") ? Cue.AGE
                : eq(term, "stade") || eq(term, "stades") ? Cue.STAGE : Cue.OTHER;
            case 'v' -> eq(term, "vers") ? Cue.A : Cue.OTHER;
            default -> Cue.OTHER;
        };
    }

    /**
     * Tests explicit age evidence for an expression at the current head.
     * @param start index of the first endpoint (after a possible range prefix)
     * @param a endpoint with a resolved unit
     * @param end exclusive end of the complete expression
     * @return true for notation or local age context
     * @throws IOException if lookahead fails
     */
    private boolean chronological(final int start, final Age a, final int end) throws IOException
    {
        if (a.notation) return true;
        if (at(0).getAttribute(PositionIncrementAttribute.class).getPositionIncrement() != 1) return false;
        // A re-examination a month later is not the subject's age.
        if (is(end, "auparavant") || is(end, "après")
                || (is(end, "plus") && (is(end + 1, "tard") || is(end + 1, "tôt")))) return false;
        if (previous == Cue.DE && (beforePrevious == Cue.AGE || beforePrevious == Cue.SUBJECT)) return true;
        if (start != 0 && (previous == Cue.AGE || previous == Cue.SUBJECT)) return true;
        if (start != 0 && previous == Cue.EXPLAIN && beforePrevious == Cue.STAGE) return true;
        if (start == 0 && (previous == Cue.SUBJECT || previous == Cue.AGE || previous == Cue.OPEN)) return true;
        return start == 0 && previous == Cue.A && (a.unit == Unit.YEAR || a.unit == Unit.MONTH);
    }

    /**
     * Tests a preceding duration cue for an otherwise ambiguous single day.
     * @return true if local context supports a temporal quantity
     * @throws IOException if lookahead fails
     */
    private boolean durationContext() throws IOException
    {
        return at(0).getAttribute(PositionIncrementAttribute.class).getPositionIncrement() == 1
            && (previous == Cue.DURATION || (previous == Cue.DE && beforePrevious == Cue.BOUT));
    }

    /**
     * Tests whether a character sequence begins with a decimal digit.
     * @param text character sequence
     * @return true if the first character is an ASCII digit
     */
    private static boolean digitStart(final CharSequence text)
    {
        return text.length() != 0 && text.charAt(0) >= '0' && text.charAt(0) <= '9';
    }

    /**
     * Compares a character buffer to a literal, ignoring case without allocating.
     * @param text character sequence
     * @param literal lowercase literal
     * @return true if equal ignoring case
     */
    private static boolean eq(final CharSequence text, final String literal)
    {
        if (text.length() != literal.length()) return false;
        for (int i = 0; i < text.length(); i++) {
            if (Character.toLowerCase(text.charAt(i)) != literal.charAt(i)) return false;
        }
        return true;
    }

    /**
     * Tests a literal surface token at a lookahead position.
     * @param index lookahead index
     * @param literal lowercase surface form
     * @return true if the token matches
     * @throws IOException on stream error
     */
    private boolean is(final int index, final String literal) throws IOException
    {
        final AttributeSource token = at(index);
        return token != null && eq(token.getAttribute(CharTermAttribute.class), literal);
    }

    /**
     * Tests the inexpensive necessary conditions for beginning an age.
     * @param term surface form
     * @param lemma lemma annotation
     * @return true if a rule may begin at this token
     */
    private static boolean mayStart(final CharSequence term, final CharSequence lemma)
    {
        if (digitStart(term) || digitStart(lemma)) return true;
        if (term.length() == 0) return false;
        return switch (Character.toLowerCase(term.charAt(0))) {
            case 'd' -> eq(term, "de");
            case 'e' -> eq(term, "entre");
            default -> false;
        };
    }

    /**
     * Reads a bounded unsigned integer from the surface, never the lemma.
     * @param index lookahead index
     * @param max inclusive maximum
     * @return the integer, or -1 if invalid or outside the bound
     * @throws IOException on stream error
     */
    private int bounded(final int index, final int max) throws IOException
    {
        final AttributeSource token = at(index);
        if (token == null) return -1;
        final CharTermAttribute term = token.getAttribute(CharTermAttribute.class);
        if (term.length() == 0 || term.length() > 2) return -1;
        int value = 0;
        for (int i = 0; i < term.length(); i++) {
            final char c = term.charAt(i);
            if (c < '0' || c > '9') return -1;
            value = value * 10 + c - '0';
        }
        return value <= max ? value : -1;
    }

    /**
     * Recognizes one time unit from its surface form.
     * @param index lookahead index
     * @return recognized unit or null
     * @throws IOException on stream error
     */
    private Unit unit(final int index) throws IOException
    {
        final AttributeSource token = at(index);
        if (token == null) return null;
        final CharTermAttribute t = token.getAttribute(CharTermAttribute.class);
        if (eq(t, "an") || eq(t, "ans") || eq(t, "année") || eq(t, "années")) return Unit.YEAR;
        if (eq(t, "mois")) return Unit.MONTH;
        if (eq(t, "semaine") || eq(t, "semaines")) return Unit.WEEK;
        if (eq(t, "jour") || eq(t, "jours")) return Unit.DAY;
        return null;
    }

    /**
     * Recognizes the canonical cardinal representation of a token.
     * Canonical surface numbers and numerical lemmas are accepted.
     * @param index lookahead index
     * @return normalized number or null
     * @throws IOException on stream error
     */
    private String number(final int index) throws IOException
    {
        final AttributeSource token = at(index);
        if (token == null || token.getAttribute(PosAttribute.class).getPos() == ADJord.ordinal()) return null;
        final LemmaAttribute lemma = token.getAttribute(LemmaAttribute.class);
        final CharTermAttribute term = token.getAttribute(CharTermAttribute.class);
        String n = cardinal(lemma);
        if (n == null) n = cardinal(term);
        return n;
    }

    /**
     * Validates a decimal or exact rational cardinal without accepting signs or exponents.
     * @param text candidate number
     * @return normalized number or null
     */
    private static String cardinal(final CharSequence text)
    {
        if (!digitStart(text)) return null;
        boolean separator = false;
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            if (c >= '0' && c <= '9') continue;
            if (separator || i == text.length() - 1 || (c != '.' && c != ',' && c != '/')) return null;
            separator = true;
        }
        final String s = text.toString().replace(',', '.');
        final double v = magnitude(s);
        return Double.isFinite(v) ? s : null;
    }

    /**
     * Converts a validated canonical decimal, rational or half-number to a double.
     * @param n canonical number
     * @return magnitude, or NaN for invalid input
     */
    private static double magnitude(final String n)
    {
        try {
            if (n.endsWith("½")) return Double.parseDouble(n.substring(0, n.length() - 1)) + 0.5;
            final int slash = n.indexOf('/');
            if (slash >= 0) return Double.parseDouble(n.substring(0, slash)) / Double.parseDouble(n.substring(slash + 1));
            return Double.parseDouble(n);
        }
        catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    /**
     * Recognizes an age-notation endpoint or an ordinary temporal quantity/number.
     * @param start start index
     * @param compoundAnd whether et may join components
     * @return endpoint or null
     * @throws IOException on stream error
     */
    private Age age(final int start, final boolean compoundAnd) throws IOException
    {
        return age(start, compoundAnd, false);
    }

    /**
     * Recognizes an endpoint, optionally treating an adjacent leading minus as a range dash.
     * @param start start index
     * @param compoundAnd whether et may join components
     * @param signedDash true if the tokenizer attached the range dash to this number
     * @return endpoint or null
     * @throws IOException on stream error
     */
    private Age age(final int start, final boolean compoundAnd, final boolean signedDash) throws IOException
    {
        final Age piaget = signedDash ? null : piaget(start);
        if (piaget != null) return piaget;
        final String n = signedDash ? dashNumber(start) : number(start);
        if (n == null) return null;
        final Unit u = unit(start + 1);
        if (u == null) return new Age(start + 1, n, n, null, magnitude(n), true, false);
        Age a = simple(start, n, u);
        final int firstEnd = a.end;
        final int next = compoundAnd && is(firstEnd, "et") ? firstEnd + 1 : firstEnd;
        final String n2 = number(next);
        if (n2 == null) return a;
        final Unit u2 = unit(next + 1);
        if (u2 == null || u2.ordinal() <= u.ordinal()) return a;
        final Age b = simple(next, n2, u2);
        return new Age(b.end, a.text + b.text, null, u, a.months + b.months, false, false);
    }

    /**
     * Recognizes an ordinary unit and an optional half-unit suffix.
     * @param start number index
     * @param n canonical number
     * @param u unit
     * @return parsed age
     * @throws IOException on stream error
     */
    private Age simple(final int start, final String n, final Unit u) throws IOException
    {
        int end = start + 2;
        String value = n;
        double v = magnitude(n);
        if (is(end, "et") && (is(end + 1, "demi") || is(end + 1, "demie"))
                && n.indexOf('.') < 0 && n.indexOf('/') < 0) {
            end += 2;
            value += "½";
            v += 0.5;
        }
        return new Age(end, value + u.suffix, value, u, v * u.months, true, false);
    }

    /**
     * Recognizes the surface notation YEAR ; MONTH [(DAY)] [ans].
     * @param start year index
     * @return parsed endpoint or null
     * @throws IOException on stream error
     */
    private Age piaget(final int start) throws IOException
    {
        final int y = bounded(start, 18);
        if (y < 0 || !is(start + 1, ";")) return null;
        final int m = bounded(start + 2, 11);
        if (m < 0) return null;
        int end = start + 3;
        int d = -1;
        if (is(end, "(")) {
            final int candidate = bounded(end + 1, 31);
            if (candidate >= 0 && is(end + 2, ")")) {
                d = candidate;
                end += 3;
            }
        }
        if (unit(end) == Unit.YEAR) end++;
        final String text = y + "ans" + m + "mois" + (d < 0 ? "" : d + "jours");
        return new Age(end, text, null, Unit.YEAR, y * 12 + m + Math.max(0, d) / MONTH_DAYS, false, true);
    }

    /**
     * Reads a signed surface number when its minus is adjacent to the preceding token.
     * Negative numbers separated by whitespace are not interpreted as ranges.
     * @param index number index
     * @return unsigned magnitude or null
     * @throws IOException on stream error
     */
    private String dashNumber(final int index) throws IOException
    {
        if (index == 0) return null;
        final AttributeSource right = at(index);
        final AttributeSource left = at(index - 1);
        if (right == null || left == null) return null;
        final CharTermAttribute t = right.getAttribute(CharTermAttribute.class);
        if (t.length() < 2 || t.charAt(0) != '-') return null;
        if (left.getAttribute(OffsetAttribute.class).endOffset()
                != right.getAttribute(OffsetAttribute.class).startOffset()) return null;
        return cardinal(t.subSequence(1, t.length()));
    }

    /**
     * Finds the longest accepted expression from the queue head.
     * @return accepted replacement or null
     * @throws IOException on stream error
     */
    private Match match() throws IOException
    {
        final boolean between = is(0, "entre");
        final boolean from = is(0, "de");
        final int start = between || from ? 1 : 0;
        final Age a = age(start, !between);
        if (a == null) return null;
        if (is(a.end, "à") || is(a.end, "-") || is(a.end, "–") || is(a.end, "−")
                || is(a.end, "ou") || is(a.end, "et") || dashNumber(a.end) != null) {
            final Match interval = interval(start, between, a);
            if (interval != null) return interval;
        }
        if (start != 0 || a.unit == null) return null;
        final boolean age = chronological(start, a, a.end);
        if (!age && a.simple && a.unit == Unit.DAY && "1".equals(a.number)
                && is(start, "un") && !durationContext()) return null;
        return new Match(a.end, format(a, age && discretize), age);
    }

    /**
     * Parses consecutive explicitly connected endpoints. Keeps the longest complete
     * interval while leaving an incomplete continuation for ordinary analysis.
     * @param start index of the first endpoint
     * @param between true after entre
     * @param first already parsed endpoint
     * @return longest complete interval or null
     * @throws IOException on stream error
     */
    private Match interval(final int start, final boolean between, final Age first) throws IOException
    {
        final Age[] endpoints = new Age[MAX_ENDPOINTS];
        final String[] links = new String[MAX_ENDPOINTS - 1];
        endpoints[0] = first;
        Match best = null;
        for (int i = 1; i < MAX_ENDPOINTS; i++) {
            final Age left = endpoints[i - 1];
            final int connector = left.end;
            final boolean signed = !(between && i == 1) && dashNumber(connector) != null;
            final String link;
            if (between && i == 1) {
                if (!is(connector, "et")) break;
                link = "à";
            }
            else if (is(connector, "à")) link = "à";
            else if (signed || is(connector, "-") || is(connector, "–") || is(connector, "−")) link = "-";
            else if (is(connector, "ou")) link = "ou";
            else if (left.unit == null && is(connector, "et")) link = "et";
            else break;
            final Age right = age(connector + (signed ? 0 : 1), true, signed);
            if (right == null) break;
            endpoints[i] = right;
            links[i - 1] = link;
            final Match candidate = resolveInterval(start, endpoints, links, i + 1);
            if (candidate != null) best = candidate;
        }
        return best;
    }

    /**
     * Resolves omitted units without rewriting the original endpoint records.
     * @param start index of the first endpoint
     * @param endpoints parsed endpoint records
     * @param links explicit connectors
     * @param count number of endpoints in the candidate
     * @return complete interval or null when units or context are insufficient
     * @throws IOException on stream error
     */
    private Match resolveInterval(final int start, final Age[] endpoints, final String[] links,
                                  final int count) throws IOException
    {
        final int end = endpoints[count - 1].end;
        Unit unit = null;
        boolean age = false;
        for (int i = count - 1; i >= 0; i--) {
            if (endpoints[i].unit != null) {
                if (unit == null) unit = endpoints[i].unit;
                age |= chronological(start, endpoints[i], end);
            }
        }
        if (unit == null) return null;
        if (endpoints[count - 1].unit == null && (!age || !terminal(end))) return null;
        final Age[] resolved = new Age[count];
        for (int i = count - 1; i >= 0; i--) {
            final Age a = endpoints[i];
            if (a.unit != null) {
                unit = a.unit;
                resolved[i] = a;
            }
            else {
                resolved[i] = new Age(a.end, a.number + unit.suffix, a.number, unit,
                    a.months * unit.months, true, false);
            }
        }
        final boolean round = age && discretize;
        final String text;
        if (count == 2 && (links[0].equals("à") || links[0].equals("-"))) {
            text = range(resolved[0], resolved[1], round);
        }
        else {
            final String[] values = new String[count];
            for (int i = 0; i < count; i++) values[i] = format(resolved[i], round);
            final StringBuilder buf = new StringBuilder();
            for (int i = 0; i < count - 1; i++) {
                String value = values[i];
                // Suppress a shared unit suffix, but retain each connector.
                for (Unit u : Unit.values()) {
                    if (value.endsWith(u.suffix) && values[i + 1].endsWith(u.suffix)
                            && (round || (resolved[i].simple && resolved[i + 1].simple))) {
                        value = value.substring(0, value.length() - u.suffix.length());
                        break;
                    }
                }
                buf.append(value).append(links[i]);
            }
            text = buf.append(values[count - 1]).toString();
        }
        return new Match(end, text, age);
    }

    /**
     * Tests whether an omitted final unit is plausible, rather than absorbing a
     * different measurement such as 5 mètres or an unrelated following number.
     * @param index token following the last endpoint
     * @return true at end, punctuation, or an explicit approximation
     * @throws IOException on stream error
     */
    private boolean terminal(final int index) throws IOException
    {
        final AttributeSource token = at(index);
        if (token == null) return true;
        final var pos = get(token.getAttribute(PosAttribute.class).getPos());
        return (pos != null && pos.base() == PUNCT)
            || is(index, "environ") || is(index, "approximativement");
    }

    /**
     * Formats a range without changing the order of its endpoints.
     * @param a first endpoint
     * @param b second endpoint
     * @param round whether developmental rounding applies
     * @return canonical interval
     */
    private String range(final Age a, final Age b, final boolean round)
    {
        if (round) {
            final String left = format(a, true);
            final String right = format(b, true);
            if (left.equals(right)) return left;
            for (Unit u : Unit.values()) {
                if (left.endsWith(u.suffix) && right.endsWith(u.suffix)) {
                    return left.substring(0, left.length() - u.suffix.length()) + "-" + right;
                }
            }
            return left + "-" + right;
        }
        if (a.simple && b.simple && a.unit == b.unit) return a.number + "-" + b.text;
        return a.text + "-" + b.text;
    }

    /**
     * Selects exact or rounded output, retaining exact values outside the rounding range.
     * @param a endpoint
     * @param round whether developmental rounding applies
     * @return selected representation
     */
    private String format(final Age a, final boolean round)
    {
        if (!round || !Double.isFinite(a.months) || a.months >= Long.MAX_VALUE / 24.0) return a.text;
        return rounded(a.months);
    }

    /**
     * Formats a non-negative number of half-units.
     * @param twice twice the quantity
     * @return canonical integer or half-integer
     */
    private static String halves(final long twice)
    {
        return Long.toString(twice / 2) + (twice % 2 == 0 ? "" : "½");
    }

    /**
     * Converts a chronological age into the configured developmental bins.
     * @param months age in mean Gregorian months
     * @return discretized age
     */
    private static String rounded(final double months)
    {
        if (months == 0) return "0jours";
        if (months < 1) return Math.max(1, Math.round(months * MONTH_DAYS / 7)) + "semaines";
        final double step = months < 6 ? 0.5 : months < 12 ? 1 : months < 24 ? 3 : months < 48 ? 6 : 12;
        final double m = Math.round(months / step) * step;
        if (m < 24) return halves(Math.round(m * 2)) + "mois";
        return halves(Math.round(m / 6)) + "ans";
    }
}

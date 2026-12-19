package com.github.oeuvres.alix.lucene.query;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.PriorityQueue;

import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.analysis.hunspell.Hunspell;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.MultiTerms;
import org.apache.lucene.index.Term;
import org.apache.lucene.index.Terms;
import org.apache.lucene.index.TermsEnum;
import org.apache.lucene.search.MultiTermQuery;
import org.apache.lucene.search.PrefixQuery;
import org.apache.lucene.search.WildcardQuery;
import org.apache.lucene.util.BytesRef;

import com.github.oeuvres.alix.lucene.query.LexicalQuery.Atom;
import com.github.oeuvres.alix.lucene.query.LexicalQuery.Group;
import com.github.oeuvres.alix.lucene.query.LexicalQuery.Node;
import com.github.oeuvres.alix.lucene.terms.TermLexicon;
import com.github.oeuvres.alix.util.Char;
import com.github.oeuvres.alix.util.WordTokenizer;

/**
 * Interprets a short human expression against a frozen indexed vocabulary.
 * Structural delimiters are recognized before lexical segmentation. Continuous
 * unquoted fragments are searched for the longest indexed multiword expression
 * before clitic splitting and stopword suppression. Quotes designate one exact
 * indexed term; underscores retain the historical multiword notation.
 * Ordinary words preserve the former index-aware Hunspell policy. Wildcards are
 * expanded once, without building any executable Lucene query. The resulting
 * tree can be used by positional, lexical or vector explorers.
 * Calls to {@link #parse(String)} are serialized because the tokenizer and
 * Hunspell instance may be mutable. A parser belongs to one field snapshot.
 */
public final class LexicalQueryParser
{
    /** Maximum retained wildcard matches per leading-case variant. */
    private static final int MAX_EXPANSIONS = 256;

    private final IndexReader reader;
    private final TermLexicon lexicon;
    private final WordTokenizer tokenizer;
    private final Hunspell hunspell;
    private final CharArraySet stopwords;

    /**
     * Creates a parser for one field's frozen reader and vocabulary.
     * @param reader frozen index reader
     * @param lexicon dictionary for that same reader and field
     * @param tokenizer field tokenizer, owned by this parser
     * @param hunspell optional field lemmatizer
     * @param stopwords optional field stopword set
     */
    public LexicalQueryParser(final IndexReader reader, final TermLexicon lexicon,
            final WordTokenizer tokenizer, final Hunspell hunspell, final CharArraySet stopwords)
    {
        this.reader = Objects.requireNonNull(reader);
        this.lexicon = Objects.requireNonNull(lexicon);
        this.tokenizer = Objects.requireNonNull(tokenizer);
        this.hunspell = hunspell;
        this.stopwords = stopwords;
    }

    /**
     * Parses and resolves an expression. Unmatched closing parentheses are ignored;
     * unmatched opening parentheses and quotes extend to the end of the input.
     * Unresolved and filtered words retain their labels and empty term sets.
     * @param queryText original user expression, possibly null
     * @return resolved lexical tree, possibly empty
     * @throws IOException if the indexed dictionary cannot be read
     */
    public synchronized LexicalQuery parse(final String queryText) throws IOException
    {
        final String text = queryText == null ? "" : queryText;
        final ArrayList<Frame> stack = new ArrayList<>();
        stack.add(new Frame(0, new ArrayList<>()));
        int start = 0;
        int i = 0;
        while (i < text.length()) {
            final char c = text.charAt(i);
            if (c != '(' && c != ')' && c != '"') {
                i++;
                continue;
            }
            final Frame frame = stack.get(stack.size() - 1);
            addFragment(text.substring(start, i), frame.children());
            if (c == '(') {
                stack.add(new Frame(i, new ArrayList<>()));
                i++;
            }
            else if (c == ')') {
                i++;
                if (stack.size() > 1) closeGroup(text, i, stack);
            }
            else {
                final int end = text.indexOf('"', i + 1);
                final int limit = end < 0 ? text.length() : end;
                final String form = String.join(" ", tokenizer.tokenizeRaw(text.substring(i + 1, limit)))
                    .replace('_', ' ');
                final int next = end < 0 ? limit : limit + 1;
                if (!form.isBlank()) frame.children().add(resolve(text.substring(i, next), form, true));
                i = next;
            }
            start = i;
        }
        addFragment(text.substring(start), stack.get(stack.size() - 1).children());
        while (stack.size() > 1) closeGroup(text, text.length(), stack);
        return new LexicalQuery(lexicon, group(text, stack.get(0).children(), true));
    }

    /**
     * Resolves a contiguous unquoted fragment, retaining original character ranges.
     * @param text original fragment
     * @param nodes destination group children
     * @throws IOException if wildcard enumeration fails
     */
    private void addFragment(final String text, final List<Node> nodes) throws IOException
    {
        final List<Raw> words = rawWords(text);
        for (int i = 0; i < words.size();) {
            final Raw first = words.get(i);
            final String word = first.form();
            int last = i;
            String best = null;
            if (!hasJoker(word) && word.indexOf('_') < 0) {
                final StringBuilder candidate = new StringBuilder(word);
                for (int j = i + 1; j < words.size(); j++) {
                    final Raw next = words.get(j);
                    if (hasJoker(next.form()) || next.form().indexOf('_') >= 0
                            || !text.substring(words.get(j - 1).end(), next.start()).isBlank()) break;
                    if (!lexicon.hasPrefix(candidate + " ")) break;
                    candidate.append(' ').append(next.form());
                    final String form = candidate.toString();
                    if (lexicon.id(form) > 0) {
                        best = form;
                        last = j;
                    }
                }
            }
            if (best != null) {
                nodes.add(resolve(text.substring(first.start(), words.get(last).end()), best, false));
                i = last + 1;
                continue;
            }
            final String label = text.substring(first.start(), first.end());
            if (isCompound(word) && !hasJoker(word) && lexicon.id(word.replace('_', ' ')) < 0) {
                for (final String part : tokenizer.tokenize(word)) {
                    if (!part.isBlank()) nodes.add(resolve(label, part, false));
                }
            }
            else {
                nodes.add(resolve(label, word, false));
            }
            i++;
        }
    }

    /**
     * Closes the innermost explicit group, preserving its original range.
     * @param text complete user expression
     * @param end exclusive source offset
     * @param stack open groups, including the root
     */
    private void closeGroup(final String text, final int end, final ArrayList<Frame> stack)
    {
        final Frame closed = stack.remove(stack.size() - 1);
        stack.get(stack.size() - 1).children().add(group(text.substring(closed.start(), end), closed.children(), false));
    }

    /**
     * Enumerates a wildcard spelling and retains its most frequent terms.
     * @param pattern one case variant
     * @param ids destination set of indexed ids
     * @return whether the variant exceeded the expansion limit
     * @throws IOException if dictionary enumeration fails
     */
    private boolean expand(final String pattern, final LinkedHashSet<Integer> ids) throws IOException
    {
        final Terms terms = MultiTerms.getTerms(reader, lexicon.field());
        if (terms == null) return false;
        final boolean prefix = pattern.indexOf('?') < 0 && pattern.indexOf('*') == pattern.length() - 1;
        final MultiTermQuery query = prefix
            ? new PrefixQuery(new Term(lexicon.field(), pattern.substring(0, pattern.length() - 1)))
            : new WildcardQuery(new Term(lexicon.field(), pattern));
        final TermsEnum iterator = query.getTermsEnum(terms);
        final Comparator<Hit> order = Comparator.comparingInt(Hit::df)
            .thenComparingLong(Hit::ttf).thenComparing(Comparator.comparingInt(Hit::id).reversed());
        final PriorityQueue<Hit> best = new PriorityQueue<>(MAX_EXPANSIONS, order);
        boolean truncated = false;
        BytesRef bytes;
        while ((bytes = iterator.next()) != null) {
            final int id = lexicon.id(bytes);
            if (id <= 0) continue;
            final Hit hit = new Hit(id, iterator.docFreq(), iterator.totalTermFreq());
            if (best.size() < MAX_EXPANSIONS) best.add(hit);
            else {
                truncated = true;
                if (order.compare(hit, best.peek()) > 0) {
                    best.poll();
                    best.add(hit);
                }
            }
        }
        for (final Hit hit : best) ids.add(hit.id());
        return truncated;
    }

    /**
     * Flips the leading code point's case for wildcard expansion.
     * @param text nonempty wildcard spelling
     * @return opposite-case spelling, or null if unchanged
     */
    private static String flipLeadingCase(final String text)
    {
        final int head = text.codePointAt(0);
        final int other = Character.isUpperCase(head) ? Character.toLowerCase(head) : Character.toUpperCase(head);
        if (other == head) return null;
        return new StringBuilder(text.length()).appendCodePoint(other)
            .append(text, Character.charCount(head), text.length()).toString();
    }

    /**
     * Builds a group with canonical syntax. Explicit parentheses are preserved.
     * Adjacent bare canonical atoms are quoted if they could replay as an MWE.
     * @param label original group expression
     * @param nodes ordered resolved and unresolved nodes
     * @param root whether this is the implicit root group
     * @return immutable group
     */
    private Group group(final String label, final List<Node> nodes, final boolean root)
    {
        final List<String> rendered = new ArrayList<>();
        for (final Node node : nodes) {
            String value = node.queryString();
            if (value.isEmpty()) continue;
            if (root && node instanceof Atom && value.startsWith("(")) value = '(' + value + ')';
            rendered.add(value);
        }
        // A canonical sequence must not accidentally introduce an indexed MWE
        // after punctuation, ignored stopwords or lemmatization are removed.
        for (int i = 0; i < rendered.size(); i++) {
            final String first = rendered.get(i);
            if (!bare(first)) continue;
            final StringBuilder candidate = new StringBuilder(first);
            for (int j = i + 1; j < rendered.size() && bare(rendered.get(j)); j++) {
                if (!lexicon.hasPrefix(candidate + " ")) break;
                candidate.append(' ').append(rendered.get(j));
                if (lexicon.id(candidate.toString()) > 0) {
                    rendered.set(i, quote(first));
                    break;
                }
            }
        }
        final String value = String.join(" ", rendered);
        return new Group(label, root || value.isEmpty() ? value : '(' + value + ')', nodes);
    }

    /**
     * Checks whether a canonical expression is one bare literal.
     * @param word canonical syntax
     * @return whether it is one bare literal
     */
    private static boolean bare(final String word)
    {
        return !word.isEmpty() && word.charAt(0) != '(' && word.charAt(0) != '"' && !hasJoker(word);
    }

    /**
     * Checks for wildcard syntax.
     * @param text normalized expression
     * @return whether it has a wildcard
     */
    private static boolean hasJoker(final String text)
    {
        return text.indexOf('*') >= 0 || text.indexOf('?') >= 0;
    }

    /**
     * Checks whether clitic decomposition may apply.
     * @param text normalized word
     * @return whether the word contains an apostrophe or hyphen
     */
    private static boolean isCompound(final String text)
    {
        return text.indexOf('\'') >= 0 || text.indexOf('-') >= 0;
    }

    /**
     * Renders an indexed form in exact-term syntax.
     * @param text indexed form
     * @return exact-term syntax
     */
    private static String quote(final String text) { return '"' + text + '"'; }

    /**
     * Locates normalized raw words while preserving their source offsets.
     * The French short-text tokenizer uses this same character alphabet, with
     * question mark added here for the existing wildcard syntax.
     * @param text original continuous fragment
     * @return raw words and their UTF-16 ranges
     */
    private List<Raw> rawWords(final String text)
    {
        final List<Raw> words = new ArrayList<>();
        int start = -1;
        final StringBuilder form = new StringBuilder();
        for (int i = 0; i <= text.length(); i++) {
            final char c = i == text.length() ? ' ' : tokenizer.normalizeChar(text.charAt(i));
            if (Char.isToken(c) || c == '*' || c == '?' || c == '.' || c == '[' || c == ']') {
                if (start < 0) start = i;
                form.append(c);
            }
            else if (start >= 0) {
                words.add(new Raw(start, i, form.toString()));
                start = -1;
                form.setLength(0);
            }
        }
        return words;
    }

    /**
     * Resolves one lexical expression by exact match, wildcard or Hunspell.
     * @param label original expression
     * @param word normalized expression
     * @param exact whether literal quoting bypasses linguistic resolution
     * @return atom, including when no indexed term was resolved
     * @throws IOException if wildcard enumeration fails
     */
    private Atom resolve(final String label, final String word, final boolean exact) throws IOException
    {
        final String text = word.replace('_', ' ');
        final int surface = lexicon.id(text);
        if (exact) return literal(label, text, surface, true);
        if (hasJoker(text)) {
            if (text.codePoints().noneMatch(Character::isLetterOrDigit)) {
                return new Atom(label, "", new int[0], false, false, false);
            }
            final LinkedHashSet<Integer> ids = new LinkedHashSet<>();
            boolean truncated = expand(text, ids);
            final String flipped = flipLeadingCase(text);
            if (flipped != null) truncated |= expand(flipped, ids);
            return new Atom(label, word, ids.stream().mapToInt(Integer::intValue).toArray(), false, truncated, true);
        }
        if (stopwords != null && stopwords.contains(text)) {
            return new Atom(label, "", new int[0], false, false, false);
        }
        if ((surface > 0 && isCompound(text)) || hunspell == null || text.indexOf(' ') >= 0) {
            return literal(label, text, surface, false);
        }
        // keep capitalized word like État
        if (surface > 0 && Character.isUpperCase(text.codePointAt(0))) {
            return literal(label, text, surface, false);
        }
        final LinkedHashSet<String> roots = new LinkedHashSet<>(hunspell.getRoots(text));
        if (surface > 0 && roots.contains(text)) {
            return literal(label, text, surface, false);
        }
        final int[] ids = roots.stream().mapToInt(lexicon::id).filter(id -> id > 0).distinct().toArray();
        if (ids.length == 0) return literal(label, text, surface, false);
        if (ids.length == 1) return literal(label, lexicon.form(ids[0]), ids[0], false);
        final String canonical = '(' + String.join(" ", Arrays.stream(ids).mapToObj(lexicon::form)
            .map(LexicalQueryParser::quote).toList()) + ')';
        return new Atom(label, canonical, ids, false, false, false);
    }

    /**
     * Builds a literal resolution, retaining the original label on failure.
     * @param label original expression
     * @param text indexed or candidate form
     * @param id dictionary id, or a negative value when absent
     * @param exact whether quoting was explicitly requested
     * @return resolved atom or unresolved empty atom
     */
    private static Atom literal(final String label, final String text, final int id, final boolean exact)
    {
        final boolean quoted = exact || text.chars().anyMatch(c -> Character.isWhitespace(c)
            || c == '(' || c == ')' || c == '*' || c == '?');
        final String canonical = id <= 0 ? "" : quoted ? quote(text) : text;
        return new Atom(label, canonical, id > 0 ? new int[] {id} : new int[0], exact, false, false);
    }

    /**
     * An open group during parsing.
     * @param start source start
     * @param children mutable children during parsing
     */
    private record Frame(int start, List<Node> children) {}

    /**
     * A wildcard candidate with the statistics used to rank it.
     * @param id dense term id
     * @param df document frequency
     * @param ttf total term frequency
     */
    private record Hit(int id, int df, long ttf) {}

    /**
     * A normalized raw word and its original offsets.
     * @param start source start
     * @param end source end
     * @param form normalized raw word
     */
    private record Raw(int start, int end, String form) {}
}

package com.github.oeuvres.alix.lucene.query;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

import org.apache.lucene.index.Term;
import org.apache.lucene.queries.spans.FieldMaskingSpanQuery;
import org.apache.lucene.queries.spans.SpanNearQuery;
import org.apache.lucene.queries.spans.SpanOrQuery;
import org.apache.lucene.queries.spans.SpanQuery;
import org.apache.lucene.queries.spans.SpanTermQuery;
import org.apache.lucene.util.BytesRefBuilder;

import com.github.oeuvres.alix.lucene.query.LexicalQuery.Atom;
import com.github.oeuvres.alix.lucene.query.LexicalQuery.Group;
import com.github.oeuvres.alix.lucene.query.LexicalQuery.Node;
import com.github.oeuvres.alix.lucene.terms.TermLexicon;

/**
 * Positional interpretations of a resolved {@link LexicalQuery}. Search uses
 * unordered proximity between root children; each explicit group is a lexical
 * union. Comparison uses the union of all pivots, with one independent focus
 * per root child. No lexical analysis, dictionary expansion or scoring occurs
 * here. The original tree is not modified by execution-specific deduplication.
 */
public final class SpanQueryBuilder
{
    /** Prevents instantiation of this stateless builder. */
    private SpanQueryBuilder() {}

    /**
     * Builds the existing unordered span-query semantics.
     * @param query resolved query bound to its dictionary
     * @param slop maximum allowed unmatched token positions
     * @return span query, or null when no usable clause remains
     * @throws IllegalArgumentException if slop is negative
     */
    public static SpanQuery build(final LexicalQuery query, final int slop)
    {
        Objects.requireNonNull(query);
        if (slop < 0) throw new IllegalArgumentException("slop must be >= 0");
        final List<SpanQuery> clauses = new ArrayList<>();
        for (final Node node : distinct(query.root().children())) {
            final SpanQuery clause = union(query.lexicon(), node);
            if (clause != null) clauses.add(clause);
        }
        if (clauses.isEmpty()) return null;
        if (clauses.size() == 1) return clauses.get(0);
        return new SpanNearQuery(clauses.toArray(SpanQuery[]::new), slop, false);
    }

    /**
     * Builds a positional union of all resolved pivots, without requiring
     * proximity between focuses. Each distinct indexed term occurs only once
     * in the span query, even if it belongs to several focuses.
     * @param query resolved query bound to its dictionary
     * @return span union, or null when no usable clause remains
     */
    public static SpanQuery buildUnion(final LexicalQuery query)
    {
        Objects.requireNonNull(query);
        return union(query.lexicon(), query.root());
    }

    /**
     * Returns the distinct lexical focuses of a sole top-level union, retaining
     * one focus per direct child, including nested groups as single unions.
     * @param query resolved lexical expression
     * @return immutable focus nodes; empty if no comparison is implied
     */
    public static List<Node> focuses(final LexicalQuery query)
    {
        final List<Node> clauses = distinct(query.root().children());
        if (clauses.size() != 1 || !(clauses.get(0) instanceof Group group)) return List.of();
        final List<Node> children = distinct(group.children());
        return children.size() >= 2 ? children : List.of();
    }

    /**
     * Returns one independent focus per distinct direct child of the lexical
     * root. An explicit group remains one focus, with the union of its
     * descendant term ids; a resolved atom may also contain several pivots.
     * @param query resolved lexical expression
     * @return immutable focus nodes in query order
     */
    public static List<Node> rootFocuses(final LexicalQuery query)
    {
        Objects.requireNonNull(query);
        return distinct(query.root().children());
    }

    /**
     * Retains distinct canonical clauses for positional execution only.
     * @param nodes ordered children of a group
     * @return usable clauses, preserving order
     */
    private static List<Node> distinct(final List<Node> nodes)
    {
        final LinkedHashMap<String, Node> unique = new LinkedHashMap<>();
        for (final Node node : nodes) {
            final String key = key(node);
            if (!key.isEmpty()) unique.putIfAbsent(key, node);
        }
        return List.copyOf(unique.values());
    }

    /**
     * Tests for a syntactically valid wildcard that resolved to no terms.
     * @param node lexical node
     * @return true if an empty wildcard union must remain a match-none clause
     */
    private static boolean emptyWildcard(final Node node)
    {
        if (node instanceof Atom atom) return atom.wildcard() && atom.termIds().length == 0;
        return ((Group) node).children().stream().anyMatch(SpanQueryBuilder::emptyWildcard);
    }

    /**
     * Normalizes redundant single-child grouping for positional deduplication.
     * Unlike the lexical tree, the positional interpretation does not treat
     * repeated identical clauses as a demand for additional occurrences.
     * @param node lexical node
     * @return canonical positional identity, or an empty string if discarded
     */
    private static String key(final Node node)
    {
        if (node instanceof Atom) return node.queryString();
        final LinkedHashSet<String> children = new LinkedHashSet<>();
        for (final Node child : ((Group) node).children()) {
            final String key = key(child);
            if (!key.isEmpty()) children.add(key);
        }
        if (children.isEmpty()) return "";
        if (children.size() == 1) return children.iterator().next();
        return '(' + String.join(" ", children) + ')';
    }

    /**
     * Translates the lexical union to spans, copying bytes into immutable Terms.
     * @param lexicon dictionary that defines the ids
     * @param node lexical union
     * @return span union, empty wildcard clause, or null for discarded words
     */
    private static SpanQuery union(final TermLexicon lexicon, final Node node)
    {
        final int[] ids = node.termIds();
        if (ids.length == 0) {
            return emptyWildcard(node) ? new FieldMaskingSpanQuery(new SpanOrQuery(), lexicon.field()) : null;
        }
        final BytesRefBuilder bytes = new BytesRefBuilder();
        final SpanQuery[] clauses = new SpanQuery[ids.length];
        for (int i = 0; i < ids.length; i++) {
            clauses[i] = new SpanTermQuery(new Term(lexicon.field(), lexicon.formBytes(ids[i], bytes)));
        }
        return clauses.length == 1 ? clauses[0] : new SpanOrQuery(clauses);
    }
}

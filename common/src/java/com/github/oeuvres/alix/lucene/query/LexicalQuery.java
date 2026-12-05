package com.github.oeuvres.alix.lucene.query;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import com.github.oeuvres.alix.lucene.terms.TermLexicon;

/**
 * A resolved, ordered lexical expression bound to one indexed field and reader
 * snapshot. Groups preserve the user's articulations, without assigning them
 * Boolean, positional or statistical semantics. Term ids are dense ids of the
 * associated {@link TermLexicon}, not Lucene document ids or vector model ids.
 * Original labels and canonical expressions are independent of lexical unions.
 * All arrays returned by this object are defensive copies.
 */
public final class LexicalQuery
{
    /** A node in a resolved lexical expression. */
    public sealed interface Node permits Atom, Group
    {
        /** @return original user expression */
        String label();

        /** @return canonical expression; empty for a suppressed or unresolved node */
        String queryString();

        /** @return sorted distinct positive indexed term ids */
        int[] termIds();

        /** @return whether a bounded wildcard expansion was truncated */
        boolean truncated();
    }

    /**
     * A lexical unit, possibly designating multiple indexed forms. An unresolved
     * or filtered atom retains its original label for diagnostics and future
     * expansion. An unmatched wildcard remains distinguishable from a discarded
     * ordinary word, so positional explorers can preserve match-none semantics.
     */
    public static final class Atom implements Node
    {
        private final String label;
        private final String queryString;
        private final int[] termIds;
        private final boolean exact;
        private final boolean truncated;
        private final boolean wildcard;

        /**
         * Creates an atom from the result of lexical resolution.
         * @param label original expression
         * @param queryString canonical expression
         * @param termIds resolved indexed ids
         * @param exact whether explicitly quoted
         * @param truncated whether expansion exceeded its limit
         * @param wildcard whether the atom is a valid wildcard expression
         */
        Atom(final String label, final String queryString, final int[] termIds,
                final boolean exact, final boolean truncated, final boolean wildcard)
        {
            this.label = Objects.requireNonNull(label);
            this.queryString = Objects.requireNonNull(queryString);
            this.termIds = Arrays.stream(termIds).filter(id -> id > 0).sorted().distinct().toArray();
            this.exact = exact;
            this.truncated = truncated;
            this.wildcard = wildcard;
        }

        /** @return whether the expression was explicitly quoted */
        public boolean exact() { return exact; }

        /** @return original lexical expression */
        @Override
        public String label() { return label; }

        /** @return canonical replayable expression */
        @Override
        public String queryString() { return queryString; }

        /** @return sorted distinct indexed ids, possibly empty */
        @Override
        public int[] termIds() { return termIds.clone(); }

        /** @return whether expansion was truncated */
        @Override
        public boolean truncated() { return truncated; }

        /** @return whether the expression was resolved as a wildcard pattern */
        public boolean wildcard() { return wildcard; }
    }

    /** An ordered group of lexical nodes, including the implicit query root. */
    public static final class Group implements Node
    {
        private final List<Node> children;
        private final String label;
        private final String queryString;
        private final int[] termIds;
        private final boolean truncated;

        /**
         * Constructs a group and computes its lexical union once.
         * @param label original expression, including explicit delimiters
         * @param queryString canonical expression
         * @param children ordered children, including unresolved nodes
         */
        Group(final String label, final String queryString, final List<Node> children)
        {
            this.label = Objects.requireNonNull(label);
            this.queryString = Objects.requireNonNull(queryString);
            this.children = List.copyOf(children);
            this.termIds = this.children.stream().flatMapToInt(node -> Arrays.stream(node.termIds()))
                .sorted().distinct().toArray();
            this.truncated = this.children.stream().anyMatch(Node::truncated);
        }

        /** @return immutable ordered list of children */
        public List<Node> children() { return children; }

        /** @return original group expression */
        @Override
        public String label() { return label; }

        /** @return canonical group expression */
        @Override
        public String queryString() { return queryString; }

        /** @return sorted distinct union of all descendant term ids */
        @Override
        public int[] termIds() { return termIds.clone(); }

        /** @return whether any descendant wildcard was truncated */
        @Override
        public boolean truncated() { return truncated; }
    }

    private final TermLexicon lexicon;
    private final Group root;

    /**
     * Creates a query for the dictionary used during resolution.
     * @param lexicon dictionary of the frozen field
     * @param root implicit root group
     */
    LexicalQuery(final TermLexicon lexicon, final Group root)
    {
        this.lexicon = Objects.requireNonNull(lexicon);
        this.root = Objects.requireNonNull(root);
    }

    /** @return dictionary field name */
    public String field() { return lexicon.field(); }

    /** @return original complete query */
    public String label() { return root.label(); }

    /** @return dictionary that defines the query's term ids */
    public TermLexicon lexicon() { return lexicon; }

    /** @return canonical replayable expression */
    public String queryString() { return root.queryString(); }

    /** @return implicit root, whose children preserve top-level articulations */
    public Group root() { return root; }

    /** @return sorted distinct union of indexed term ids */
    public int[] termIds() { return root.termIds(); }

    /** @return canonical query expression */
    @Override
    public String toString() { return queryString(); }

    /** @return whether any wildcard expansion was truncated */
    public boolean truncated() { return root.truncated(); }
}

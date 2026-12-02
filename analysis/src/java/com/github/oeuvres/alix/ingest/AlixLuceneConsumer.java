package com.github.oeuvres.alix.ingest;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

import javax.xml.XMLConstants;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.document.*;
import org.apache.lucene.index.DocValuesType;
import org.apache.lucene.index.IndexOptions;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.Term;
import org.apache.lucene.util.BytesRef;

import net.sf.saxon.s9api.Axis;
import net.sf.saxon.s9api.QName;
import net.sf.saxon.s9api.XdmNode;
import net.sf.saxon.s9api.XdmNodeKind;

import com.github.oeuvres.alix.lucene.analysis.ParaBoundsFilter;
import com.github.oeuvres.alix.util.Report;
import com.github.oeuvres.alix.util.Report.ReportNull;
import static com.github.oeuvres.alix.common.Names.*;

/**
 * Builds and indexes the Lucene {@link org.apache.lucene.document.Document}s described by one
 * Alix tree, the result of {@code alix.xsl} for one input file.
 *
 * Grammar ({@code alix:} is {@value com.github.oeuvres.alix.common.Names#ALIX_NS}):
 *
 * <pre>{@code
 * <alix:set>              <!-- optional wrapper -->
 *   <alix:book xml:id>    <!-- book document (fields before the first chapter), then one document per chapter -->
 *     <alix:field .../>
 *     <alix:chapter xml:id?>  <!-- default id: bookId-01, bookId-02… -->
 *       <alix:field .../>
 *     </alix:chapter>
 *   </alix:book>
 *   <alix:document xml:id>  <!-- or alix:article: standalone document -->
 *     <alix:field .../>
 *   </alix:document>
 * </alix:set>
 * }</pre>
 *
 * Field forms:
 * - scalar: {@code <alix:field name type value/>}, no inline content;
 * - derived: {@code <alix:field name type="text" source/>}, no inline content, indexed with the
 * text of the base TEXT field named {@code source} in the same document;
 * - content: {@code <alix:field name type>mixed content</alix:field>}, the children written as
 * XML text: element names as produced by the XSLT (namespace declarations dropped), text and
 * attributes escaped, empty elements as {@code <x />}, comments and processing instructions dropped.
 *
 * Synthetic fields: ALIX_ID, ALIX_FILESTEM and ALIX_TYPE on every document, ALIX_BOOKID and ALIX_ORD
 * on chapters.
 *
 * Field mapping by {@code @type}:
 *
 * store:
 * - stored only, under same name.
 *
 * int (unique per document, warn on duplicates; keep first):
 * - IntPoint + StoredField + NumericDocValuesField under same name.
 *
 * category (unique per document, warn on duplicates; keep first):
 * - postings: StringField (stored, not tokenized, no norms) under same name
 * - docvalues: SortedDocValuesField under same name (single-valued; required for sorting)
 *
 * facet (repeatable tags):
 * - postings: StringField (stored, not tokenized, no norms) under same name (fast filtering via postings)
 * - docvalues: SortedSetDocValuesField under same name (for faceting/grouping; not for fast filtering)
 *
 * text:
 * - base text: one field under name, stored and indexed
 * - derived text: indexed (not stored) under name
 * - both carry paragraph bounds as BINARY DocValues under the same name;
 *   text fields must be single-valued per document.
 *
 * All documents of one tree are built before the first is added: an error in the tree adds nothing.
 * They are added one by one with {@link IndexWriter#addDocument(Iterable)}; if adding one fails,
 * those already added for the file are deleted by ALIX_FILESTEM, which {@link IngestConfig} keeps unique.
 */
public final class AlixLuceneConsumer
{
    private static final QName NAME = new QName("name");
    private static final QName ID = new QName("id");
    private static final QName SOURCE = new QName("source");
    private static final QName TYPE = new QName("type");
    private static final QName VALUE = new QName("value");
    private static final QName XML_ID = new QName(XMLConstants.XML_NS_URI, "xml:id");

    private static final FieldType TEXT_INDEXED_TS;
    private static final FieldType TEXT_STORED;

    static {
        FieldType ti = new FieldType();
        ti.setStored(false); // derived fields must not duplicate the stored source
        ti.setTokenized(true);
        ti.setIndexOptions(IndexOptions.DOCS_AND_FREQS_AND_POSITIONS_AND_OFFSETS);
        ti.setDocValuesType(DocValuesType.BINARY);
        ti.freeze();
        TEXT_INDEXED_TS = ti;

        FieldType ts = new FieldType(ti);
        ts.setStored(true);
        ts.freeze();
        TEXT_STORED = ts;
    }

    private final IndexWriter writer;
    private final Report report;
    /** Base TEXT values of the current document by field name, for derived fields. */
    private final HashMap<String, String> baseTexts = new HashMap<>();
    /** Names of text fields already added to the current document. */
    private final HashSet<String> textNames = new HashSet<>();
    /** Field names already given single-valued doc values (category, int) in the current document. */
    private final HashSet<String> singleValued = new HashSet<>();
    /** Reusable buffer for content fields. */
    private final StringBuilder xml = new StringBuilder();

    /**
     * Creates a consumer for one index writer.
     * @param writer destination index writer
     * @param report diagnostics reporter, or null
     */
    public AlixLuceneConsumer(IndexWriter writer, Report report)
    {
        this.writer = Objects.requireNonNull(writer, "writer");
        this.report = (report != null) ? report : ReportNull.INSTANCE;
    }

    /**
     * Indexes all the logical documents of one Alix tree, all or none.
     *
     * @param root     document node (or root element) of the Alix tree
     * @param fileStem value of ALIX_FILESTEM for all documents of the tree
     * @throws IOException              on IndexWriter failure
     * @throws IllegalArgumentException if the tree does not follow the Alix grammar
     */
    public void accept(XdmNode root, String fileStem) throws IOException
    {
        final List<Document> docs = new ArrayList<>();
        final List<XdmNode> tops = (root.getNodeKind() == XdmNodeKind.DOCUMENT) ? elements(root) : List.of(root);
        for (XdmNode top : tops) {
            if (alixName(top).equals("set")) {
                for (XdmNode unit : elements(top)) {
                    unit(unit, fileStem, docs);
                }
            } else {
                unit(top, fileStem, docs);
            }
        }
        int added = 0;
        try {
            for (Document doc : docs) {
                writer.addDocument(doc);
                added++;
            }
        } catch (IOException | RuntimeException e) {
            if (added > 0 && writer.isOpen()) {
                writer.deleteDocuments(new Term(ALIX_FILESTEM, fileStem));
            }
            throw e;
        }
    }

    /** Appends the documents of one alix:book, alix:document or alix:article. */
    private void unit(XdmNode unit, String fileStem, List<Document> docs)
    {
        switch (alixName(unit)) {
            case "book" -> book(unit, fileStem, docs);
            case "document", "article" -> docs.add(document(requiredId(unit), fields(unit), fileStem, ARTICLE, null, 0));
            default -> throw unexpected(unit, unit.getParent());
        }
    }

    /** Appends the book document, then one document per chapter. */
    private void book(XdmNode book, String fileStem, List<Document> docs)
    {
        final String bookId = requiredId(book);
        final List<XdmNode> fields = new ArrayList<>();
        final List<XdmNode> chapters = new ArrayList<>();
        for (XdmNode child : elements(book)) {
            switch (alixName(child)) {
                case "field" -> {
                    if (!chapters.isEmpty()) {
                        throw new IllegalArgumentException(
                                fieldLabel(child.getAttributeValue(NAME)) + " after alix:chapter in alix:book " + bookId);
                    }
                    fields.add(child);
                }
                case "chapter" -> chapters.add(child);
                default -> throw unexpected(child, book);
            }
        }
        docs.add(document(bookId, fields, fileStem, BOOK, null, 0));
        int ord = 0;
        for (XdmNode chapter : chapters) {
            ord++;
            String id = xmlId(chapter);
            if (id == null || id.isBlank()) {
                id = bookId + "-" + padOrdinal(ord);
            }
            docs.add(document(id, fields(chapter), fileStem, CHAPTER, bookId, ord));
        }
    }

    /**
     * Builds one Lucene document: synthetic fields, then declared fields in order, then derived
     * fields, resolved against the base TEXT fields of the same document.
     */
    private Document document(String docId, List<XdmNode> fields, String fileStem, String type, String bookId, int ord)
    {
        final Document doc = new Document();
        singleValued.clear();
        baseTexts.clear();
        textNames.clear();

        doc.add(new StringField(ALIX_ID, docId, Field.Store.YES));
        doc.add(new SortedDocValuesField(ALIX_ID, new BytesRef(docId)));
        add(doc, docId, ALIX_FILESTEM, "category", fileStem);
        add(doc, docId, ALIX_TYPE, "category", type);
        if (bookId != null) {
            add(doc, docId, ALIX_BOOKID, "category", bookId);
            add(doc, docId, ALIX_ORD, "int", Integer.toString(ord));
        }

        final List<XdmNode> derived = new ArrayList<>();
        for (XdmNode field : fields) {
            final String name = requiredAttr(field, NAME, "alix:field");
            final String fieldType = requiredAttr(field, TYPE, fieldLabel(name));
            final String value = blankToNull(field.getAttributeValue(VALUE));
            final String source = blankToNull(field.getAttributeValue(SOURCE));
            if (value != null && source != null) {
                throw new IllegalArgumentException(fieldLabel(name) + ": cannot have both @value and @source");
            }
            if (value == null && source == null) {
                add(doc, docId, name, fieldType, content(field));
                continue;
            }
            for (XdmNode child : field.children()) {
                final XdmNodeKind kind = child.getNodeKind();
                if (kind == XdmNodeKind.ELEMENT || (kind == XdmNodeKind.TEXT && !child.getStringValue().isBlank())) {
                    throw new IllegalArgumentException(fieldLabel(name) + " with "
                            + (value != null ? "@value" : "@source") + " must not have inline content");
                }
            }
            if (value != null) {
                add(doc, docId, name, fieldType, value);
            } else if (fieldType.equals("text")) {
                derived.add(field);
            } else {
                throw new IllegalArgumentException(fieldLabel(name) + ": @source requires @type=\"text\"");
            }
        }

        for (XdmNode field : derived) {
            final String name = field.getAttributeValue(NAME);
            final String source = field.getAttributeValue(SOURCE);
            final String text = baseTexts.get(source);
            if (text == null) {
                report.warn("docId=" + docId + " missing source='" + source
                        + "' for derived text field '" + name + "'");
                continue;
            }
            addText(doc, docId, name, text, false);
        }
        return doc;
    }

    /** Maps one declared or synthetic field to Lucene fields, according to its type. */
    private void add(Document doc, String docId, String name, String fieldType, String value)
    {
        switch (fieldType) {
            case "store" -> {
                doc.add(new StoredField(name, value));
            }

            case "int" -> {
                final int vint;
                try {
                    vint = Integer.parseInt(value);
                } catch (NumberFormatException e) {
                    report.warn("docId=" + docId + " INT '" + name + "': parse error on \"" + value + "\"");
                    return;
                }
                if (!singleValued.add(name)) {
                    report.warn("docId=" + docId + " duplicate INT '" + name + "' (keeping first)");
                    return;
                }
                doc.add(new IntPoint(name, vint));
                doc.add(new StoredField(name, vint));
                doc.add(new NumericDocValuesField(name, vint));
            }

            case "category" -> {
                if (!singleValued.add(name)) {
                    report.warn("docId=" + docId + " duplicate CATEGORY '" + name + "' (keeping first)");
                    return;
                }

                // postings keyword for fast filtering
                doc.add(new StringField(name, value, Field.Store.YES));

                // docvalues for sorting/faceting on category (single-valued)
                // Requires BytesRef => inevitable UTF-8 conversion; value is small.
                doc.add(new SortedDocValuesField(name, new BytesRef(value)));
            }

            case "facet" -> {
                // postings keyword for fast filtering
                doc.add(new StringField(name, value, Field.Store.YES));

                // docvalues set for faceting/grouping
                doc.add(new SortedSetDocValuesField(name, new BytesRef(value)));
            }

            case "text" -> {
                addText(doc, docId, name, value, true);
                baseTexts.put(name, value);
            }

            default -> throw new IllegalArgumentException(fieldLabel(name) + ": invalid @type=\"" + fieldType + "\"");
        }
    }

    /**
     * Adds one existing Alix text field, with paragraph bounds calculated during inversion.
     * Lucene 10.6 consumes the token stream before requesting the binary value.
     * @param doc target document
     * @param docId document identifier for diagnostics
     * @param name text field name
     * @param text exact source string to analyze and optionally store
     * @param stored whether to store the source string
     * @throws IllegalArgumentException if the text field occurs more than once
     */
    private void addText(final Document doc, final String docId, final String name,
        final String text, final boolean stored)
    {
        if (!textNames.add(name)) {
            throw new IllegalArgumentException("docId=" + docId + " duplicate text field '" + name + "'");
        }
        doc.add(new Field(name, stored ? TEXT_STORED : TEXT_INDEXED_TS) {
            private BytesRef bounds;

            /**
             * Returns paragraph bounds after token inversion.
             * @return binary DocValues value
             * @throws IllegalStateException if analysis has not finished
             */
            @Override
            public BytesRef binaryValue()
            {
                if (bounds == null) throw new IllegalStateException("Paragraph bounds not ready: " + name());
                return bounds;
            }

            /**
             * Returns the original text independently of the binary value.
             * @return stored source or null for a derived field
             */
            @Override
            public StoredValue storedValue()
            {
                return stored ? new StoredValue(text) : null;
            }

            /**
             * Wraps the analyzer's reusable components in the final bounds filter.
             * @param analyzer index analyzer
             * @param reuse previous field stream, unused by this wrapper
             * @return final lexical stream with paragraph bounds recording
             */
            @Override
            public TokenStream tokenStream(final Analyzer analyzer, final TokenStream reuse)
            {
                bounds = null;
                return new ParaBoundsFilter(analyzer.tokenStream(name(), text), value -> bounds = value);
            }
        });
    }

    /** Local name of an element in the Alix namespace, or {@code ""} for any other node. */
    private static String alixName(XdmNode node)
    {
        if (node.getNodeKind() != XdmNodeKind.ELEMENT || !ALIX_NS.equals(node.getNodeName().getNamespace()))
            return "";
        return node.getNodeName().getLocalName();
    }

    /** Returns the children of an alix:field written as XML text. */
    private String content(XdmNode field)
    {
        xml.setLength(0);
        for (XdmNode child : field.children()) {
            write(child);
        }
        return xml.toString();
    }

    /** Element children; text, comments and processing instructions between structural elements are ignored. */
    private static List<XdmNode> elements(XdmNode parent)
    {
        final List<XdmNode> list = new ArrayList<>();
        for (XdmNode child : parent.children()) {
            if (child.getNodeKind() == XdmNodeKind.ELEMENT)
                list.add(child);
        }
        return list;
    }

    /** Appends {@code s} to {@link #xml}, escaping {@code & < >} in text, {@code & < "} in attribute values. */
    private void escape(String s, boolean attribute)
    {
        for (int i = 0; i < s.length(); i++) {
            final char c = s.charAt(i);
            switch (c) {
                case '&' -> xml.append("&amp;");
                case '<' -> xml.append("&lt;");
                case '>' -> xml.append(attribute ? ">" : "&gt;");
                case '"' -> xml.append(attribute ? "&quot;" : "\"");
                default -> xml.append(c);
            }
        }
    }

    /**
     * Formats an {@code alix:field} reference for diagnostics.
     *
     * @param name field name, or {@code null} when unavailable
     * @return {@code alix:field}, optionally followed by its {@code name} attribute
     */
    private static String fieldLabel(String name)
    {
        if (name == null || name.isBlank())
            return "alix:field";
        return "alix:field name=\"" + name + "\"";
    }

    /** The alix:field children of a chapter or a standalone document. */
    private static List<XdmNode> fields(XdmNode parent)
    {
        final List<XdmNode> fields = elements(parent);
        for (XdmNode child : fields) {
            if (!alixName(child).equals("field"))
                throw unexpected(child, parent);
        }
        return fields;
    }

    /** Returns {@code null} if the string is null or blank, the string otherwise. */
    private static String blankToNull(String s)
    {
        return (s == null || s.isBlank()) ? null : s;
    }

    /**
     * Zero-pads an ordinal to at least two digits.
     * Values &ge; 100 are returned as-is (not truncated).
     */
    private static String padOrdinal(int n)
    {
        return (n < 10) ? "0" + n : Integer.toString(n);
    }

    /** Non-blank value of a required attribute. */
    private static String requiredAttr(XdmNode element, QName attName, String context)
    {
        final String v = element.getAttributeValue(attName);
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException(context + ": missing required attribute @" + attName);
        }
        return v;
    }

    /** Non-blank {@code xml:id} (or {@code id}) of a book or standalone document. */
    private static String requiredId(XdmNode element)
    {
        final String id = xmlId(element);
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Missing required @xml:id on " + element.getNodeName());
        }
        return id;
    }

    /** Error for an element not allowed at its place. */
    private static IllegalArgumentException unexpected(XdmNode element, XdmNode parent)
    {
        final String where = (parent == null || parent.getNodeKind() == XdmNodeKind.DOCUMENT) ? "root"
                : parent.getNodeName().toString();
        return new IllegalArgumentException("Unexpected element " + element.getNodeName() + " in " + where);
    }

    /** Writes one content node into {@link #xml}. */
    private void write(XdmNode node)
    {
        switch (node.getNodeKind()) {
            case TEXT -> escape(node.getStringValue(), false);
            case ELEMENT -> {
                if (ALIX_NS.equals(node.getNodeName().getNamespace())) {
                    throw new IllegalArgumentException("Alix element " + node.getNodeName() + " inside alix:field content");
                }
                final String name = node.getNodeName().toString();
                xml.append('<').append(name);
                node.axisIterator(Axis.ATTRIBUTE).forEachRemaining(att -> {
                    xml.append(' ').append(att.getNodeName().toString()).append("=\"");
                    escape(att.getStringValue(), true);
                    xml.append('"');
                });
                boolean empty = true;
                for (XdmNode child : node.children()) {
                    final XdmNodeKind kind = child.getNodeKind();
                    if (kind == XdmNodeKind.ELEMENT || kind == XdmNodeKind.TEXT) {
                        empty = false;
                        break;
                    }
                }
                if (empty) {
                    xml.append(" />");
                    return;
                }
                xml.append('>');
                for (XdmNode child : node.children()) {
                    write(child);
                }
                xml.append("</").append(name).append('>');
            }
            default -> {
                /* comments, processing instructions: dropped */ }
        }
    }

    /** {@code xml:id}, or plain {@code id}, or null. */
    private static String xmlId(XdmNode element)
    {
        final String v = element.getAttributeValue(XML_ID);
        return (v != null) ? v : element.getAttributeValue(ID);
    }
}

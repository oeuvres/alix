package com.github.oeuvres.alix.ingest;

import java.io.IOException;
import java.util.HashSet;
import java.util.Objects;

import org.apache.lucene.document.*;
import org.apache.lucene.index.IndexOptions;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.util.BytesRef;
import org.xml.sax.SAXException;

import com.github.oeuvres.alix.ingest.AlixDocument.AlixField;
import com.github.oeuvres.alix.util.Report;
import com.github.oeuvres.alix.util.Report.ReportNull;
import static com.github.oeuvres.alix.common.Names.*;

/**
 * Builds and indexes a Lucene {@link org.apache.lucene.document.Document} from an {@link AlixDocument}.
 *
 * Field mapping:
 *
 * STORE:
 * - stored only, under same name.
 *
 * INT (unique per document, warn on duplicates; keep first):
 * - IntPoint + StoredField + NumericDocValuesField under same name.
 *
 * CATEGORY (unique per document, warn on duplicates; keep first):
 * - postings: StringField (stored, not tokenized, no norms) under same name
 * - docvalues: SortedDocValuesField under same name (single-valued; required for sorting)
 *
 * FACET (repeatable tags):
 * - postings: StringField (stored, not tokenized, no norms) under same name (fast filtering via postings)
 * - docvalues: SortedSetDocValuesField under same name (for faceting/grouping; not for fast filtering)
 *
 * TEXT:
 * - base text (source==null): one field under name, stored and indexed
 * - derived text (source!=null): indexed (not stored) under name, using source text occurrences
 * (all matches if repeated, in any position of the document)
 *
 * Notes:
 * - NumericDocValuesField and SortedDocValuesField allow one value per doc per field name;
 * we enforce “keep first” for INT and CATEGORY.
 * - If a TEXT source field name is repeated, derived fields apply to ALL matching base occurrences
 * (multi-valued Lucene field semantics).
 */
public final class AlixLuceneConsumer implements AlixDocumentConsumer
{

    private static final FieldType TEXT_INDEXED_TS;
    private static final FieldType TEXT_STORED;

    static {
        FieldType ti = new FieldType();
        ti.setStored(false); // derived fields must not duplicate the stored source
        ti.setTokenized(true);
        ti.setIndexOptions(IndexOptions.DOCS_AND_FREQS_AND_POSITIONS_AND_OFFSETS);
        ti.setStoreTermVectors(true);
        ti.setStoreTermVectorPositions(true); // for rails
        ti.setStoreTermVectorOffsets(true); // for highlights
        ti.freeze();
        TEXT_INDEXED_TS = ti;

        FieldType ts = new FieldType(ti);
        ts.setStored(true);
        ts.freeze();
        TEXT_STORED = ts;
    }

    private final IndexWriter writer;
    private final Report report;
    /** Field names already given single-valued doc values (CATEGORY, INT) in the current document. */
    private final HashSet<String> singleValued = new HashSet<>();

    public AlixLuceneConsumer(IndexWriter writer, Report report)
    {
        this.writer = Objects.requireNonNull(writer, "writer");
        this.report = (report != null) ? report : ReportNull.INSTANCE;
    }

    @Override
    public void accept(AlixDocument alixDoc) throws SAXException
    {

        final Document luceneDoc = new Document();

        final String docId = alixDoc.docId();
        if (docId != null && !docId.isBlank()) {
            luceneDoc.add(new StringField(ALIX_ID, docId, Field.Store.YES));
            luceneDoc.add(new SortedDocValuesField(ALIX_ID, new BytesRef(docId)));
        }

        singleValued.clear();

        for (int i = 0; i < alixDoc.fieldCount(); i++) {
            final AlixField alixField = alixDoc.fieldAt(i);
            // can’t reuse char sequence
            final String name = alixField.name;
            final String value = alixField.getValueAsString();

            try {
                switch (alixField.type) {
                    case STORE -> {
                        luceneDoc.add(new StoredField(name, value));
                    }

                    case INT -> {
                        final int vint;
                        try {
                            vint = Integer.parseInt(value);
                        } catch (NumberFormatException e) {
                            report.warn("docId=" + docId + " INT '" + name + "': parse error on \"" + value + "\"");
                            continue;
                        }
                        if (!singleValued.add(name)) {
                            report.warn("docId=" + docId + " duplicate INT '" + name + "' (keeping first)");
                            continue;
                        }
                        luceneDoc.add(new IntPoint(name, vint));
                        luceneDoc.add(new StoredField(name, vint));
                        luceneDoc.add(new NumericDocValuesField(name, vint));
                    }

                    case CATEGORY -> {
                        if (!singleValued.add(name)) {
                            report.warn("docId=" + docId + " duplicate CATEGORY '" + name + "' (keeping first)");
                            continue;
                        }

                        // postings keyword for fast filtering
                        luceneDoc.add(new StringField(name, value, Field.Store.YES));

                        // docvalues for sorting/faceting on category (single-valued)
                        // Requires BytesRef => inevitable UTF-8 conversion; value is small.
                        luceneDoc.add(new SortedDocValuesField(name, new BytesRef(value)));
                    }

                    case FACET -> {
                        // postings keyword for fast filtering
                        luceneDoc.add(new StringField(name, value, Field.Store.YES));

                        // docvalues set for faceting/grouping
                        luceneDoc.add(new SortedSetDocValuesField(name, new BytesRef(value)));
                    }


                    case TEXT -> {
                        if (alixField.source == null) {
                            // Base TEXT: stored and indexed under <name>
                            luceneDoc.add(new Field(name, value, TEXT_STORED));

                            // Word-count/stats design note:
                            // If you need word counts known at analysis time:
                            // - wrap TokenStream with a counting TokenFilter and store counts externally,
                            //   then update docvalues in a second step (IndexWriter.updateDocValues), OR
                            // - run analysis twice (once to count, once to index).
                        } else {
                            // Derived TEXT: apply to ALL matching base sources if repeated
                            int srcCount = 0;
                            for (int j = 0; j < alixDoc.fieldCount(); j++) {
                                AlixField src = alixDoc.fieldAt(j);
                                if (src.type == AlixDocument.FieldType.TEXT
                                        && src.source == null
                                        && alixField.source.equals(src.name))
                                {
                                    srcCount++;
                                    luceneDoc.add(new Field(name, src.getValueAsString(), TEXT_INDEXED_TS));
                                }
                            }
                            if (srcCount == 0) {
                                report.warn("docId=" + docId + " missing source='" + alixField.source
                                        + "' for derived text field '" + name + "'");
                            }
                        }
                    }
                }
            } catch (RuntimeException e) {
                throw new SAXException("Error building Lucene fields from '" + name + "' type=" + alixField.type, e);
            }
        }

        try {
            // updateDocument is expensive
            writer.addDocument(luceneDoc);
        } catch (IOException | RuntimeException e) {
            throw new SAXException("IndexWriter failure on docId=" + docId, e);
        }
    }

}

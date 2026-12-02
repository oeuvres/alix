package com.github.oeuvres.alix.web;

import java.io.IOException;
import java.io.OutputStream;
import java.io.Writer;
import java.util.ResourceBundle;
import java.util.Set;

import org.apache.lucene.document.Document;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.queries.spans.SpanQuery;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.util.FixedBitSet;

import com.github.oeuvres.alix.office.Docx;
import com.github.oeuvres.alix.lucene.LuceneIndex;
import com.github.oeuvres.alix.lucene.snippets.DocxResults;
import com.github.oeuvres.alix.lucene.fluc.FlucNum;
import com.github.oeuvres.alix.lucene.fluc.FlucText;
import com.github.oeuvres.alix.lucene.snippets.ResultsSnippets;
import com.github.oeuvres.alix.lucene.snippets.SnippetHit;
import com.github.oeuvres.alix.lucene.snippets.SnippetScorer;
import com.github.oeuvres.alix.lucene.snippets.DocSnippets;
import com.github.oeuvres.alix.lucene.snippets.SpanWalker;
import com.github.oeuvres.alix.lucene.snippets.TopSnippetCollector;
import com.github.oeuvres.alix.lucene.terms.ThemeTerms;
import com.github.oeuvres.alix.lucene.terms.TermRail;
import com.github.oeuvres.alix.lucene.terms.TermStats;
import com.github.oeuvres.alix.lucene.util.BitsCollectorManager;
import com.github.oeuvres.alix.util.Detagger;
import com.github.oeuvres.alix.util.TopSlot;
import com.github.oeuvres.alix.web.util.HttpPars;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import static com.github.oeuvres.alix.web.Pars.*;
import static com.github.oeuvres.alix.common.Names.ALIX_ID;


/**
 * Full concordance in natural docId order.
 */
public class OpResults extends Op {

    private final Detagger detagger = new Detagger(Set.of("i", "em"));

    @Override
    protected void html(LuceneIndex index, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        ResourceBundle messages = ResourceBundle.getBundle("com.github.oeuvres.alix.common.messages", index.locale());
        final HttpPars pars = (HttpPars) request.getAttribute(ALIX_PARS);
        final MetaUtil meta = (MetaUtil) request.getAttribute(ALIX_META);

        final long t0 = System.currentTimeMillis();

        final Query filterQuery = filterQuery(index, pars, meta);
        final Writer writer = response.getWriter();

        FlucText contentFluc = contentFluc(index, pars, meta);
        // field not found
        if (contentFluc == null) {
            meta.toHtml(writer, pars);
            return;
        }
        
        final String contentFname = pars.getString(FTEXT, index.content());


        final int ctx = pars.getInt(CTX, CTX_RANGE, CTX_DEFAULT, CTX);
        final String docline = pars.getString(DOCLINE, index.docline());
        final int docs = pars.getInt(DOCS, DOCS_RANGE, DOCS_DEFAULT, DOCS);
        // transmit the slop parameter explicitly; cookie may not be transmitted in some contexts
        final int slop = pars.getInt(SLOP, SLOP_RANGE, SLOP_DEFAULT, SLOP);
        final int from = pars.getInt(FROM, 0);

        FixedBitSet bits = null;
        if (filterQuery != null) {
            bits = index.searcher().search(filterQuery, new BitsCollectorManager(index.searcher()));
        }
        final SpanQuery spanQuery = spanQuery(index, pars, meta);



        // Snippet-scoring resources, prepared once.
        // No-query branch only emits article shells: snippet scoring is disabled.
        // Query branches use BM25-weighted term scores for in-document snippet ranking.
        final TermRail rail = contentFluc.termRail();
        final double[] termWeights;
        final int snipLimit;
        if (spanQuery == null) {
            termWeights = new double[0];
            snipLimit = 0;
        } else {
            final TermStats fieldStats = contentFluc.termStats();
            final double idfExp = pars.getDouble(IDFEXP, IDFEXP_DEFAULT, IDFEXP);
            termWeights = fieldStats.termWeights(index.reader(), new ThemeTerms.BM25(idfExp));
            snipLimit = pars.getInt(SNIPPETS, SNIPPETS_RANGE, SNIPPETS_DEFAULT, SNIPPETS);
        }
        
        
        writer.append("<!-- \n");
        meta.toString(writer, pars);
        writer.append("\n-->\n");
        
        StoredFields storedFields = index.reader().storedFields();
        
        // build the snippet scorer
        SnippetScorer snipScore = new SnippetScorer.ThemeWords(rail, termWeights);

        final ResultsSnippets results = new ResultsSnippets(
            writer, 
            storedFields, 
            snipLimit,
            index.locale(),
            snipScore
        ).fieldContent(contentFname)
         .fieldDocline(docline)
         .ctx(ctx)
         .urlTemplate("{docname}?" + pars.queryString(FTEXT, Q, CTX) + "&amp;slop=" + slop);

        // no query, list docs
        if (spanQuery == null) {
            final int rows = pars.getInt(ROWS, ROWS_RANGE, ROWS_DEFAULT, ROWS);
            final TermStats fieldStats = contentFluc.termStats();
            int docCount = 0;
            boolean more = false;
            int docId = from;
            for (; docId < fieldStats.maxDoc(); docId++) {
                if (fieldStats.docWidth(docId) == 0)
                    continue;
                if (bits != null && !bits.get(docId))
                    continue;
                if (docCount >= rows) {
                    more = true;
                    break;
                }
                docCount++;
                results.docOpen(docId, docCount, "result-row");
                results.docClose(docId);
            }
            if (more) {
                writer.append("<p class=\"next-results\"><a data-from=\"").append(String.valueOf(docId))
                        .append("\" name=\"next-results\" href=\"").append("?")
                        .append(pars.queryString(DOCLINE, END, FTEXT, ROWS, START)).append("&amp;from=" + docId)
                        .append("\">…</a></p>\n");
            }
            return;
        }

        DocSnippets snippets = new DocSnippets(DocSnippets.Usage.OFFSETS, slop);
        final SpanWalker walker = new SpanWalker(
            index.searcher(),
            spanQuery,
            snippets,
            filterQuery,
            bits
        );
        int nextDoc = 0;

        final String sort = pars.getString(SORT, DOCS, Set.of(DOCS, SNIPPETS, DATE), SORT);
        // linear walk in docId order
        if (DATE.equals(sort)) {
            writer.append("<p class=\"statshits\">");
            final int hitsCount = walker.hits();
            if (docs < hitsCount) {
                writer.append(String.valueOf(docs)).append("/");
            }
            writer.append(String.valueOf(hitsCount)).append(" textes ").append("</p>\n");
            writer.append("<p class=\"query\">" + meta.get("queryString") + "</p>");
            writer.flush();
            nextDoc = walker.walk(from, docs, results);
        }
        // snippet relevance
        else if (SNIPPETS.equals(sort)) {
            // here, what should be the best API?
            // to have the counts of snippets, we need to loop all docs
            // we need a TopSlot<Snippet> to display to snippets
            final DocSnippets posSnips = new DocSnippets(DocSnippets.Usage.OFFSETS, slop);
            final SpanWalker posWalker = new SpanWalker(
                index.searcher(),
                spanQuery,
                posSnips,
                filterQuery,
                bits
            );

            final TopSnippetCollector topSnips = new TopSnippetCollector(
                docs,      // or rows; name should become "rows" for snippet mode
                ctx,
                snipScore
            );
            posWalker.walk(topSnips);

            writer.append("<p class=\"statshits\">");
            writer.append(String.valueOf(topSnips.hits().length()));
            writer.append(" / ");
            final int snipCount = topSnips.snippetCount();
            writer.append(String.valueOf(snipCount));
            writer.append(" ");
            if (snipCount < 2) {
                writer.append(messages.getString("results.snippets.one"));
            }
            else {
                writer.append(messages.getString("results.snippets"));
            }
            final int docCount = topSnips.docCount();
            writer.append(" (").append(String.valueOf(docCount)).append(" ");
            if (docCount < 2) {
                writer.append(messages.getString("results.docs.one"));
            }
            else {
                writer.append(messages.getString("results.docs"));
            }
            writer.append(")</p>\n");
            writer.append("<p class=\"query\">" + meta.get("queryString") + "</p>");
            writer.flush();
            
            int rank = 0;

            for (TopSlot.Entry<SnippetHit> entry : topSnips.hits()) {
                rank++;
                final SnippetHit hit = entry.value();
                final int docId = hit.docId();
                results.docOpen(docId, rank, "result-snippet");
                results.snippetOpen(hit.snipOrd());
                
                // get all fields, heavy content is needed
                final Document doc = storedFields.document(hit.docId());
                final String content = doc.get(contentFname);

                writer.append("<p>");
                hit.write(
                    writer,
                    detagger,
                    content,
                    ctx
                );
                writer.append("</p>\n");

                results.snippetClose(hit.snipOrd());
                results.docClose(docCount);
            }
        }
        // document relevance
        else {
            final Query query;
            if (filterQuery != null) {
                query = new BooleanQuery.Builder()
                        .add(filterQuery, BooleanClause.Occur.FILTER)
                        .add(spanQuery, BooleanClause.Occur.MUST).build();
            } else {
                query = spanQuery;
            }
            final int hitsCount = index.searcher().count(query);
            final ScoreDoc[] hits = index.searcher().search(query, docs).scoreDocs;

            writer.append("<p class=\"statshits\">");
            if (docs < hitsCount)
                writer.append(String.valueOf(docs)).append("/");
            writer.append(String.valueOf(hitsCount)).append(" ").append(messages.getString("results.docs")).append("</p>\n");
            writer.append("<p class=\"query\">" + meta.get("queryString") + "</p>");
            writer.flush();

            for (ScoreDoc sd : hits) {
                walker.visit(sd.doc);
                // list all snippets in document order
                results.docSnippets(sd.doc, snippets);
            }
        }

        
        if (nextDoc > 0) {
            writer.append("<p class=\"next-results\"><a data-from=\"").append(String.valueOf(nextDoc))
                    .append("\" name=\"next-results\" href=\"").append("?")
                    .append(pars.queryString(Q, SLOP, END, START, CTX, DOCS, FTEXT, DOCLINE))
                    .append("&amp;from=" + nextDoc).append("\">…</a></p>");
        }
        writer.append("<p class=\"statshits\">").append(String.valueOf(System.currentTimeMillis() - t0)).append("ms")
                .append("</p>\n");
    }

    @Override
    protected void page(LuceneIndex index, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        final HttpPars pars = (HttpPars) request.getAttribute(ALIX_PARS);
        final MetaUtil meta = (MetaUtil) request.getAttribute(ALIX_META);


        final Writer writer = response.getWriter();
        writer.write("""
                <!DOCTYPE html>
                <html>
                  <head>
                    <title>Alix, concordance</title>
                    <link rel="stylesheet"
                        href="https://cdnjs.cloudflare.com/ajax/libs/noUiSlider/15.8.1/nouislider.min.css">
                    <style>
                      body {
                        font-family: sans-serif;
                      }
                      .hit a {
                         text-decoration: none;
                         color:inherit;
                      }
                      #slider {
                        display:flex;
                        justify-content: space-between;
                      }
                      #slider input {
                        width: 6ex;
                        text-align: center;
                      }
                      #slider-cell {
                        width: 100%;
                        padding-bottom: 1em;
                      }
                      .noUi-pips-horizontal {
                        height: auto;
                        padding-top: 0;
                      }
                      .noUi-value-sub {
                        color: #000;
                      }
                      #slider-year {
                        margin: 0 0.5em;
                      }
                    </style>
                  </head>
                  <body>
                """);
        // NoUiSlider
        final FlucNum years = index.flucNum(YEAR);
        if (years != null) {
            writer.write("""
                    <div id="slider">
                      <div>
                        <input name="start" id="label-start" autocomplete="hidden" for="search-form"/>
                      </div>
                      <div id="slider-cell">
                        <div id="slider-year"></div>
                      </div>
                      <div>
                        <input name="end" id="label-end" autocomplete="hidden" for="search-form"/>
                      </div>
                    </div>

                      <script
                        src="https://cdnjs.cloudflare.com/ajax/libs/noUiSlider/15.8.1/nouislider.min.js">
                      </script>
                      <script>
                      (function () {
                        // Corpus bounds injected by the server
                        const MIN = %d;
                        const MAX = %d;

                        // Read current URL params to restore slider position
                        const params  = new URLSearchParams(location.search);
                        const initStart = parseInt(params.get('start')) || MIN;
                        const initEnd   = parseInt(params.get('end'))   || MAX;

                        const slider = document.getElementById('slider-year');

                        noUiSlider.create(slider, {
                          start:   [initStart, initEnd],
                          connect: true,
                          step:    1,
                          range:   { min: MIN, max: MAX },
                          format: {
                            to:   v => Math.round(v),
                            from: v => parseInt(v)
                          },
                          // Scale / pips
                          pips: {
                            mode: "steps",
                            density: 3,
                            filter: (value, type) => {
                              // Keep only decade ticks (small) and labels on decades.
                              if (value %% 10 === 0) return 2;
                              if (value %% 5 === 0) return 0;
                              return -1;
                            },
                          },
                        });

                        const labelStart = document.getElementById('label-start');
                        const labelEnd   = document.getElementById('label-end');

                        slider.noUiSlider.on('update', function (values) {
                          labelStart.value = values[0];
                          labelEnd.value   = values[1];
                        });

                        // Submit on release — fires the search
                        slider.noUiSlider.on('change', function (values) {
                          const url = new URLSearchParams(location.search);
                          url.set('start', values[0]);
                          url.set('end',   values[1]);
                          location.search = url.toString();
                        });
                      }());
                      </script>
                    """.formatted((int) years.min(), (int) years.max()));
        }

        writer.write("""
                    <form id="search-form">
                      <textarea name="%s">%s</textarea>
                      <button type="submit" name="%s" value="%s">by date</button>
                      <button type="submit" name="%s" value="%s">by docs</button>
                      <button type="submit" name="%s" value="%s">by snippets</button>
                    </form>
                    <section class="hits">
                """.formatted(Q, pars.getString(Q, ""), SORT, DATE, SORT, DOCS, SORT, SNIPPETS));

        html(index, request, response); // writes the fragment directly into the same response
        writer.write("""
                    </section>
                  </body>
                </html>
                """);
        writer.flush();
    }

    /**
     * Builds the footnote citation for a document. This is a placeholder using
     * the docline and identifier; replace the body with your existing HTML-APA
     * builder. The snippet URL is appended by {@link DocxResults}, so only the
     * bibliographic part belongs here.
     *
     * @param doc          stored document (holds {@code ALIX_ID} and docline)
     * @param doclineField docline field name
     * @return inline HTML fragment, or an empty string
     */
    protected String citationHtml(final Document doc, final String doclineField) {
        final String title = doc.get(doclineField);
        final String name = doc.get(ALIX_ID);
        final StringBuilder sb = new StringBuilder();
        if (title != null) sb.append("<i>").append(title).append("</i>");
        if (name != null) sb.append(" [").append(name).append("]");
        return sb.toString();
    }

    /**
     * Streams a concordance as a docx, reusing the document-relevance ordering
     * of the default HTML branch. A query is required; the template is loaded
     * from the classpath at {@code /templates/template.docx}. Every match of a
     * document is emitted, each snippet carrying an APA footnote.
     *
     * @param index    corpus
     * @param request  request
     * @param response response; its output stream is taken here
     * @param pars     resolved parameters
     * @throws IOException on search or write failure
     */
    protected void docx(
        final LuceneIndex index,
        final HttpServletRequest request,
        final HttpServletResponse response
    ) throws IOException {
        final HttpPars pars = (HttpPars) request.getAttribute(ALIX_PARS);
        final MetaUtil meta = (MetaUtil) request.getAttribute(ALIX_META);

        
        final String contentFname = pars.getString(FTEXT, index.content());
        final FlucText contentFluc = index.flucText(contentFname);
        if (contentFluc == null) {
            response.sendError(404, "unknown text field: " + contentFname);
            return;
        }
        final SpanQuery spanQuery = spanQuery(index, pars, meta);
        if (spanQuery == null) {
            response.sendError(400, "a query is required for docx export");
            return;
        }

        final int ctx = pars.getInt(CTX, CTX_RANGE, CTX_DEFAULT, CTX);
        final int slop = pars.getInt(SLOP, SLOP_RANGE, SLOP_DEFAULT, SLOP);
        final String docline = pars.getString(DOCLINE, index.docline());
        final int docs = pars.getInt(DOCS, DOCS_RANGE, DOCS_DEFAULT, DOCS);
        final Query filterQuery = filterQuery(index, pars, meta);

        final Query query;
        if (filterQuery != null) {
            query = new BooleanQuery.Builder()
                    .add(filterQuery, BooleanClause.Occur.FILTER)
                    .add(spanQuery, BooleanClause.Occur.MUST).build();
        } else {
            query = spanQuery;
        }
        final ScoreDoc[] hits = index.searcher().search(query, docs).scoreDocs;

        response.setHeader("Content-Disposition", "attachment; filename=\"concordance.docx\"");

        final byte[] template = Docx.classpath("/templates/template.docx");
        final DocSnippets snippets = new DocSnippets(DocSnippets.Usage.OFFSETS, slop);
        final SpanWalker walker = new SpanWalker(index.searcher(), spanQuery, snippets, filterQuery);

        try (OutputStream os = response.getOutputStream()) {
            final DocxResults renderer = new DocxResults(
                    template, os, index.reader().storedFields(), detagger, ctx)
                .contentField(contentFname)
                .fieldDocline(docline)
                .urlTemplate("{docname}?" + pars.queryString(FTEXT, Q, CTX) + "&slop=" + slop)
                .citationSupplier(doc -> citationHtml(doc, docline));
            for (final ScoreDoc sd : hits) {
                walker.visit(sd.doc);
                renderer.docSnippets(sd.doc, snippets);
            }
            renderer.close();
        }
    }
    
    protected void csv(
        final LuceneIndex index,
        final HttpServletRequest request,
        final HttpServletResponse response
    ) throws IOException {
        final HttpPars pars = (HttpPars) request.getAttribute(ALIX_PARS);
        final MetaUtil meta = (MetaUtil) request.getAttribute(ALIX_META);
        final SpanQuery spanQuery = spanQuery(index, pars, meta);
        FlucText contentFluc = contentFluc(index, pars, meta);
        TermStats contentStats = contentFluc.termStats();
        StoredFields contentStored = index.reader().storedFields();
        Set<String> contentFields = Set.of("source", ALIX_ID);
        final Writer writer = response.getWriter();
        if (spanQuery == null) { // list all docs
            writer.append("#no\tscore\tdocId\twidth\ttokens\tname\tsource\n");
            int docCount=0;
            for (int docId = 0; docId < contentStats.maxDoc(); docId++) {
                if (contentStats.docWidth(docId) == 0)
                    continue;
                docCount++;
                Document doc = contentStored.document(docId, contentFields);
                writer
                    .append('#')
                    .append(String.valueOf(docCount))
                    .append("\t")
                    .append(String.valueOf(1))
                    .append("\t")
                    .append(String.valueOf(docId))
                    .append("\t")
                    .append(String.valueOf(contentStats.docWidth(docId)))
                    .append("\t")
                    .append(String.valueOf(contentStats.docTokens(docId)))
                    .append("\t")
                    .append(doc.get(ALIX_ID))
                    .append("\t")
                    .append(doc.get("source"))
                    .append("\n")
                ;
            }
            return;
        }
        writer.append(spanQuery.toString()).append("\tscore\tdocId\twidth\ttokens\tname\tsource\n");
        final ScoreDoc[] hits = index.searcher().search(spanQuery, 10_000).scoreDocs;
        int docCount=0;
        for (ScoreDoc sd : hits) {
            docCount++;
            final int docId = sd.doc;
            Document doc = contentStored.document(docId, contentFields);
            writer
                .append('#')
                .append(String.valueOf(docCount))
                .append("\t")
                .append(String.valueOf(sd.score))
                .append("\t")
                .append(String.valueOf(docId))
                .append("\t")
                .append(String.valueOf(contentStats.docWidth(docId)))
                .append("\t")
                .append(String.valueOf(contentStats.docTokens(docId)))
                .append("\t")
                .append(doc.get(ALIX_ID))
                .append("\t")
                .append(doc.get("source"))
                .append("\n")
            ;
        }
    }
}

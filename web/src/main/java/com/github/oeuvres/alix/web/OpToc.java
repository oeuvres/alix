package com.github.oeuvres.alix.web;

import static com.github.oeuvres.alix.common.Names.ALIX_TYPE;
import static com.github.oeuvres.alix.common.Names.CHAPTER;
import static com.github.oeuvres.alix.web.Pars.ALIX_PARS;
import static com.github.oeuvres.alix.web.Pars.DOCNAME;

import java.io.IOException;
import java.util.Set;

import org.apache.lucene.document.Document;

import com.github.oeuvres.alix.lucene.LuceneIndex;
import com.github.oeuvres.alix.web.util.HttpPars;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Serves the stored table of contents of a document as an HTML fragment.
 * Books and standalone articles use {@code toc}; chapters use {@code toclocal}.
 * The stored HTML is returned unchanged.
 */
public class OpToc extends Op
{
    /**
     * Resolves the public document identifier and writes its stored TOC.
     * An existing document without a TOC returns an empty response.
     *
     * @param index target Lucene index
     * @param request servlet request containing the {@code docname} parameter
     * @param response servlet response
     * @throws IOException if reading the index or writing the response fails
     */
    @Override
    protected void html(final LuceneIndex index, final HttpServletRequest request,
            final HttpServletResponse response) throws IOException
    {
        final HttpPars pars = (HttpPars) request.getAttribute(ALIX_PARS);
        final String docName = pars.getString(DOCNAME, null);
        if (docName == null || docName.isBlank()) {
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            return;
        }
        final int docId = AlixServlet.docIdByName(index, docName);
        if (docId < 0) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        final Document docFields = index.reader().storedFields().document(docId, Set.of(ALIX_TYPE, "bookid", "toc"));
        // chapter, get to toc from parent book
        String toc = null;
        if (CHAPTER.equals(docFields.get(ALIX_TYPE))) {
            String bookName = docFields.get("bookid");
            final int bookId = AlixServlet.docIdByName(index, bookName);
            if (bookId < 0) {
                response.setStatus(HttpServletResponse.SC_NOT_FOUND);
                return;
            }
            final Document bookFields = index.reader().storedFields().document(bookId, Set.of("toc"));
            toc = bookFields.get("toc");
        }
        else {
            toc = docFields.get("toc");
        }
        if (toc != null && !toc.isBlank()) {
            response.getWriter().write(toc);
        }
    }
}

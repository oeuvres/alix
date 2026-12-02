package com.github.oeuvres.alix.ingest;

import org.xml.sax.*;

import com.github.oeuvres.alix.util.Dir;

import javax.xml.parsers.*;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Direct ingester for Alix XML files in the Alix namespace.
 *
 * Uses an XMLReader (SAX) and streams events into {@link AlixSaxHandler}, with the same
 * parser security policy as {@link TeiIngester}. A new {@link AlixDocument} is created per input.
 */
public final class AlixXmlIngester
{

    private final SAXParserFactory spf;

    public AlixXmlIngester()
    {
        spf = TeiIngester.newSecureSaxFactory();
    }

    /**
     * Ingests one file; its stem is used as {@code ALIX_FILESTEM}.
     *
     * @param file     Alix XML file
     * @param consumer sink for each completed logical document
     * @throws IOException  on read failure
     * @throws SAXException on malformed XML or invalid Alix grammar
     */
    public void ingest(Path file, AlixDocumentConsumer consumer)
        throws IOException,
        SAXException
    {
        Objects.requireNonNull(file, "file");
        try (InputStream in = new BufferedInputStream(Files.newInputStream(file))) {
            ingest(in, file.toUri().toString(), Dir.stem(file), consumer);
        }
    }

    /**
     * Ingests one stream.
     *
     * @param in       XML input
     * @param systemId optional system id (URI) for relative resolution and diagnostics; may be null
     * @param fileStem value of {@code ALIX_FILESTEM}; {@code "???"} if null or blank
     * @param consumer sink for each completed logical document
     * @throws IOException  on read failure
     * @throws SAXException on malformed XML or invalid Alix grammar
     */
    public void ingest(InputStream in, String systemId, String fileStem, AlixDocumentConsumer consumer)
        throws IOException,
        SAXException
    {
        Objects.requireNonNull(in, "input");
        Objects.requireNonNull(consumer, "consumer");

        final XMLReader xr = newXmlReader();
        xr.setErrorHandler(new StrictErrorHandler());
        xr.setContentHandler(new AlixSaxHandler(new AlixDocument(), consumer, fileStem));

        final InputSource src = new InputSource(in);
        if (systemId != null)
            src.setSystemId(systemId);
        xr.parse(src);
    }

    private XMLReader newXmlReader() throws SAXException
    {
        try {
            XMLReader xr = spf.newSAXParser().getXMLReader();
            TeiIngester.secureXmlReader(xr);
            return xr;
        } catch (ParserConfigurationException e) {
            throw new SAXException("Cannot create SAX parser", e);
        }
    }

    private static final class StrictErrorHandler implements ErrorHandler
    {
        @Override
        public void error(SAXParseException e) throws SAXException
        {
            throw e;
        }

        @Override
        public void fatalError(SAXParseException e) throws SAXException
        {
            throw e;
        }

        @Override
        public void warning(SAXParseException e)
        {
            /* ignore */ }
    }
}

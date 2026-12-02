package com.github.oeuvres.alix.ingest;

import org.xml.sax.SAXException;

/**
 * Sink for each completed logical document emitted by {@link AlixSaxHandler}.
 */
@FunctionalInterface
public interface AlixDocumentConsumer
{
    /**
     * Receives one completed document. The {@link AlixDocument} and its fields are reused
     * after this call returns; copy out what must be retained.
     *
     * @param doc completed document
     * @throws SAXException to abort parsing of the current input
     */
    void accept(AlixDocument doc) throws SAXException;
}

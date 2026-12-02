/*
 * Alix, A Lucene Indexer for XML documents.
 * 
 * Copyright 2009 Pierre Dittgen <pierre@dittgen.org> 
 *                Frédéric Glorieux <frederic.glorieux@fictif.org>
 * Copyright 2016 Frédéric Glorieux <frederic.glorieux@fictif.org>
 *
 * Alix is a java library to index and search XML text documents
 * with Lucene https://lucene.apache.org/core/
 * including linguistic expertness for French,
 * available under Apache license.
 * 
 * Alix has been started in 2009 under the javacrim project
 * https://sf.net/projects/javacrim/
 * for a java course at Inalco  http://www.er-tim.fr/
 * Alix continues the concepts of SDX under another licence
 * «Système de Documentation XML»
 * 2000-2010  Ministère de la culture et de la communication (France), AJLSM.
 * http://savannah.nongnu.org/projects/sdx/
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

/**
 * Ingestion of XML corpora into Lucene indices, under the control of XSLT.
 *
 * <h2>Principle</h2>
 *
 * <p>What goes into the index is decided by XSLT, not by Java. The bundled {@code alix.xsl}
 * (optionally preceded by a corpus {@code prexslt}) transforms each source file into an
 * <em>Alix tree</em>: elements in the Alix namespace
 * ({@value com.github.oeuvres.alix.common.Names#ALIX_NS}) that declare documents and their
 * fields. Java only reads that tree and maps each declared field to Lucene fields by its
 * {@code @type}.</p>
 *
 * <h2>Pipeline</h2>
 *
 * <pre>
 * source file ─SAX─▶ [prexslt] ─▶ alix.xsl ─▶ Alix tree (in memory) ─▶ AlixLuceneConsumer ─▶ IndexWriter
 * </pre>
 *
 * <p>The Alix tree of one file is built in memory (Saxon TinyTree, never serialized), then all
 * its documents are added in one atomic {@code addDocuments} call: a file that fails adds nothing.
 * A file already in the Alix namespace goes through {@code alix.xsl} unchanged when the stylesheet
 * copies such input.</p>
 *
 * <h2>Alix tree</h2>
 *
 * <pre>{@code
 * <alix:set>                <!-- optional wrapper -->
 *   <alix:book xml:id="b">  <!-- one book document (fields before the first chapter) -->
 *     <alix:field .../>
 *     <alix:chapter>        <!-- one document per chapter, default id b-01, b-02… -->
 *       <alix:field .../>
 *     </alix:chapter>
 *   </alix:book>
 *   <alix:document xml:id="d">  <!-- or alix:article: a standalone document -->
 *     <alix:field .../>
 *   </alix:document>
 * </alix:set>
 * }</pre>
 *
 * <p>An {@code alix:field} has a {@code @name} and a {@code @type}
 * ({@code store | int | category | facet | text}), and its value either in {@code @value},
 * or inline (mixed content, stored as XML text), or, for {@code text} only, by {@code @source}:
 * the field is then indexed with the text of the named base text field of the same document.</p>
 *
 * <h2>Classes</h2>
 *
 * <ul>
 *   <li>{@link com.github.oeuvres.alix.ingest.IngestConfig} — reads the corpus configuration:
 *       source globs, exclusions, {@code prexslt}, index root, dictionary lists.</li>
 *   <li>{@link com.github.oeuvres.alix.ingest.TeiIngester} — loops over the files, runs the XSLT
 *       chain, builds the index in {@code <luceneroot>/<name>.tmp}, then
 *       {@link com.github.oeuvres.alix.ingest.TeiIngester#publish(IngestConfig) publish} swaps it
 *       live. An error in one file is reported and ingestion goes on.</li>
 *   <li>{@link com.github.oeuvres.alix.ingest.AlixLuceneConsumer} — reads one Alix tree and
 *       writes its Lucene documents.</li>
 * </ul>
 *
 * <h2>Configuration file</h2>
 *
 * <p>Standard Java {@link java.util.Properties#loadFromXML(java.io.InputStream) XML properties};
 * paths are resolved relative to the config file directory.</p>
 *
 * <pre>{@code
 * <?xml version="1.0" encoding="utf-8" ?>
 * <!DOCTYPE properties SYSTEM "http://java.sun.com/dtd/properties.dtd">
 * <properties>
 *     <!-- corpus id (defaults to config filename stem) -->
 *     <entry key="name">piaget</entry>
 *     <!-- required: source file globs, one per line -->
 *     <entry key="tei">
 *     ../corpus/*.xml
 *     </entry>
 *     <!-- optional: exclude globs -->
 *     <entry key="exclude">
 *     ../corpus/draft_*.xml
 *     </entry>
 *     <!-- optional: XSLT applied before alix.xsl -->
 *     <entry key="prexslt">my-prealix.xsl</entry>
 *     <!-- required: parent directory of Lucene indices -->
 *     <entry key="luceneroot">../lucene</entry>
 *     <!-- optional: one key per IngestConfig.KeyGlob, e.g. -->
 *     <entry key="stopwords">my-stop.csv</entry>
 * </properties>
 * }</pre>
 *
 * <h2>Minimal usage</h2>
 *
 * <pre>{@code
 * Report rep = new ReportConsole();
 * IngestConfig cfg = IngestConfig.load(Path.of("corpus.xml"), rep);
 * TeiIngester ingester = new TeiIngester(rep);
 * Path staged = ingester.ingest(cfg, new IndexWriterConfig(new FrenchAnalyzer()));
 * // add sidecars to staged if needed, then
 * ingester.publish(cfg);
 * }</pre>
 *
 * @see com.github.oeuvres.alix.ingest.TeiIngester
 * @see com.github.oeuvres.alix.ingest.IngestConfig
 * @see com.github.oeuvres.alix.ingest.AlixLuceneConsumer
 */
package com.github.oeuvres.alix.ingest;

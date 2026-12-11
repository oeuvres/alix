/*
 * Alix, A Lucene Indexer for XML documents.
 * 
 * Copyright 2009 Pierre Dittgen <pierre@dittgen.org>
 * Frédéric Glorieux <frederic.glorieux@fictif.org>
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
package com.github.oeuvres.alix.lucene.analysis.fr;

import static com.github.oeuvres.alix.lucene.analysis.util.LexiconHelper.CsvHeader.SKIP;
import static com.github.oeuvres.alix.lucene.analysis.util.LexiconHelper.OnDuplicate.REPLACE;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.CharArrayMap;
import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.analysis.DelegatingAnalyzerWrapper;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.Tokenizer;
import org.apache.lucene.util.automaton.CharacterRunAutomaton;

import com.github.oeuvres.alix.ingest.IngestConfig;
import com.github.oeuvres.alix.ingest.IngestConfig.KeyGlob;
import com.github.oeuvres.alix.lucene.analysis.CleanupFilter;
import com.github.oeuvres.alix.lucene.analysis.LemmaFilter;
import com.github.oeuvres.alix.lucene.analysis.MarkupBoundaryFilter;
import com.github.oeuvres.alix.lucene.analysis.MarkupZoneFilter;
import com.github.oeuvres.alix.lucene.analysis.MathVariableFilter;
import com.github.oeuvres.alix.lucene.analysis.MweFilter;
import com.github.oeuvres.alix.lucene.analysis.NonwordFilter;
import com.github.oeuvres.alix.lucene.analysis.NumberFilter;
import com.github.oeuvres.alix.lucene.analysis.PosTagger;
import com.github.oeuvres.alix.lucene.analysis.PosTaggingFilter;
import com.github.oeuvres.alix.lucene.analysis.QuantityFilter;
import com.github.oeuvres.alix.lucene.analysis.ReferenceFilter;
import com.github.oeuvres.alix.lucene.analysis.ReplaceFilter;
import com.github.oeuvres.alix.lucene.analysis.UppercaseFilter;
import com.github.oeuvres.alix.lucene.analysis.MarkupTokenizer;
import com.github.oeuvres.alix.lucene.analysis.MarkupTokenizer.MarkupMode;
import com.github.oeuvres.alix.lucene.analysis.util.LexiconHelper;
import com.github.oeuvres.alix.util.CSVReader;
import com.github.oeuvres.alix.util.CharsMap;
import com.github.oeuvres.alix.util.LemmaLexicon;
import com.github.oeuvres.alix.util.MweLexicon;
import com.github.oeuvres.alix.util.Report;

import opennlp.tools.postag.MutableTagDictionary;
import opennlp.tools.postag.POSModel;

/**
 * French analysis scenario used by Alix.
 *
 * <p>The analyzer owns mutable lexical resources. Expressions loaded through
 * {@link #addExpressions(List)} are compiled with the normalization
 * resources present at call time. Previously compiled expressions are not
 * rebuilt when those resources are modified later. Configure normalization
 * before adding expressions, and complete all MWE additions
 * before freezing the lexicon or starting analysis.</p>
 */
public class FrenchAnalyzer extends DelegatingAnalyzerWrapper
{
    /** OpenNLP POS model resource. */
    private static final String POS_PATH =
        "/com/github/oeuvres/alix/fr/opennlp-fr-ud-gsd-pos-1.3-2.5.4.bin";

    /** Shared immutable POS model. */
    private static final POSModel POS_MODEL =
        LexiconHelper.loadPosModel(FrenchAnalyzer.class, POS_PATH);

    /** UTF-8 resource containing written suffixes and distinct-form counts. */
    private static final String SUFFIX_PATH = "/com/github/oeuvres/alix/fr/suffixes-fr.csv";

    /** Minimum number of distinct inflected spellings supporting an accepted suffix. */
    private static final int SUFFIX_MIN_FORMS = 5;

    /** Shared reversed-suffix automaton, compiled once for this analyzer. */
    private final CharacterRunAutomaton suffixAutomaton;

    /** Diagnostic sink shared by all lexical loading operations. */
    private final Report report;

    /** Shared thread-safe POS decoder for this analyzer. */
    private final PosTagger posTagger;

    /** Markup parsing mode used by every tokenizer created by this analyzer. */
    private final MarkupMode markupMode;

    /** Word2vec analyzer. */
    private final Analyzer word2vec;

    /** Surface-token diagnostic analyzer. */
    private final Analyzer debug;

    /** Tsv analyzer. */
    private final Analyzer tsv;

    /** Canonical indexing analyzer. */
    private final Analyzer canonic;

    /** Analyzer used only to compile MWE lexicon entries. */
    private final Analyzer mweEntryAnalyzer;

    /** Compiler retained for default and corpus-specific MWE declarations. */
    private final VerbalMweCompiler mweCompiler;

    /** Observation-zone analyzer. */
    private final Analyzer observation;

    /** Words with ending dots. */
    public final CharArraySet brevidots;

    /** Multi-word expressions. */
    public final MweLexicon expressions;

    /** Lemma dictionary. */
    public final LemmaLexicon lemmaLexicon;

    /** Shared numerical vocabulary. */
    private final NumberFilter.Lexicon numbers;

    /** Localized reference introducers. */
    private final CharArraySet references;

    /** Case-sensitive unit forms mapped to dimension lemmas. */
    private final CharArrayMap<char[]> quantities;

    /** Surface-form normalization map, applied before linguistic analysis. */
    public final CharsMap normalizer;

    /** Corpus-specific lexical reductions, applied after lemmatization. */
    public final CharsMap reductions;

    /** Proper names protected from lower-casing lemma lookup. */
    public final CharArraySet propn;

    /** Stop-word set. */
    public final CharArraySet stopwords;

    /** Function word set. */
    public final CharArraySet gramwords;

    /** Noise tokens set. */
    public final CharArraySet noisetokens;

    /** Uppercase words protected by the uppercase filter. */
    public final CharArraySet ucwords;

    /** POS constraints loaded from word.csv. Configure before concurrent analysis. */
    public final MutableTagDictionary tagDic;

    /**
     * French words with the shape of a variable, marked as variables only next to an
     * operator: a (avoir), y, and elided clitics separated from their host, as in
     * {@code l'<hi>enfant</hi>}. Case-sensitive. A capital A is not protected: at a sentence
     * start it is À or a variable, never avoir.
     */
    private static final CharArraySet MATH_PROTECT = CharArraySet.unmodifiableSet(new CharArraySet(List.of(
        "a", "y", "Y",
        "c'", "d'", "j'", "l'", "m'", "n'", "s'", "t'",
        "C'", "D'", "J'", "L'", "M'", "N'", "S'", "T'"), false));

    /**
     * Builds a French analyzer with the default lexical resources.
     *
     * @throws IOException if an analyzer resource cannot be initialized
     */
    public FrenchAnalyzer() throws IOException
    {
        this(MarkupMode.XML);
    }

    /**
     * Builds a French analyzer with the default lexical resources and markup mode.
     *
     * @param markupMode markup parsing mode used by the analyzer tokenizers
     * @throws IOException if an analyzer resource cannot be initialized
     */
    public FrenchAnalyzer(final MarkupMode markupMode) throws IOException
    {
        this(markupMode, new Report.ReportConsole());
    }

    /**
     * Builds a French analyzer in XML mode with caller-selected diagnostics.
     * @param report non-null diagnostic sink
     * @throws IOException if an analyzer resource cannot be initialized
     */
    public FrenchAnalyzer(final Report report) throws IOException
    {
        this(MarkupMode.XML, report);
    }

    /**
     * Builds a French analyzer with caller-selected markup mode and diagnostics.
     * @param markupMode markup parsing mode used by the analyzer tokenizers
     * @param report non-null diagnostic sink
     * @throws IOException if an analyzer resource cannot be initialized
     */
    public FrenchAnalyzer(final MarkupMode markupMode, final Report report) throws IOException
    {
        super(PER_FIELD_REUSE_STRATEGY);
        this.report = Objects.requireNonNull(report, "report");
        this.markupMode = (markupMode == null) ? MarkupMode.XML : markupMode;
        suffixAutomaton = loadSuffixAutomaton();
        final FrenchLexicons lexicons = new FrenchLexicons(this.report);

        numbers = lexicons.buildNumberLexicon();
        references = lexicons.buildReferences();
        quantities = lexicons.buildQuantities();
        stopwords = lexicons.buildStopwords();
        gramwords = lexicons.buildGramwords();
        noisetokens = lexicons.buildNoisetokens();
        normalizer = lexicons.buildNormalizer();
        reductions = new CharsMap(2000, false);
        lemmaLexicon = lexicons.buildLemmaLexicon();
        brevidots = lexicons.buildBrevidots();
        propn = lexicons.buildPropn();
        ucwords = lexicons.buildUcwords();
        // tagDic = lexicons.buildTagDictionary();
        // posTagger = new PosTagger(POS_MODEL, tagDic);
        tagDic = null;
        posTagger = new PosTagger(POS_MODEL);
        
        mweEntryAnalyzer = new MweEntryAnalyzer();
        mweCompiler = lexicons.buildMweCompiler(mweEntryAnalyzer);
        expressions = mweCompiler.lexicon();

        canonic = new CanonicAnalyzer();
        word2vec = new Word2vecAnalyzer();
        debug = new DebugAnalyzer();
        tsv = new TsvAnalyzer();
        observation = new ObservationAnalyzer();
    }

    /**
     * Adds abbreviation forms whose final dot must remain attached.
     *
     * @param files CSV files to load
     * @throws IOException if a file cannot be read
     */
    public void addBrevidots(final List<Path> files) throws IOException
    {
        addWords(brevidots, files);
    }

    /**
     * Adds one MWE whose declared form is also its canonical output.
     *
     * <p>The expression is compiled with the normalization resources
     * present when this method is called.</p>
     *
     * @param expression expression to analyze and register
     * @return {@code true} if the analyzed expression contains at least two tokens
     * @throws IOException if analysis fails
     */
    public boolean addExpression(final CharSequence expression) throws IOException
    {
        return addExpression(expression, expression);
    }

    /**
     * Adds one MWE with an explicit canonical output.
     *
     * <p>The expression is compiled with the normalization resources
     * present when this method is called.</p>
     *
     * @param expression expression to analyze and register
     * @param canonical canonical form emitted when the expression is matched
     * @return {@code true} if the analyzed expression contains at least two tokens
     */
    public boolean addExpression(
        final CharSequence expression,
        final CharSequence canonical)
    {
        return mweCompiler.addExpression(expression, "", canonical, report);
    }

    /**
     * Adds MWE files and freezes the expression lexicon.
     *
     * <p>Each entry is compiled with the current normalization resources.
     * Verbal declarations expand only their initial verbal head. Explicit
     * declarations take precedence over generated variants across all files.
     * Call once, after any individual expression additions and before analysis.</p>
     *
     * @param files CSV files to load
     * @throws IOException if a file cannot be read
     */
    public void addExpressions(final List<Path> files) throws IOException
    {
        LexiconHelper.loadFiles(files, report, mweCompiler::loadExpressions);
        expressions.freeze();
    }

    /**
     * Adds gram words.
     *
     * @param files CSV files to load
     * @throws IOException if a file cannot be read
     */
    public void addGramwords(final List<Path> files) throws IOException
    {
        addWords(gramwords, files);
    }

    /**
     * Adds noise tokens.
     *
     * @param files CSV files to load
     * @throws IOException if a file cannot be read
     */
    public void addNoisetokens(final List<Path> files) throws IOException
    {
        addWords(noisetokens, files);
    }

    /**
     * Adds normalization mappings.
     *
     * @param files CSV files to load
     * @throws IOException if a file cannot be read
     */
    public void addNormalizations(final List<Path> files) throws IOException
    {
        LexiconHelper.loadFiles(files, report,
            (csv, rep) -> LexiconHelper.loadMap(normalizer, csv, REPLACE, SKIP, 0, 1, rep));
    }

    /**
     * Adds corpus-specific reductions of canonical lexical forms.
     * The first two columns of each headered CSV or TSV file contain the
     * source and its representative. Later mappings replace earlier ones.
     * Configure before starting analysis.
     *
     * @param files reduction dictionary files in loading order
     * @throws IOException if a file cannot be read
     */
    public void addReductions(final List<Path> files) throws IOException
    {
        LexiconHelper.loadFiles(files, report,
            (csv, rep) -> LexiconHelper.loadMap(reductions, csv, REPLACE, SKIP, 0, 1, rep));
    }

    /**
     * Adds stop words.
     *
     * @param files CSV files to load
     * @throws IOException if a file cannot be read
     */
    public void addStopwords(final List<Path> files) throws IOException
    {
        addWords(stopwords, files);
    }

    /**
     * Adds uppercase words protected by the uppercase filter.
     *
     * @param files CSV files to load
     * @throws IOException if a file cannot be read
     */
    public void addUcwords(final List<Path> files) throws IOException
    {
        addWords(ucwords, files);
    }

    /**
     * Builds a French analyzer in XML mode using the corpus configuration.
     * Loads only the lexical resources needed by this analyzer and compiles
     * corpus-specific expressions last, after surface normalization and
     * tokenization resources have been configured. The statistical stopword
     * set includes corpus-specific gramwords and noise tokens. Hunspell
     * sidecars are handled separately by the ingester.
     *
     * @param config resolved corpus configuration
     * @param report diagnostic sink, or null to suppress diagnostics
     * @return configured analyzer, to be closed by the caller
     * @throws IOException if a lexical resource cannot be loaded
     * @throws NullPointerException if config is null
     */
    public static FrenchAnalyzer build(final IngestConfig config, final Report report)
        throws IOException
    {
        Objects.requireNonNull(config, "config");
        final FrenchAnalyzer analyzer = new FrenchAnalyzer(
            report == null ? Report.ReportNull.INSTANCE : report);
        try {
            analyzer.addBrevidots(config.files(KeyGlob.BREVIDOTS));
            analyzer.addUcwords(config.files(KeyGlob.UCWORDS));
            analyzer.addNormalizations(config.files(KeyGlob.NORMALIZATIONS));
            analyzer.addReductions(config.files(KeyGlob.REDUCTIONS));
            analyzer.addGramwords(config.files(KeyGlob.GRAMWORDS));
            analyzer.addNoisetokens(config.files(KeyGlob.NOISETOKENS));
            analyzer.addStopwords(config.files(KeyGlob.STOPWORDS));
            analyzer.addStopwords(config.files(KeyGlob.GRAMWORDS));
            analyzer.addStopwords(config.files(KeyGlob.NOISETOKENS));
            analyzer.addExpressions(config.files(KeyGlob.EXPRESSIONS));
            return analyzer;
        }
        catch (IOException | RuntimeException e) {
            analyzer.close();
            throw e;
        }
    }

    /**
     * Returns the current stopwords for this analyzer.
     * @return current stop-word set
     */
    public CharArraySet stopwords()
    {
        return stopwords;
    }

    /**
     * Adds first-column words from headered CSV files.
     * @param set target lexical set
     * @param files files in loading order
     * @throws IOException if a file cannot be opened or closed
     */
    private void addWords(final CharArraySet set, final List<Path> files) throws IOException
    {
        LexiconHelper.loadFiles(files, report,
            (csv, rep) -> LexiconHelper.loadSet(set, csv, 0, SKIP, rep));
    }

    /**
     * Selects the analyzer used for a field.
     *
     * @param fieldName field name
     * @return analyzer assigned to the field
     */
    @Override
    protected Analyzer getWrappedAnalyzer(final String fieldName)
    {
        if (fieldName.equals("tsv")) {
            return tsv;
        }
        if (fieldName.startsWith("obs")) {
            return observation;
        }
        if (fieldName.startsWith("word2vec")) {
            return word2vec;
        }
        if (fieldName.startsWith("debug")) {
            return debug;
        }
        return canonic;
    }

    /**
     * Builds the canonical filter chain for running text.
     *
     * @param stream upstream token stream
     * @return final canonical token stream
     */
    private TokenStream canonicChain(TokenStream stream)
    {
        stream = new MarkupBoundaryFilter(stream);
        stream = new MathVariableFilter(stream, MATH_PROTECT, ucwords);
        stream = new FrenchCliticSplitFilter(stream);
        stream = new ReplaceFilter(stream, normalizer);
        stream = new NumberFilter(stream, numbers);
        stream = new AgeFilter(stream);
        stream = new ReferenceFilter(stream, references);
        stream = new QuantityFilter(stream, quantities);
        stream = new UppercaseFilter(stream, ucwords, 4);
        stream = new MweFilter(stream, expressions);
        stream = new PosTaggingFilter(stream, posTagger);
        stream = new LemmaFilter(stream, lemmaLexicon, propn);
        if (reductions.size() != 0) {
            stream = new ReplaceFilter(stream, reductions, ReplaceFilter.Mode.LEMMA);
        }
        stream = new NonwordFilter(stream, suffixAutomaton);
        return stream;
    }

    /**
     * Loads suffixes supported by at least the configured number of distinct
     * inflected forms and compiles the shared automaton.
     *
     * @return shared automaton recognizing reversed suffixes
     * @throws IOException if the resource is missing, invalid or unreadable
     */
    private CharacterRunAutomaton loadSuffixAutomaton() throws IOException
    {
        try (CSVReader csv = new CSVReader(FrenchAnalyzer.class, SUFFIX_PATH)) {
            final List<String> suffixes = LexiconHelper.loadForms(
                csv, SKIP, 0, 1, SUFFIX_MIN_FORMS, report);
            return NonwordFilter.compile(suffixes);
        }
        catch (UncheckedIOException | IllegalArgumentException e) {
            throw new IOException("Cannot load suffix resource: " + SUFFIX_PATH, e);
        }
    }

    /**
     * Analyzer for vertical lemmatisation, lemmatize, but keep function words.
     */
    public class TsvAnalyzer extends Analyzer
    {
        /** Creates the diagnostic TSV analyzer. */
        public TsvAnalyzer()
        {
            super();
        }

        /**
         * Builds the TSV stream without final token exclusion.
         * @param fieldName field name
         * @return reusable token-stream components
         */
        @Override
        protected TokenStreamComponents createComponents(final String fieldName)
        {
            final Tokenizer tokenizer = new MarkupTokenizer(brevidots, markupMode);
            TokenStream ts = tokenizer;
            ts = new MarkupZoneFilter(
                ts,
                "@ana='noindex' | bibl | biblStruct | formula | head | listBibl | table | teiHeader",
                MarkupZoneFilter.Mode.EXCLUDE
            );
            ts = canonicChain(ts);
            return new TokenStreamComponents(tokenizer, ts);
        }
    }

    /**
     * Analyzer for word2vec, lemmatize, but keep function words
     * (useful to separate words by pos)
     */
    public class Word2vecAnalyzer extends Analyzer
    {
        /** Creates the Word2Vec training analyzer. */
        public Word2vecAnalyzer()
        {
            super(PER_FIELD_REUSE_STRATEGY);
        }

        /**
         * Builds the Word2Vec training stream.
         * @param fieldName field name
         * @return reusable token-stream components
         */
        @Override
        protected TokenStreamComponents createComponents(final String fieldName)
        {
            final Tokenizer tokenizer = new MarkupTokenizer(brevidots, markupMode);
            TokenStream stream = tokenizer;
            stream = new MarkupZoneFilter(
                stream,
                "@ana='noindex' | bibl | biblStruct | formula | head | label | listBibl | table | teiHeader | @ana='noindex' ",
                MarkupZoneFilter.Mode.EXCLUDE
            );
            stream = canonicChain(stream);
            stream = new CleanupFilter(stream, fieldName, noisetokens, null); // keep function words
            return new TokenStreamComponents(tokenizer, stream);
        }
    }

    /**
     * Analyzer for canonical French indexing fields.
     */
    public class CanonicAnalyzer extends Analyzer
    {
        /**
         * Builds a canonical analyzer.
         */
        public CanonicAnalyzer()
        {
            super(PER_FIELD_REUSE_STRATEGY);
        }

        /**
         * Creates the canonical analysis chain.
         *
         * @param fieldName field name
         * @return reusable token-stream components
         */
        @Override
        protected TokenStreamComponents createComponents(final String fieldName)
        {
            final Tokenizer tokenizer = new MarkupTokenizer(brevidots, markupMode);
            TokenStream stream = canonicChain(tokenizer);
            stream = new CleanupFilter(stream, fieldName, noisetokens, gramwords);
            return new TokenStreamComponents(tokenizer, stream);
        }
    }

    /**
     * Surface-token analyzer retaining punctuation and symbols for diagnostics.
     */
    public class DebugAnalyzer extends Analyzer
    {
        /** Creates the surface-token diagnostic analyzer. */
        public DebugAnalyzer()
        {
            super(PER_FIELD_REUSE_STRATEGY);
        }

        /**
         * Creates the surface-token diagnostic stream.
         * @param fieldName field name
         * @return reusable token-stream components
         */
        @Override
        protected TokenStreamComponents createComponents(final String fieldName)
        {
            final Tokenizer tokenizer = new MarkupTokenizer(brevidots, markupMode);
            TokenStream stream = tokenizer;
            stream = new MarkupZoneFilter(
                    stream,
                "bibl | formula | head | listBibl | note | table | teiHeader",
                MarkupZoneFilter.Mode.EXCLUDE
            );
            stream = new FrenchCliticSplitFilter(stream);
            stream = new MarkupBoundaryFilter(stream);
            return new TokenStreamComponents(tokenizer, stream);
        }
    }

    /**
     * Analyzer used to compile plain-text MWE declarations and verbal forms.
     *
     * <p>Only lexical segmentation and normalization are applied. Numerical
     * aggregation, uppercase cleanup, POS tagging and lemmatization are omitted.
     * Unconditional lemma aliases would introduce false matches for fixed
     * expressions, such as de faire for de fait.
     * Verbal inflections are supplied separately by the MWE compiler.</p>
     */
    private final class MweEntryAnalyzer extends Analyzer
    {
        /**
         * Creates the MWE-entry compilation chain.
         *
         * @param fieldName synthetic field name supplied by the loader
         * @return reusable token-stream components
         */
        @Override
        protected TokenStreamComponents createComponents(final String fieldName)
        {
            final Tokenizer tokenizer = new MarkupTokenizer(brevidots, MarkupMode.TEXT);
            TokenStream stream = tokenizer;
            stream = new FrenchCliticSplitFilter(stream);
            stream = new ReplaceFilter(stream, normalizer);
            return new TokenStreamComponents(tokenizer, stream);
        }
    }

    /**
     * Analyzer restricted to TEI observation zones.
     */
    public class ObservationAnalyzer extends Analyzer
    {
        /**
         * Builds an observation analyzer.
         */
        public ObservationAnalyzer()
        {
            super();
        }

        /**
         * Creates the observation-zone analysis chain.
         *
         * @param fieldName field name
         * @return reusable token-stream components
         */
        @Override
        protected TokenStreamComponents createComponents(final String fieldName)
        {
            final Tokenizer tokenizer = new MarkupTokenizer(brevidots, markupMode);
            TokenStream ts = tokenizer;
            ts = new MarkupZoneFilter(
                ts,
                "@data-tei-type=\"observation\"",
                MarkupZoneFilter.Mode.INCLUDE
            );
            ts = canonicChain(ts);
            return new TokenStreamComponents(tokenizer, ts);
        }
    }
}

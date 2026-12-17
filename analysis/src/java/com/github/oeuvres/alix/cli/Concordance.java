package com.github.oeuvres.alix.cli;

import java.io.IOException;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.regex.Matcher;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.xml.transform.Templates;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.stream.StreamSource;

import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.FlagsAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;

import com.github.oeuvres.alix.common.Upos;
import com.github.oeuvres.alix.ingest.IngestConfig;
import com.github.oeuvres.alix.lucene.analysis.fr.FrenchAnalyzer;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.LemmaAttribute;
import com.github.oeuvres.alix.lucene.analysis.tokenattributes.PosAttribute;
import com.github.oeuvres.alix.util.Report;
import com.github.oeuvres.alix.util.Report.ReportConsole;

import static com.github.oeuvres.alix.lucene.analysis.tokenattributes.TokenFlags.NONWORD;

/**
 * Interactive KWIC concordance of the corpus TSV analyzer, without an index.
 * Queries match literal analyzer output; snippets preserve XML markup.
 */
public final class Concordance
{
    private static final int LIMIT = 1000;
    private static final int CONTEXT = 60;
    private static final String CYAN = "\033[36m";
    private static final String YELLOW = "\033[1;33m";
    private static final String RESET = "\033[0m";
    private static final Pattern QUERY = Pattern.compile(
        "(?:(form|lemma|pos):)?(?:\"([^\"]+)\"|([^\\s/\"]+))(?:/([^\\s/\"]+))?(?=\\s|$)");

    /** One literal query alternative. */
    private record Query(String field, String value, Upos pos)
    {
        /**
         * Tests a token against this alternative.
         * @param form analyzed surface
         * @param lemma canonical term
         * @param tag actual POS
         * @return whether the token matches
         */
        boolean matches(String form, String lemma, Upos tag)
        {
            return (pos == null || tag.isA(pos)) && (field.equals("pos")
                || value.equals(field.equals("form") ? form : lemma));
        }
    }

    /** Resume position: zero-based file and emitted token ordinal. */
    private record Cursor(int file, long token) {}

    /** Prevents construction of this utility. */
    private Concordance() {}

    /**
     * Opens the configured corpus and reads interactive queries from standard input.
     * @param args corpus configuration XML path
     * @throws IOException if reading or analysis fails
     */
    public static void main(final String[] args) throws IOException
    {
        if (args.length != 1) {
            System.err.println("Usage: Concordance config.xml");
            return;
        }
        final Report report = new ReportConsole();
        final IngestConfig config = IngestConfig.load(Path.of(args[0]).toAbsolutePath().normalize(), report);
        final Templates stylesheet = loadStylesheet(config);
        final TreeSet<Path> unique = new TreeSet<>();
        for (Path path : config.teiFiles) unique.add(path.toRealPath());
        final List<Path> files = new ArrayList<>(unique);
        final BufferedReader console = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        int from = 0;
        Cursor next = null;
        List<Query> previous = null;
        System.out.println(files.size() + " files. :from N, :next, empty line to exit.");
        if (stylesheet != null) System.out.println("Context is XML after configured prexslt (word2vec=true).");
        try (FrenchAnalyzer analyzer = FrenchAnalyzer.build(config, report)) {
            while (true) {
                System.out.print("concordance> ");
                System.out.flush();
                final String line = console.readLine();
                if (line == null || line.isBlank()) break;
                final String input = line.strip();
                try {
                    if (input.startsWith(":from ")) {
                        final int n = Integer.parseInt(input.substring(6).strip());
                        if (n < 1 || n > files.size()) throw new IllegalArgumentException("File number out of range");
                        from = n - 1;
                        next = null;
                        System.out.println("Start: " + n + " " + files.get(from));
                        continue;
                    }
                    if (input.equals(":next")) {
                        if (next == null) {
                            System.out.println("No continuation available.");
                            continue;
                        }
                    }
                    else {
                        previous = parse(input);
                        next = new Cursor(from, 0);
                    }
                    next = search(analyzer, stylesheet, files, previous, next);
                }
                catch (IllegalArgumentException e) {
                    System.err.println(e.getMessage());
                }
            }
        }
    }

    /**
     * Parses whitespace-separated alternatives, allowing quoted MWE values.
     * @param input literal query
     * @return parsed alternatives
     */
    private static List<Query> parse(final String input)
    {
        final List<Query> queries = new ArrayList<>();
        final Matcher matcher = QUERY.matcher(input);
        int end = 0;
        while (matcher.find()) {
            if (!input.substring(end, matcher.start()).isBlank()) throw new IllegalArgumentException("Invalid query: " + input);
            final String field = matcher.group(1) == null ? "lemma" : matcher.group(1);
            final String value = matcher.group(2) == null ? matcher.group(3) : matcher.group(2);
            final String tag = field.equals("pos") ? value : matcher.group(4);
            final Upos pos = tag == null ? null : Upos.get(tag);
            if (tag != null && pos == null) throw new IllegalArgumentException("Unknown UPOS: " + tag);
            if (field.equals("pos") && matcher.group(4) != null) throw new IllegalArgumentException("Unexpected POS suffix");
            queries.add(new Query(field, value, pos));
            end = matcher.end();
        }
        if (queries.isEmpty() || !input.substring(end).isBlank()) throw new IllegalArgumentException("Invalid query: " + input);
        return queries;
    }

    /**
     * Reanalyzes files from the cursor and prints at most LIMIT matching tokens.
     * @param analyzer corpus analyzer
     * @param stylesheet optional preprocessing stylesheet
     * @param files ordered source files
     * @param queries query alternatives
     * @param cursor resume position
     * @return continuation cursor, or null at corpus end
     * @throws IOException if reading or analysis fails
     */
    private static Cursor search(final FrenchAnalyzer analyzer, final Templates stylesheet,
        final List<Path> files, final List<Query> queries, final Cursor cursor) throws IOException
    {
        int count = 0;
        for (int i = cursor.file(); i < files.size(); i++) {
            final Path file = files.get(i);
            final String source = readSource(file, stylesheet);
            boolean header = false;
            long ordinal = 0;
            try (TokenStream tokens = analyzer.tokenStream("tsv", new StringReader(source))) {
                final CharTermAttribute term = tokens.addAttribute(CharTermAttribute.class);
                final LemmaAttribute lemma = tokens.addAttribute(LemmaAttribute.class);
                final PosAttribute posAtt = tokens.addAttribute(PosAttribute.class);
                final FlagsAttribute flags = tokens.addAttribute(FlagsAttribute.class);
                final OffsetAttribute offsets = tokens.addAttribute(OffsetAttribute.class);
                tokens.reset();
                while (tokens.incrementToken()) {
                    ordinal++;
                    if (i == cursor.file() && ordinal <= cursor.token()) continue;
                    final Upos pos = Upos.get(posAtt.getPos());
                    if (pos == null) throw new IllegalStateException("Invalid upstream POS: " + posAtt.getPos());
                    if (pos == Upos.XML || (flags.getFlags() & NONWORD) != 0) continue;
                    final String canonical = canonicalTerm(term, lemma, pos);
                    if (canonical.isEmpty() || analyzer.noisetokens.contains(canonical)) continue;
                    final String form = term.toString();
                    boolean match = false;
                    for (Query query : queries) {
                        if (query.matches(form, canonical, pos)) { match = true; break; }
                    }
                    if (!match) continue;
                    if (!header) {
                        System.out.printf("%n%s=== [%d/%d] %s%s%n", CYAN, i + 1, files.size(), file, RESET);
                        header = true;
                    }
                    printSnippet(source, offsets.startOffset(), offsets.endOffset());
                    if (++count == LIMIT) {
                        System.out.printf("%n%d matches — stopped at file %d/%d. :next to continue.%n", count, i + 1, files.size());
                        return new Cursor(i, ordinal);
                    }
                }
                tokens.end();
            }
        }
        System.out.printf("%n%d matches — end of corpus.%n", count);
        return null;
    }

    /**
     * Prints original analyzer input around a token, with visible line breaks.
     * @param source analyzer input XML
     * @param start inclusive UTF-16 offset
     * @param end exclusive UTF-16 offset
     */
    private static void printSnippet(final String source, final int start, final int end)
    {
        if (start < 0 || end < start || end > source.length()) {
            System.err.printf("Invalid token offsets: %d..%d%n", start, end);
            return;
        }
        int left = Math.max(0, start - CONTEXT);
        int right = Math.min(source.length(), end + CONTEXT);
        if (left > 0 && Character.isLowSurrogate(source.charAt(left))) left--;
        if (right < source.length() && Character.isLowSurrogate(source.charAt(right))) right++;
        final String before = visible(source.substring(left, start));
        final String after = visible(source.substring(end, right));
        System.out.printf("%" + CONTEXT + "s %s%s%s %s%n", before, YELLOW,
            visible(source.substring(start, end)), RESET, after);
    }

    /**
     * Escapes control characters without removing XML or changing ordinary spaces.
     * @param text source fragment
     * @return single-line console representation
     */
    private static String visible(final String text)
    {
        return text.replace("\\", "\\\\").replace("\r", "\\r").replace("\n", "\\n")
            .replace("\t", "\\t").replace("\033", "\\u001b");
    }

    /**
     * Reads the exact analyzer input, applying configured preprocessing if present.
     * @param file source file
     * @param stylesheet optional stylesheet
     * @return XML supplied to the analyzer
     * @throws IOException if reading or transformation fails
     */
    private static String readSource(final Path file, final Templates stylesheet) throws IOException
    {
        if (stylesheet == null) return Files.readString(file, StandardCharsets.UTF_8);
        final StringWriter buffer = new StringWriter();
        try {
            final Transformer transformer = stylesheet.newTransformer();
            transformer.setParameter("word2vec", true);
            transformer.transform(new StreamSource(file.toFile()), new StreamResult(buffer));
        }
        catch (TransformerException e) {
            throw new IOException("Cannot transform input: " + file, e);
        }
        return buffer.toString();
    }

    /**
     * Compiles the optional corpus stylesheet once.
     * @param config loaded corpus configuration
     * @return compiled stylesheet, or null if none is configured
     * @throws IOException if the stylesheet cannot be compiled
     */
    private static Templates loadStylesheet(final IngestConfig config) throws IOException
    {
        if (config.prexslt == null) return null;
        try {
            return TransformerFactory.newInstance()
                .newTemplates(new StreamSource(config.prexslt.toFile()));
        }
        catch (TransformerException e) {
            throw new IOException("Cannot compile stylesheet: " + config.prexslt, e);
        }
    }

    /**
     * Selects the diagnostic vocabulary entry without altering the token.
     * Recognized non-lexical categories are counted together; unresolved
     * lexical forms remain visible. Explicit dates, ordinals, references,
     * ages and quantities retain their upstream canonical representations.
     * @param term analyzed term
     * @param lemma upstream canonical lemma, possibly empty
     * @param pos resolved grammatical annotation
     * @return grouped marker or canonical lexical form
     */
    private static String canonicalTerm(final CharTermAttribute term,
        final LemmaAttribute lemma, final Upos pos)
    {
        // Group non-lexical tokens under diagnostic markers instead of literal spellings.
        if (term.length() == 0) return "[EMPTY]";
        if (pos.isA(Upos.PUNCT)) return "[PUNCT]";
        // Test specific subcategories before their parent categories.
        if (pos.isA(Upos.SYMmath)) return "[SYMmath]";
        if (pos.isA(Upos.SYM)) return "[SYM]";
        if (pos.isA(Upos.NUMword)) return "[nombre]";
        if (pos == Upos.NUM || pos.isA(Upos.NUMcard)) {
            return probableYear(term) ? "[année]" : "[chiffre]";
        }
        // Preserve case; fall back to the surface form when no lemma is available.
        return lemma.isEmpty() ? term.toString() : lemma.value();
    }

    /**
     * Tests the same provisional year interval used for numerical projection.
     * Only four literal ASCII digits are eligible; recognized measurements,
     * references and other numerical categories are handled before this test.
     * @param term analyzed numerical form
     * @return true for a probable year between 1800 and 2099 inclusive
     */
    private static boolean probableYear(final CharSequence term)
    {
        if (term.length() != 4) return false;
        int year = 0;
        for (int i = 0; i < 4; i++) {
            final char c = term.charAt(i);
            if (c < '0' || c > '9') return false;
            year = 10 * year + c - '0';
        }
        return year >= 1800 && year <= 2099;
    }

}

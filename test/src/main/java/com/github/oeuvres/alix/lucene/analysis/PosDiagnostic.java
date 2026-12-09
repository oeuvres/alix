package com.github.oeuvres.alix.lucene.analysis;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import com.github.oeuvres.alix.lucene.analysis.fr.FrenchLexicons;
import com.github.oeuvres.alix.util.Report.ReportConsole;

import opennlp.tools.ml.BeamSearch;
import opennlp.tools.ml.model.SequenceClassificationModel;
import opennlp.tools.postag.DefaultPOSSequenceValidator;
import opennlp.tools.postag.POSContextGenerator;
import opennlp.tools.postag.POSDictionary;
import opennlp.tools.postag.POSModel;
import opennlp.tools.postag.POSTaggerME;
import opennlp.tools.postag.TagDictionary;
import opennlp.tools.util.Sequence;
import opennlp.tools.util.SequenceValidator;

/**
 * Diagnoses sentence-initial POS predictions without constructing an Analyzer.
 * Uses the actual Alix POS dictionary and model, and compares unrestricted,
 * Alix-constrained and directly instrumented OpenNLP decoding.
 */
public final class PosDiagnostic
{
    /** Model resource used by FrenchAnalyzer. */
    private static final String MODEL =
        "/com/github/oeuvres/alix/fr/opennlp-fr-ud-gsd-pos-1.3-2.5.4.bin";

    /** Prevents construction of this command-line utility. */
    private PosDiagnostic() {}

    /**
     * Runs diagnostic cases with original and lowercased initial words.
     * An optional argument supplies the model file instead of the classpath resource.
     * @param args optional model file path
     * @throws IOException if the model cannot be loaded
     */
    public static void main(final String[] args) throws IOException
    {
        final POSModel model;
        try (InputStream input = args.length == 0
                ? Objects.requireNonNull(PosDiagnostic.class.getResourceAsStream(MODEL), MODEL)
                : java.nio.file.Files.newInputStream(java.nio.file.Path.of(args[0]))) {
            model = new POSModel(input);
        }
        final TagDictionary dictionary = new FrenchLexicons(new ReportConsole()).buildTagDictionary();
        final PosTagger alix = new PosTagger(model, dictionary);
        final SequenceClassificationModel decoder = model.getPosSequenceModel();
        final String beam = model.getManifestProperty(BeamSearch.BEAM_SIZE_PARAMETER);
        final int beamSize = beam == null ? POSTaggerME.DEFAULT_BEAM_SIZE : Integer.parseInt(beam);
        final POSContextGenerator context = model.getFactory().getPOSContextGenerator(beamSize);
        System.out.println("Decoder: " + decoder.getClass().getName() + "; beam=" + beamSize);
        System.out.println("Dictionary: " + dictionary);
        final String[] examples = {
            "Cesse donc de parler , je sens que tu as mal aux dents .",
            "Cependant il faut examiner les faits .",
            "Il faut cependant examiner les faits .",
            "Épistémologiquement , la perception est donc loin d' être cette copie photographique .",
            "Paris est une ville .",
            "Bornons nous à cette question ."
        };
        for (String example : examples) {
            final String[] words = example.split(" ");
            diagnose(decoder, context, dictionary, alix, words);
            final String lower = words[0].toLowerCase(Locale.ROOT);
            if (!lower.equals(words[0])) {
                words[0] = lower;
                diagnose(decoder, context, dictionary, alix, words);
            }
        }
        // Independent, deliberately tiny dictionary: test constraint enforcement
        // at both the first and an interior position, without the Alix resources.
        final POSDictionary fixture = new POSDictionary(true);
        fixture.put("Cependant", "ADV");
        fixture.put("cependant", "ADV");
        fixture.put("Cesse", "NOUN", "VERB");
        fixture.put("cesse", "NOUN", "VERB");
        final PosTagger fixtureTagger = new PosTagger(model, fixture);
        for (String example : Arrays.copyOf(examples, 3)) {
            diagnose(decoder, context, fixture, fixtureTagger, example.split(" "));
        }
    }

    /**
     * Compares decoding modes and traces the actual validator calls for the first token.
     * @param decoder sequence classification model
     * @param context model context generator
     * @param dictionary active tag dictionary
     * @param alix Alix decoder using that dictionary
     * @param words pretokenized input sentence
     */
    private static void diagnose(final SequenceClassificationModel decoder,
        final POSContextGenerator context, final TagDictionary dictionary,
        final PosTagger alix, final String[] words)
    {
        System.out.println("\nINPUT: " + String.join(" ", words));
        System.out.println("FIRST DICTIONARY: " + Arrays.toString(dictionary.getTags(words[0])));
        print("FREE", words, decoder.bestSequence(words, null, context,
            (i, input, previous, outcome) -> true), null);
        print("ALIX", words, alix.tag(words), dictionary);
        final String[] forced = new String[words.length];
        forced[words.length - 1] = "PUNCT";
        print("ALIX FORCED FINAL PUNCT", words, alix.tag(words, forced), dictionary);
        final SequenceValidator<String> delegate = new DefaultPOSSequenceValidator(dictionary);
        final Set<String> trace = new TreeSet<>();
        final SequenceValidator<String> traced = (i, input, previous, outcome) -> {
            final boolean allowed = delegate.validSequence(i, input, previous, outcome);
            if (i == 0 || "cependant".equalsIgnoreCase(input[i])) {
                trace.add(i + "\t" + input[i] + "\t" + outcome + "\t" + allowed);
            }
            return allowed;
        };
        final Sequence[] alternatives = decoder.bestSequences(5, words, null, context, traced);
        System.out.println("VALIDATOR position / input / candidate / allowed:");
        trace.forEach(System.out::println);
        for (int i = 0; i < alternatives.length; i++) {
            print("CONSTRAINED " + (i + 1), words, alternatives[i], dictionary);
        }
    }

    /**
     * Prints selected tags, scores, dictionary entries and any constraint violation.
     * @param label decoding mode
     * @param words model input
     * @param sequence decoded sequence, possibly null
     * @param dictionary dictionary to validate against, or null for unrestricted decoding
     */
    private static void print(final String label, final String[] words,
        final Sequence sequence, final TagDictionary dictionary)
    {
        if (sequence == null) {
            System.out.println(label + ": NO SEQUENCE");
            return;
        }
        System.out.printf(Locale.ROOT, "%s logScore=%.6f%n", label, sequence.getScore());
        final var tags = sequence.getOutcomes();
        final double[] probabilities = sequence.getProbs();
        if (tags.size() != words.length || probabilities.length != words.length) {
            System.out.println("INVALID SEQUENCE LENGTH");
            return;
        }
        for (int i = 0; i < words.length; i++) {
            final String[] allowed = dictionary == null ? null : dictionary.getTags(words[i]);
            final boolean violation = allowed != null && !Arrays.asList(allowed).contains(tags.get(i));
            // The final punctuation may be explicitly forced by the Alix wrapper.
            final String note = violation && label.equals("ALIX FORCED FINAL PUNCT")
                && i == words.length - 1 ? " FORCED OVERRIDE" : violation ? " VIOLATION" : "";
            System.out.printf(Locale.ROOT, "%d\t%s\t%s\t%.6f\t%s%s%n", i, words[i],
                tags.get(i), probabilities[i], Arrays.toString(allowed), note);
        }
    }
}

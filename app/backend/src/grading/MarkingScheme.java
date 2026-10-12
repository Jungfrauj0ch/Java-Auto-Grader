package grading;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import config.AppConfig;
import model.AnomalyType;

/**
 * The rules for turning test results into marks: which testers make up each
 * question, how much each is worth, and how failures and structural problems
 * are treated.
 *
 * <p>Config keys (all optional):
 * <ul>
 *   <li>{@code grading.max.<part>} - marks for a tester, overriding what its source says</li>
 *   <li>{@code grading.weight.<question>} - multiplier for a question in the total (default 1)</li>
 *   <li>{@code grading.partial.credit} - when a tester times out or crashes, credit the tests
 *       that passed before it stopped (default true); otherwise the part scores 0</li>
 *   <li>{@code grading.penalty.<ANOMALY_TYPE>} - marks deducted per occurrence of a
 *       submission problem, e.g. {@code grading.penalty.MISSING_HEADER=0.5} (default 0)</li>
 * </ul>
 */
public final class MarkingScheme {

    private final Map<String, List<TesterSpec>> partsByQuestion;
    private final Map<String, Double> weights;
    private final Map<AnomalyType, Double> penalties;
    private final boolean partialCredit;

    MarkingScheme(Map<String, List<TesterSpec>> partsByQuestion, Map<String, Double> weights,
            Map<AnomalyType, Double> penalties, boolean partialCredit) {
        Map<String, List<TesterSpec>> copy = new LinkedHashMap<>();
        partsByQuestion.forEach((q, parts) -> copy.put(q, List.copyOf(parts)));
        this.partsByQuestion = Collections.unmodifiableMap(copy);
        this.weights = Map.copyOf(weights);
        this.penalties = Map.copyOf(penalties);
        this.partialCredit = partialCredit;
    }

    /**
     * Builds the scheme from tester files and the config. Questions follow the
     * {@code questions} order in the config; testers for unlisted questions are
     * appended in name order.
     */
    public static MarkingScheme build(List<Path> testerFiles, AppConfig config) throws IOException {
        Collection<String> configured = config.expectedFiles().keySet();
        List<String> questionOrder = orderedQuestions(config);
        TesterInspector inspector = new TesterInspector(config.testerSuffix());

        List<TesterSpec> specs = new ArrayList<>();
        for (Path file : testerFiles) {
            TesterSpec spec = inspector.inspect(file, configured);
            String override = config.optional("grading.max." + spec.part(), null);
            if (override != null) {
                spec = spec.withMaxMarks(parseNonNegative("grading.max." + spec.part(), override));
            }
            specs.add(spec);
        }

        Map<String, Double> weights = new LinkedHashMap<>();
        Map<AnomalyType, Double> penalties = new EnumMap<>(AnomalyType.class);
        for (TesterSpec spec : specs) {
            String key = "grading.weight." + spec.question();
            weights.putIfAbsent(spec.question(), parseNonNegative(key, config.optional(key, "1")));
        }
        for (AnomalyType type : AnomalyType.values()) {
            String key = "grading.penalty." + type.name();
            double value = parseNonNegative(key, config.optional(key, "0"));
            if (value > 0) {
                penalties.put(type, value);
            }
        }
        boolean partial = Boolean.parseBoolean(config.optional("grading.partial.credit", "true"));
        return of(specs, questionOrder, weights, penalties, partial);
    }

    /** Assembles a scheme directly; used by {@link #build} and by tests. */
    public static MarkingScheme of(List<TesterSpec> specs, List<String> questionOrder,
            Map<String, Double> weights, Map<AnomalyType, Double> penalties, boolean partialCredit) {

        Comparator<String> byConfigOrder = Comparator
                .comparingInt((String q) -> questionOrder.contains(q) ? questionOrder.indexOf(q) : Integer.MAX_VALUE)
                .thenComparing(Comparator.naturalOrder());

        Map<String, List<TesterSpec>> grouped = new LinkedHashMap<>();
        specs.stream()
                .sorted(Comparator.comparing(TesterSpec::question, byConfigOrder).thenComparing(TesterSpec::part))
                .forEach(spec -> grouped.computeIfAbsent(spec.question(), q -> new ArrayList<>()).add(spec));

        Map<String, Double> allWeights = new LinkedHashMap<>();
        grouped.keySet().forEach(q -> allWeights.put(q, weights.getOrDefault(q, 1.0)));
        return new MarkingScheme(grouped, allWeights, penalties, partialCredit);
    }

    public List<String> questions() {
        return List.copyOf(partsByQuestion.keySet());
    }

    public List<TesterSpec> partsOf(String question) {
        return partsByQuestion.getOrDefault(question, List.of());
    }

    public List<TesterSpec> allParts() {
        return partsByQuestion.values().stream().flatMap(List::stream).toList();
    }

    public double weight(String question) {
        return weights.getOrDefault(question, 1.0);
    }

    public double penalty(AnomalyType type) {
        return penalties.getOrDefault(type, 0.0);
    }

    public boolean partialCredit() {
        return partialCredit;
    }

    /** Total marks available across every question, after weights. */
    public double maxTotal() {
        return MarkMath.round(partsByQuestion.entrySet().stream()
                .mapToDouble(e -> weight(e.getKey())
                        * e.getValue().stream().mapToDouble(MarkingScheme::safeMax).sum())
                .sum());
    }

    /** Parts whose maximum could not be worked out and has no config override. */
    public List<TesterSpec> partsWithUnknownMax() {
        return allParts().stream().filter(p -> Double.isNaN(p.maxMarks())).toList();
    }

    static double safeMax(TesterSpec spec) {
        return Double.isNaN(spec.maxMarks()) ? 0 : spec.maxMarks();
    }

    private static List<String> orderedQuestions(AppConfig config) {
        List<String> order = new ArrayList<>();
        for (String q : config.optional("questions", "").split(",")) {
            if (!q.isBlank()) {
                order.add(q.trim());
            }
        }
        return order;
    }

    private static double parseNonNegative(String key, String value) {
        try {
            double parsed = Double.parseDouble(value.trim());
            if (parsed < 0 || Double.isNaN(parsed) || Double.isInfinite(parsed)) {
                throw new NumberFormatException();
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw new IllegalStateException("Config value " + key + "=" + value + " must be a number >= 0");
        }
    }
}

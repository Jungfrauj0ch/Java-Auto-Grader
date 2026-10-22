package grading;

import java.util.*;
import java.io.IOException;
import java.nio.file.Path;

import config.AppConfig;
import model.AnomalyType;

/**
 * The rules for turning test results into marks: which testers make up each
 * question, how much each is worth, and how failures and structural problems
 * are treated.
 *
 * <p>
 * Config keys (all optional):
 * <ul>
 * <li>{@code grading.max.<part>} - marks for a tester, overriding what its
 * source says</li>
 * <li>{@code grading.weight.<question>} - multiplier for a question in the
 * total (default 1)</li>
 * <li>{@code grading.partial.credit} - when a tester times out or crashes,
 * credit the tests
 * that passed before it stopped (default true); otherwise the part scores
 * 0</li>
 * <li>{@code grading.penalty.<ANOMALY_TYPE>} - marks deducted per occurrence of
 * a
 * submission problem, e.g. {@code grading.penalty.MISSING_HEADER=0.5} (default
 * 0)</li>
 * </ul>
 */
public final class MarkingScheme {

    private final Map<String, List<TesterInfo>> partsByQuestion;
    private final Map<String, Double> weights;
    private final Map<AnomalyType, Double> penalties;
    private final boolean partialCredit;

    MarkingScheme(Map<String, List<TesterInfo>> partsByQuestion, Map<String, Double> weights,
            Map<AnomalyType, Double> penalties, boolean partialCredit) {
        Map<String, List<TesterInfo>> copy = new LinkedHashMap<>();
        for (Map.Entry<String, List<TesterInfo>> entry : partsByQuestion.entrySet()) {
            copy.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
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
        TesterInfoReader inspector = new TesterInfoReader(config.testerSuffix());

        List<TesterInfo> specs = new ArrayList<>();
        for (Path file : testerFiles) {
            TesterInfo spec = inspector.inspect(file, configured);
            String override = config.optional("grading.max." + spec.part(), null);
            if (override != null) {
                spec = spec.withMaxMarks(parseNonNegative("grading.max." + spec.part(), override));
            }
            specs.add(spec);
        }

        Map<String, Double> weights = new LinkedHashMap<>();
        Map<AnomalyType, Double> penalties = new EnumMap<>(AnomalyType.class);
        for (TesterInfo spec : specs) {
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
    public static MarkingScheme of(List<TesterInfo> specs, List<String> questionOrder,
            Map<String, Double> weights, Map<AnomalyType, Double> penalties, boolean partialCredit) {

        Map<String, Integer> questionPositions = new LinkedHashMap<>();
        for (int i = 0; i < questionOrder.size(); i++) {
            questionPositions.putIfAbsent(questionOrder.get(i), i);
        }
        Map<String, List<TesterInfo>> grouped = new LinkedHashMap<>();
        List<TesterInfo> orderedSpecs = new ArrayList<>(specs);
        Collections.sort(orderedSpecs, new Comparator<TesterInfo>() {
            @Override
            public int compare(TesterInfo first, TesterInfo second) {
                int firstPosition = questionPositions.getOrDefault(first.question(), Integer.MAX_VALUE);
                int secondPosition = questionPositions.getOrDefault(second.question(), Integer.MAX_VALUE);
                int byQuestion = Integer.compare(firstPosition, secondPosition);
                if (byQuestion == 0) {
                    byQuestion = first.question().compareTo(second.question());
                }
                return byQuestion != 0 ? byQuestion : first.part().compareTo(second.part());
            }
        });
        for (TesterInfo spec : orderedSpecs) {
            List<TesterInfo> questionParts = grouped.get(spec.question());
            if (questionParts == null) {
                questionParts = new ArrayList<>();
                grouped.put(spec.question(), questionParts);
            }
            questionParts.add(spec);
        }

        Map<String, Double> allWeights = new LinkedHashMap<>();
        for (String question : grouped.keySet()) {
            allWeights.put(question, weights.getOrDefault(question, 1.0));
        }
        return new MarkingScheme(grouped, allWeights, penalties, partialCredit);
    }

    public List<String> questions() {
        return List.copyOf(partsByQuestion.keySet());
    }

    public List<TesterInfo> partsOf(String question) {
        return partsByQuestion.getOrDefault(question, List.of());
    }

    public List<TesterInfo> allParts() {
        List<TesterInfo> result = new ArrayList<>();
        for (List<TesterInfo> parts : partsByQuestion.values()) {
            result.addAll(parts);
        }
        return List.copyOf(result);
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
        double total = 0;
        for (Map.Entry<String, List<TesterInfo>> entry : partsByQuestion.entrySet()) {
            double questionMax = 0;
            for (TesterInfo part : entry.getValue()) {
                questionMax += safeMax(part);
            }
            total += weight(entry.getKey()) * questionMax;
        }
        return MarkMath.round(total);
    }

    /** Parts whose maximum could not be worked out and has no config override. */
    public List<TesterInfo> partsWithUnknownMax() {
        List<TesterInfo> unknown = new ArrayList<>();
        for (TesterInfo part : allParts()) {
            if (Double.isNaN(part.maxMarks())) {
                unknown.add(part);
            }
        }
        return List.copyOf(unknown);
    }

    static double safeMax(TesterInfo spec) {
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

package analytics;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.DoublePredicate;
import java.util.function.ToDoubleFunction;

import grading.GradeStatus;
import grading.PartResult;
import grading.QuestionResult;
import grading.StudentResult;
import grading.TestCaseResult;
import grading.TestOutcome;

/**
 * Class-wide analytics for a set of graded students: summary statistics, score
 * distribution with a bell curve, per-question difficulty and discrimination,
 * the hardest test cases, rankings, and section comparison.
 */
public final class ClassAnalytics {

    /** Extreme-group size used for the discrimination index (Kelley's 27%). */
    private static final double EXTREME_GROUP = 0.27;

    /**
     * @param histogramBins number of bins between 0% and 100%
     * @param passPercent   percentage at or above which a student counts as passing
     */
    public record Settings(int histogramBins, double passPercent) {
        public static final Settings DEFAULT = new Settings(10, 50);
    }

    private final String section;
    private final Settings settings;
    private final List<StudentResult> students;
    private final Statistics totals;
    private final Statistics percents;
    private final Histogram histogram;
    private final List<ItemAnalytics> questions;
    private final List<ItemAnalytics> parts;
    private final List<StudentStanding> standings;
    private final Map<String, Statistics> sections;

    private ClassAnalytics(String section, Settings settings, List<StudentResult> students,
            Map<String, Statistics> sections) {
        this.section = section;
        this.settings = settings;
        this.students = List.copyOf(students);
        this.totals = Statistics.of(students.stream().mapToDouble(StudentResult::total).toArray());
        this.percents = Statistics.of(students.stream().mapToDouble(StudentResult::percent).toArray());
        this.histogram = Histogram.of(students.stream().mapToDouble(StudentResult::percent).toArray(),
                0, 100, settings.histogramBins());
        this.parts = partItems(students);
        this.questions = questionItems(students, parts);
        this.standings = standings(students, totals);
        this.sections = sections;
    }

    /**
     * @param all     every graded student
     * @param section only analyse this section; null or blank for the whole class
     */
    public static ClassAnalytics compute(List<StudentResult> all, String section, Settings settings) {
        String filter = section == null || section.isBlank() ? null : section;
        List<StudentResult> selected = all.stream()
                .filter(s -> filter == null || s.section().equalsIgnoreCase(filter))
                .toList();

        Map<String, List<Double>> bySection = new TreeMap<>();
        all.forEach(s -> bySection.computeIfAbsent(s.section(), k -> new ArrayList<>()).add(s.percent()));
        Map<String, Statistics> sectionStats = new LinkedHashMap<>();
        bySection.forEach((name, values) -> sectionStats.put(name, Statistics.of(values)));

        return new ClassAnalytics(filter, settings, selected, sectionStats);
    }

    public static ClassAnalytics compute(List<StudentResult> all) {
        return compute(all, null, Settings.DEFAULT);
    }

    /** Section this analysis is limited to, or empty for the whole class. */
    public Optional<String> section() {
        return Optional.ofNullable(section);
    }

    public Settings settings() {
        return settings;
    }

    public List<StudentResult> students() {
        return students;
    }

    public int size() {
        return students.size();
    }

    public double maxTotal() {
        return students.stream().mapToDouble(StudentResult::maxTotal).max().orElse(0);
    }

    /** Statistics of total marks. */
    public Statistics totals() {
        return totals;
    }

    /** Statistics of percentages, comparable across runs with different maximums. */
    public Statistics percents() {
        return percents;
    }

    /** Distribution of percentages with expected bell-curve counts. */
    public Histogram histogram() {
        return histogram;
    }

    public List<ItemAnalytics> questions() {
        return questions;
    }

    public List<ItemAnalytics> parts() {
        return parts;
    }

    public List<StudentStanding> standings() {
        return standings;
    }

    /** Percentage statistics for every section, always over the whole class. */
    public Map<String, Statistics> sections() {
        return sections;
    }

    /** Fraction of students at or above the pass percentage. */
    public double passRate() {
        if (students.isEmpty()) {
            return Double.NaN;
        }
        return (double) students.stream().filter(s -> s.percent() >= settings.passPercent()).count() / size();
    }

    /** Students below the pass percentage, weakest first. */
    public List<StudentStanding> atRisk() {
        return standings.stream()
                .filter(s -> s.student().percent() < settings.passPercent())
                .sorted(Comparator.comparingDouble((StudentStanding s) -> s.student().percent()))
                .toList();
    }

    /** Students more than two standard deviations from the mean. */
    public List<StudentStanding> outliers() {
        return standings.stream().filter(s -> Math.abs(s.zScore()) > 2).toList();
    }

    public List<StudentResult> needingReview() {
        return students.stream().filter(StudentResult::needsReview).toList();
    }

    /** Question with the lowest facility, i.e. the one the class found hardest. */
    public Optional<ItemAnalytics> hardestQuestion() {
        return questions.stream().filter(q -> !Double.isNaN(q.facility()))
                .min(Comparator.comparingDouble(ItemAnalytics::facility));
    }

    public Optional<ItemAnalytics> easiestQuestion() {
        return questions.stream().filter(q -> !Double.isNaN(q.facility()))
                .max(Comparator.comparingDouble(ItemAnalytics::facility));
    }

    /** Test cases with the lowest pass rate, hardest first. */
    public List<TestCaseStat> hardestTestCases(int limit) {
        return parts.stream()
                .flatMap(p -> p.testCases().stream())
                .filter(t -> t.attempts() > 0)
                .sorted(Comparator.comparingDouble(TestCaseStat::passRate).thenComparing(TestCaseStat::label))
                .limit(limit)
                .toList();
    }

    /** Count of each grade status over every part of every student. */
    public Map<GradeStatus, Integer> statusTotals() {
        Map<GradeStatus, Integer> totalsByStatus = new EnumMap<>(GradeStatus.class);
        parts.forEach(p -> p.statusCounts().forEach((status, n) -> totalsByStatus.merge(status, n, Integer::sum)));
        return totalsByStatus;
    }

    /** Question-level items; status counts and test cases are pooled from the question's parts. */
    private static List<ItemAnalytics> questionItems(List<StudentResult> students, List<ItemAnalytics> parts) {
        List<ItemAnalytics> items = new ArrayList<>();
        if (students.isEmpty()) {
            return items;
        }
        for (QuestionResult template : students.get(0).questions()) {
            String name = template.question();
            items.add(item(name, name, false, template.maxMarks(), students,
                    s -> s.question(name).map(QuestionResult::awarded).orElse(0.0),
                    pooledStatuses(parts, name), pooledTests(parts, name)));
        }
        return items;
    }

    private static Map<GradeStatus, Integer> pooledStatuses(List<ItemAnalytics> parts, String question) {
        Map<GradeStatus, Integer> pooled = new EnumMap<>(GradeStatus.class);
        parts.stream().filter(p -> p.question().equals(question))
                .forEach(p -> p.statusCounts().forEach((status, n) -> pooled.merge(status, n, Integer::sum)));
        return pooled;
    }

    private static List<TestCaseStat> pooledTests(List<ItemAnalytics> parts, String question) {
        return parts.stream().filter(p -> p.question().equals(question))
                .flatMap(p -> p.testCases().stream()).toList();
    }

    private static List<ItemAnalytics> partItems(List<StudentResult> students) {
        List<ItemAnalytics> items = new ArrayList<>();
        if (students.isEmpty()) {
            return items;
        }
        for (PartResult template : students.get(0).parts()) {
            String name = template.part();
            Map<GradeStatus, Integer> statuses = new EnumMap<>(GradeStatus.class);
            Map<Integer, int[]> testCounts = new TreeMap<>(); // number -> {attempts, passed}
            Map<Integer, String> descriptions = new TreeMap<>();

            for (StudentResult s : students) {
                s.part(name).ifPresent(p -> {
                    statuses.merge(p.status(), 1, Integer::sum);
                    for (TestCaseResult t : p.testCases()) {
                        int[] counts = testCounts.computeIfAbsent(t.number(), n -> new int[2]);
                        if (t.outcome() != TestOutcome.NOT_RUN) {
                            counts[0]++;
                        }
                        if (t.passed()) {
                            counts[1]++;
                        }
                        if (!t.description().isEmpty()) {
                            descriptions.putIfAbsent(t.number(), t.description());
                        }
                    }
                });
            }

            List<TestCaseStat> tests = new ArrayList<>();
            testCounts.forEach((number, c) ->
                    tests.add(new TestCaseStat(name, number, descriptions.getOrDefault(number, ""), c[0], c[1])));

            items.add(item(name, template.question(), true, template.maxMarks(), students,
                    s -> s.part(name).map(PartResult::awarded).orElse(0.0), statuses, tests));
        }
        return items;
    }

    private static ItemAnalytics item(String name, String question, boolean isPart, double max,
            List<StudentResult> students, ToDoubleFunction<StudentResult> score,
            Map<GradeStatus, Integer> statuses, List<TestCaseStat> tests) {

        double[] awarded = students.stream().mapToDouble(score).toArray();
        Statistics stats = Statistics.of(awarded);
        double facility = max > 0 ? stats.mean() / max : Double.NaN;
        double full = max > 0 ? fraction(awarded, v -> v >= max - 1e-6) : Double.NaN;
        double zero = fraction(awarded, v -> v <= 1e-6);
        return new ItemAnalytics(name, question, isPart, max, stats, facility,
                discrimination(students, score, max), full, zero, statuses, tests);
    }

    /** Upper-group facility minus lower-group facility, groups ranked by total mark. */
    static double discrimination(List<StudentResult> students, ToDoubleFunction<StudentResult> score, double max) {
        if (students.size() < 2 || max <= 0) {
            return Double.NaN;
        }
        List<StudentResult> ranked = new ArrayList<>(students);
        ranked.sort(Comparator.comparingDouble(StudentResult::total).reversed()
                .thenComparing(StudentResult::username));
        int group = Math.max(1, (int) Math.round(ranked.size() * EXTREME_GROUP));
        group = Math.min(group, ranked.size() / 2);
        double upper = ranked.subList(0, group).stream().mapToDouble(score).average().orElse(0);
        double lower = ranked.subList(ranked.size() - group, ranked.size()).stream().mapToDouble(score).average()
                .orElse(0);
        return (upper - lower) / max;
    }

    private static List<StudentStanding> standings(List<StudentResult> students, Statistics totals) {
        List<StudentResult> ranked = new ArrayList<>(students);
        ranked.sort(Comparator.comparingDouble(StudentResult::total).reversed()
                .thenComparing(StudentResult::username));
        List<StudentStanding> result = new ArrayList<>();
        int n = ranked.size();
        for (int i = 0; i < n; i++) {
            StudentResult s = ranked.get(i);
            double total = s.total();
            int rank = 1 + (int) ranked.stream().filter(o -> o.total() > total + 1e-9).count();
            long below = ranked.stream().filter(o -> o.total() < total - 1e-9).count();
            long ties = ranked.stream().filter(o -> Math.abs(o.total() - total) <= 1e-9).count();
            double percentile = (below + 0.5 * ties) / n * 100.0;
            result.add(new StudentStanding(s, rank, percentile, totals.zScore(total)));
        }
        return result;
    }

    private static double fraction(double[] values, DoublePredicate test) {
        if (values.length == 0) {
            return Double.NaN;
        }
        return (double) Arrays.stream(values).filter(test).count() / values.length;
    }
}

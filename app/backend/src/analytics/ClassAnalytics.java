package analytics;

import java.util.*;
import java.util.function.*;

import grading.*;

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
        double[] totalMarks = new double[students.size()];
        double[] percentages = new double[students.size()];
        for (int i = 0; i < students.size(); i++) {
            totalMarks[i] = students.get(i).total();
            percentages[i] = students.get(i).percent();
        }
        this.totals = Statistics.of(totalMarks);
        this.percents = Statistics.of(percentages);
        this.histogram = Histogram.of(percentages,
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
        List<StudentResult> selected = new ArrayList<>();
        for (StudentResult student : all) {
            if (filter == null || student.section().equalsIgnoreCase(filter)) {
                selected.add(student);
            }
        }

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
        double maximum = students.isEmpty() ? 0 : students.get(0).maxTotal();
        for (StudentResult student : students) {
            maximum = Math.max(maximum, student.maxTotal());
        }
        return maximum;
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
        int passed = 0;
        for (StudentResult student : students) {
            if (student.percent() >= settings.passPercent()) {
                passed++;
            }
        }
        return (double) passed / size();
    }

    /** Students below the pass percentage, weakest first. */
    public List<StudentStanding> atRisk() {
        List<StudentStanding> selected = new ArrayList<>();
        for (StudentStanding standing : standings) {
            if (standing.student().percent() < settings.passPercent()) {
                selected.add(standing);
            }
        }
        selected.sort(Comparator.comparingDouble(s -> s.student().percent()));
        return List.copyOf(selected);
    }

    /** Students more than two standard deviations from the mean. */
    public List<StudentStanding> outliers() {
        List<StudentStanding> selected = new ArrayList<>();
        for (StudentStanding standing : standings) {
            if (Math.abs(standing.zScore()) > 2) {
                selected.add(standing);
            }
        }
        return List.copyOf(selected);
    }

    public List<StudentResult> needingReview() {
        List<StudentResult> selected = new ArrayList<>();
        for (StudentResult student : students) {
            if (student.needsReview()) {
                selected.add(student);
            }
        }
        return List.copyOf(selected);
    }

    /** Question with the lowest facility, i.e. the one the class found hardest. */
    public Optional<ItemAnalytics> hardestQuestion() {
        ItemAnalytics selected = null;
        for (ItemAnalytics question : questions) {
            if (!Double.isNaN(question.facility())
                    && (selected == null || Double.compare(question.facility(), selected.facility()) < 0)) {
                selected = question;
            }
        }
        return Optional.ofNullable(selected);
    }

    public Optional<ItemAnalytics> easiestQuestion() {
        ItemAnalytics selected = null;
        for (ItemAnalytics question : questions) {
            if (!Double.isNaN(question.facility())
                    && (selected == null || Double.compare(question.facility(), selected.facility()) > 0)) {
                selected = question;
            }
        }
        return Optional.ofNullable(selected);
    }

    /** Test cases with the lowest pass rate, hardest first. */
    public List<TestCaseStat> hardestTestCases(int limit) {
        if (limit < 0) {
            throw new IllegalArgumentException("limit must not be negative: " + limit);
        }
        List<TestCaseStat> tests = new ArrayList<>();
        for (ItemAnalytics part : parts) {
            for (TestCaseStat test : part.testCases()) {
                if (test.attempts() > 0) {
                    tests.add(test);
                }
            }
        }
        tests.sort(Comparator.comparingDouble(TestCaseStat::passRate).thenComparing(TestCaseStat::label));
        return List.copyOf(tests.subList(0, Math.min(limit, tests.size())));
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
        for (ItemAnalytics part : parts) {
            if (part.question().equals(question)) {
                for (var entry : part.statusCounts().entrySet()) {
                    pooled.merge(entry.getKey(), entry.getValue(), Integer::sum);
                }
            }
        }
        return pooled;
    }

    private static List<TestCaseStat> pooledTests(List<ItemAnalytics> parts, String question) {
        List<TestCaseStat> tests = new ArrayList<>();
        for (ItemAnalytics part : parts) {
            if (part.question().equals(question)) {
                tests.addAll(part.testCases());
            }
        }
        return List.copyOf(tests);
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

        double[] awarded = new double[students.size()];
        for (int i = 0; i < students.size(); i++) {
            awarded[i] = score.applyAsDouble(students.get(i));
        }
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
        DoubleSummaryStatistics upper = new DoubleSummaryStatistics();
        DoubleSummaryStatistics lower = new DoubleSummaryStatistics();
        for (int i = 0; i < group; i++) {
            upper.accept(score.applyAsDouble(ranked.get(i)));
            lower.accept(score.applyAsDouble(ranked.get(ranked.size() - group + i)));
        }
        return (upper.getAverage() - lower.getAverage()) / max;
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
            int rank = 1;
            long below = 0;
            long ties = 0;
            for (StudentResult other : ranked) {
                double otherTotal = other.total();
                if (otherTotal > total + 1e-9) {
                    rank++;
                }
                if (otherTotal < total - 1e-9) {
                    below++;
                }
                if (Math.abs(otherTotal - total) <= 1e-9) {
                    ties++;
                }
            }
            double percentile = (below + 0.5 * ties) / n * 100.0;
            result.add(new StudentStanding(s, rank, percentile, totals.zScore(total)));
        }
        return result;
    }

    private static double fraction(double[] values, DoublePredicate test) {
        if (values.length == 0) {
            return Double.NaN;
        }
        int matches = 0;
        for (double value : values) {
            if (test.test(value)) {
                matches++;
            }
        }
        return (double) matches / values.length;
    }
}

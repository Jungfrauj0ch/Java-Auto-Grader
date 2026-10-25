package analytics;

import java.util.*;
import java.util.function.*;

import grading.*;

/*
 * Class-wide analytics for a set of graded students: summary statistics, score
 * distribution with a bell curve, per-question difficulty and discrimination,
 * the hardest test cases, rankings, and section comparison.
 */
public final class ClassAnalytics {

    /* Extreme-group size used for the discrimination index (Kelley's 27%). */
    private static final double EXTREME_GROUP = 0.27;
    private static final Comparator<StudentResult> BY_TOTAL = new Comparator<StudentResult>() {
        @Override
        public int compare(StudentResult first, StudentResult second) {
            int order = Double.compare(second.total(), first.total());
            return order != 0 ? order : first.username().compareTo(second.username());
        }
    };

    /*
     * histogramBins: number of bins between 0% and 100%
     * passPercent: percentage at or above which a student counts as passing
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

    /*
     * all: every graded student
     * section: only analyse this section; null or blank for the whole class
     */
    public static ClassAnalytics compute(List<StudentResult> all, String section, Settings settings) {
        String filter = section == null || section.isBlank() ? null : section;
        List<StudentResult> selected = new ArrayList<>();
        for (StudentResult student : all) {
            if (filter == null || student.section().equalsIgnoreCase(filter)) {
                selected.add(student);
            }
        }

        Map<String, List<Double>> bySection = new HashMap<>();
        for (StudentResult student : all) {
            List<Double> marks = bySection.get(student.section());
            if (marks == null) {
                marks = new ArrayList<>();
                bySection.put(student.section(), marks);
            }
            marks.add(student.percent());
        }
        Map<String, Statistics> sectionStats = new LinkedHashMap<>();
        List<String> sectionNames = new ArrayList<>(bySection.keySet());
        Collections.sort(sectionNames);
        for (String name : sectionNames) {
            sectionStats.put(name, Statistics.of(bySection.get(name)));
        }

        return new ClassAnalytics(filter, settings, selected, sectionStats);
    }

    public static ClassAnalytics compute(List<StudentResult> all) {
        return compute(all, null, Settings.DEFAULT);
    }

    /* Section this analysis is limited to, or empty for the whole class. */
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

    /* Statistics of total marks. */
    public Statistics totals() {
        return totals;
    }

    /* Statistics of percentages, comparable across runs with different maximums. */
    public Statistics percents() {
        return percents;
    }

    /* Distribution of percentages with expected bell-curve counts. */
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

    /* Percentage statistics for every section, always over the whole class. */
    public Map<String, Statistics> sections() {
        return sections;
    }

    /* Fraction of students at or above the pass percentage. */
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

    /* Students below the pass percentage, weakest first. */
    public List<StudentStanding> atRisk() {
        List<StudentStanding> selected = new ArrayList<>();
        for (StudentStanding standing : standings) {
            if (standing.student().percent() < settings.passPercent()) {
                selected.add(standing);
            }
        }
        selected.sort(new Comparator<StudentStanding>() {
            @Override
            public int compare(StudentStanding first, StudentStanding second) {
                return Double.compare(first.student().percent(), second.student().percent());
            }
        });
        return List.copyOf(selected);
    }

    /* Students more than two standard deviations from the mean. */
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

    /* Question with the lowest facility, i.e. the one the class found hardest. */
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

    /* Test cases with the lowest pass rate, hardest first. */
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
        tests.sort(new Comparator<TestCaseStat>() {
            @Override
            public int compare(TestCaseStat first, TestCaseStat second) {
                int order = Double.compare(first.passRate(), second.passRate());
                return order != 0 ? order : first.label().compareTo(second.label());
            }
        });
        return List.copyOf(tests.subList(0, Math.min(limit, tests.size())));
    }

    /* Count of each grade status over every part of every student. */
    public Map<GradeStatus, Integer> statusTotals() {
        Map<GradeStatus, Integer> totalsByStatus = new EnumMap<>(GradeStatus.class);
        for (ItemAnalytics part : parts) {
            for (var entry : part.statusCounts().entrySet()) {
                GradeStatus status = entry.getKey();
                totalsByStatus.put(status, totalsByStatus.getOrDefault(status, 0) + entry.getValue());
            }
        }
        return totalsByStatus;
    }

    /* Question-level items; status counts and test cases are pooled from the question's parts. */
    private static List<ItemAnalytics> questionItems(List<StudentResult> students, List<ItemAnalytics> parts) {
        List<ItemAnalytics> items = new ArrayList<>();
        if (students.isEmpty()) {
            return items;
        }
        for (QuestionResult template : students.get(0).questions()) {
            String name = template.question();
            items.add(item(name, name, false, template.maxMarks(), students,
                    pooledStatuses(parts, name), pooledTests(parts, name)));
        }
        return items;
    }

    private static Map<GradeStatus, Integer> pooledStatuses(List<ItemAnalytics> parts, String question) {
        Map<GradeStatus, Integer> pooled = new EnumMap<>(GradeStatus.class);
        for (ItemAnalytics part : parts) {
            if (!part.question().equals(question)) {
                continue;
            }
            for (var entry : part.statusCounts().entrySet()) {
                GradeStatus status = entry.getKey();
                pooled.put(status, pooled.getOrDefault(status, 0) + entry.getValue());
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
            Map<Integer, int[]> testCounts = new HashMap<>(); // number -> {attempts, passed}
            Map<Integer, String> descriptions = new HashMap<>();

            for (StudentResult s : students) {
                Optional<PartResult> selected = s.part(name);
                if (selected.isEmpty()) {
                    continue;
                }
                PartResult part = selected.get();
                GradeStatus status = part.status();
                statuses.put(status, statuses.getOrDefault(status, 0) + 1);
                for (TestCaseResult test : part.testCases()) {
                    int[] counts = testCounts.get(test.number());
                    if (counts == null) {
                        counts = new int[2];
                        testCounts.put(test.number(), counts);
                    }
                    if (test.outcome() != TestOutcome.NOT_RUN) {
                        counts[0]++;
                    }
                    if (test.passed()) {
                        counts[1]++;
                    }
                    if (!test.description().isEmpty()) {
                        descriptions.putIfAbsent(test.number(), test.description());
                    }
                }
            }

            List<TestCaseStat> tests = new ArrayList<>();
            List<Integer> testNumbers = new ArrayList<>(testCounts.keySet());
            Collections.sort(testNumbers);
            for (int number : testNumbers) {
                int[] counts = testCounts.get(number);
                tests.add(new TestCaseStat(name, number, descriptions.getOrDefault(number, ""), counts[0], counts[1]));
            }

            items.add(item(name, template.question(), true, template.maxMarks(), students,
                    statuses, tests));
        }
        return items;
    }

    private static ItemAnalytics item(String name, String question, boolean isPart, double max,
            List<StudentResult> students,
            Map<GradeStatus, Integer> statuses, List<TestCaseStat> tests) {

        double[] awarded = new double[students.size()];
        int fullCount = 0;
        int zeroCount = 0;
        for (int i = 0; i < students.size(); i++) {
            awarded[i] = scoreFor(students.get(i), name, isPart);
            if (awarded[i] >= max - 1e-6) {
                fullCount++;
            }
            if (awarded[i] <= 1e-6) {
                zeroCount++;
            }
        }
        Statistics stats = Statistics.of(awarded);
        double facility = max > 0 ? stats.mean() / max : Double.NaN;
        double full = max > 0 && awarded.length > 0 ? (double) fullCount / awarded.length : Double.NaN;
        double zero = awarded.length > 0 ? (double) zeroCount / awarded.length : Double.NaN;
        return new ItemAnalytics(name, question, isPart, max, stats, facility,
                discrimination(students, name, isPart, max), full, zero, statuses, tests);
    }

    /* Upper-group facility minus lower-group facility, groups ranked by total mark. */
    private static double discrimination(List<StudentResult> students, String name, boolean isPart, double max) {
        if (students.size() < 2 || max <= 0) {
            return Double.NaN;
        }
        List<StudentResult> ranked = new ArrayList<>(students);
        ranked.sort(BY_TOTAL);
        int group = Math.max(1, (int) Math.round(ranked.size() * EXTREME_GROUP));
        group = Math.min(group, ranked.size() / 2);
        DoubleSummaryStatistics upper = new DoubleSummaryStatistics();
        DoubleSummaryStatistics lower = new DoubleSummaryStatistics();
        for (int i = 0; i < group; i++) {
            upper.accept(scoreFor(ranked.get(i), name, isPart));
            lower.accept(scoreFor(ranked.get(ranked.size() - group + i), name, isPart));
        }
        return (upper.getAverage() - lower.getAverage()) / max;
    }

    private static List<StudentStanding> standings(List<StudentResult> students, Statistics totals) {
        List<StudentResult> ranked = new ArrayList<>(students);
        ranked.sort(BY_TOTAL);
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

    private static double scoreFor(StudentResult student, String name, boolean isPart) {
        if (isPart) {
            Optional<PartResult> part = student.part(name);
            return part.isPresent() ? part.get().awarded() : 0;
        }
        Optional<QuestionResult> question = student.question(name);
        return question.isPresent() ? question.get().awarded() : 0;
    }
}

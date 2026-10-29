import java.nio.file.*;
import java.time.LocalDateTime;
import java.util.*;
import marking.*;

/** Authoritative grading math, chart counts, boundaries and unavailable-data behavior. */
public final class PerformanceDashboardTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        StudentResult amy = student("amy", 8, 2, List.of("Late submission"), List.of());
        StudentResult bob = student("bob", 5, 0, List.of(), List.of("Check header"));
        StudentResult perfect = student("perfect", 10, 0, List.of(), List.of());
        StudentResult unscored = new StudentResult("unscored", "", List.of(), 0, List.of(), List.of());
        List<StudentResult> cohort = List.of(amy, bob, perfect, unscored);

        check(amy.total() == 14 && amy.maxTotal() == 20 && amy.percent() == 70,
                "fixture has weighted question marks and a deducted penalty");
        check(App.PerformanceDashboard.percentages(cohort).count() == 3,
                "no-maximum results are excluded from the percentage denominator");
        check(Math.abs(App.PerformanceDashboard.percentages(cohort).mean() - 220.0 / 3) < 1e-9,
                "class average uses final percentages including penalties");
        String overview = App.PerformanceDashboard.overview(cohort, 75);
        check(overview.contains("73.33%") && overview.contains("1 out of 3")
                        && !overview.contains("Students graded") && !overview.contains("Need review")
                        && !overview.contains("BATCH SNAPSHOT") && !overview.contains("How is the class doing?")
                        && !overview.contains("See the overall pattern") && !overview.contains("configured pass threshold"),
                "summary cards retain their values without the removed cards, introduction or benchmark footnote");
        check(overview.contains("Minimum score</div><div class='pd-value'>10 marks</div>")
                        && overview.contains("Maximum score</div><div class='pd-value'>20 marks</div>"),
                "minimum and maximum totals show final marks and exclude students without available marks");
        String penalized = App.PerformanceDashboard.overview(List.of(
                student("best", 10, 3, List.of("deduction"), List.of()),
                student("lowest", 1, 3, List.of("deduction"), List.of())), 50);
        check(penalized.contains("Minimum score</div><div class='pd-value'>0 marks</div>")
                        && penalized.contains("Maximum score</div><div class='pd-value'>17 marks</div>"),
                "extreme totals include actual zero scores and apply weights and penalties");
        check(App.PerformanceDashboard.number(11.67).equals("11.67") && App.PerformanceDashboard.number(0.05).equals("0.05"),
                "marks and small penalties retain the grader's two-decimal precision");

        List<StudentResult> boundaries = new ArrayList<>();
        for (double score : new double[] {0, 2, 4, 6, 8, 10}) boundaries.add(student("score" + score, score, 0, List.of(), List.of()));
        boundaries.add(unscored);
        check(Arrays.equals(App.PerformanceDashboard.distribution(boundaries), new int[] {1, 1, 1, 1, 2}),
                "every distribution boundary and 100 percent appear in exactly one bin");

        List<App.PerformanceDashboard.Chart> charts = App.PerformanceDashboard.charts(cohort);
        check(charts.stream().map(App.PerformanceDashboard.Chart::key).toList().equals(List.of("distribution", "full-marks", "question-averages")),
                "score distribution, full-marks percentages and question averages replace the student-results graph");
        Map<String, Object> line = series(chart(charts, "distribution")).get(0);
        check(line.get("type").equals("line") && Boolean.FALSE.equals(line.get("smooth"))
                        && chart(charts, "distribution").description().isBlank(),
                "score distribution remains a line graph without the removed explanatory text");
        check(line.get("data").equals(List.of(0, 0, 1, 1, 1)),
                "line graph uses final score bands and excludes unscored students");
        check(map(chart(charts, "distribution").options().get("yAxis")).get("minInterval").equals(1),
                "the student-count axis uses integer ticks");

        App.PerformanceDashboard.Chart fullMarks = chart(charts, "full-marks");
        Map<String, Object> question = records(series(fullMarks).get(0).get("data")).get(0);
        check(question.get("value").equals(25.0) && question.get("name").equals("Q1 · 1 out of 4 students")
                        && map(series(fullMarks).get(0).get("label")).get("formatter").equals("{c}%"),
                "full-marks chart shows the percentage of the batch and retains student counts on hover");
        check(map(fullMarks.options().get("xAxis")).get("max").equals(100)
                        && map(fullMarks.options().get("xAxis")).get("name").equals("Students (%)")
                        && !series(fullMarks).get(0).containsKey("markLine"),
                "full-marks chart uses a zero-to-100 percentage axis");
        List<StudentResult> almost = new ArrayList<>(cohort);
        almost.add(student("almost-full", 9.99, 0, List.of(), List.of()));
        check(fullMarkValue(almost).get("value").equals(20.0),
                "near-full and partial scores do not count as full marks");
        check(fullMarkValue(List.of(amy, student("full-with-penalty", 10, 2, List.of("deduction"), List.of())))
                        .get("value").equals(50.0),
                "a final penalty does not remove full marks earned for an individual question");
        List<StudentResult> zeroWeight = new ArrayList<>(cohort);
        zeroWeight.add(new StudentResult("zero-weight", "", List.of(new QuestionResult("Q1", 0,
                perfect.questions().get(0).parts())), 0, List.of(), List.of()));
        check(fullMarkValue(zeroWeight).get("value").equals(20.0)
                        && fullMarkValue(zeroWeight).get("name").equals("Q1 · 1 out of 5 students"),
                "results with no available marks do not count as full marks and labels show the entire batch size");
        App.PerformanceDashboard.Chart averages = chart(charts, "question-averages");
        check(series(averages).get(0).get("data").equals(List.of(76.67)),
                "question averages use available question marks before final penalties and exclude missing results");
        check(map(averages.options().get("xAxis")).get("max").equals(100),
                "question averages use a percentage scale rather than counting tests or students");
        check(series(chart(App.PerformanceDashboard.charts(zeroWeight), "question-averages")).get(0).get("data")
                        .equals(List.of(76.67)),
                "zero-maximum questions do not dilute the average");
        check(charts.stream().noneMatch(chart -> chart.key().equals("issues")),
                "the grading issues chart is excluded from the dashboard");

        PartResult compileA = new PartResult("Q1a", "Q1", "Tester", 10, 0, GradeStatus.COMPILE_ERROR,
                List.of(new TestCaseResult(1, "not reached", "", "", TestOutcome.NOT_RUN, "")), List.of(), "");
        PartResult compileB = new PartResult("Q1b", "Q1", "Tester", 10, 0, GradeStatus.COMPILE_ERROR,
                List.of(new TestCaseResult(2, "not reached", "", "", TestOutcome.EXCEPTION, "")), List.of(), "");
        StudentResult broken = new StudentResult("private-student", "", List.of(new QuestionResult("Q1", 1, List.of(compileA, compileB))),
                0, List.of(), List.of());
        List<App.PerformanceDashboard.Chart> problems = App.PerformanceDashboard.charts(List.of(broken));
        check(fullMarkValue(List.of(broken)).get("value").equals(0.0),
                "grading failures with available marks count as students without full marks");
        check(series(chart(problems, "question-averages")).get(0).get("data").equals(List.of(0.0)),
                "a zero-score compilation failure remains a zero in question averages");
        check(problems.stream().noneMatch(value -> value.options().toString().contains("private-student")),
                "class graphs do not include individual student identities");

        for (App.PerformanceDashboard.Chart value : charts) {
            check(map(value.options().get("tooltip")).get("renderMode").equals("richText"),
                    "chart tooltips render report labels as text");
            check(Boolean.TRUE.equals(map(value.options().get("aria")).get("enabled")),
                    "each chart has an accessible description");
        }
        for (List<StudentResult> empty : List.of(List.<StudentResult>of(), List.of(unscored))) {
            String summary = App.PerformanceDashboard.overview(empty, 50);
            check(summary.contains("N/A") && !summary.contains("NaN") && !summary.contains("Infinity"),
                    "an unassessable cohort does not show fabricated percentage statistics");
            for (App.PerformanceDashboard.Chart value : App.PerformanceDashboard.charts(empty)) finite(value.options());
            check(!chart(App.PerformanceDashboard.charts(empty), "distribution").emptyNotice().isBlank()
                            && !chart(App.PerformanceDashboard.charts(empty), "full-marks").emptyNotice().isBlank()
                            && !chart(App.PerformanceDashboard.charts(empty), "question-averages").emptyNotice().isBlank(),
                    "missing marks, full-marks percentages and question averages have explicit empty states");
            check(summary.contains("Minimum score</div><div class='pd-value'>N/A</div>")
                            && summary.contains("Maximum score</div><div class='pd-value'>N/A</div>"),
                    "unavailable minimum and maximum totals are not displayed as zero");
        }
        sevenSubmissions();
        savedRun(cohort);
        System.out.println("PerformanceDashboardTest: " + checks + " checks passed.");
    }

    private static App.PerformanceDashboard.Chart chart(List<App.PerformanceDashboard.Chart> charts, String key) {
        return charts.stream().filter(chart -> chart.key().equals(key)).findFirst().orElseThrow();
    }

    private static void sevenSubmissions() {
        List<StudentResult> students = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            List<TestCaseResult> tests = new ArrayList<>();
            for (int test = 1; test <= 3; test++) {
                tests.add(new TestCaseResult(test, "input", "expected", "actual",
                        i < 6 || test == 1 ? TestOutcome.PASSED : TestOutcome.FAILED, ""));
            }
            PartResult first = new PartResult("Q1a", "Q1", "Tester", 3, i < 6 ? 3 : 1,
                    i < 6 ? GradeStatus.FULL_MARKS : GradeStatus.PARTIAL, tests, List.of(), "");
            List<QuestionResult> questions = new ArrayList<>();
            questions.add(new QuestionResult("Q1", 2, List.of(first)));
            if (i < 6) {
                PartResult second = new PartResult("Q2a", "Q2", "Tester", i == 5 ? 0 : 10,
                        i < 2 ? 10 : i < 4 ? 5 : 0,
                        i < 2 ? GradeStatus.FULL_MARKS : i < 4 ? GradeStatus.PARTIAL
                                : i == 4 ? GradeStatus.COMPILE_ERROR : GradeStatus.NOT_GRADED,
                        List.of(), List.of(), "");
                questions.add(new QuestionResult("Q2", 1, List.of(second)));
            }
            students.add(new StudentResult("student-" + i, "", questions, i == 0 ? 1 : 0,
                    i == 0 ? List.of("deduction") : List.of(), List.of()));
        }
        long passedTests = students.stream().flatMap(student -> student.parts().stream()).mapToLong(PartResult::passedTests).sum();
        check(passedTests == 19, "seven-submission regression reproduces 19 passed individual test cases");
        App.PerformanceDashboard.Chart results = chart(App.PerformanceDashboard.charts(students), "question-averages");
        check(series(results).get(0).get("data").equals(List.of(90.48, 60.0)),
                "averages use each student's question score once, before penalties, and exclude unassessable questions");
        check(fullMarkValue(students).get("value").equals(85.71)
                        && fullMarkValue(students).get("name").equals("Q1 · 6 out of 7 students"),
                "six out of seven students display as 85.71 percent before penalties");
    }

    private static Map<String, Object> fullMarkValue(List<StudentResult> students) {
        return records(series(chart(App.PerformanceDashboard.charts(students), "full-marks")).get(0).get("data")).get(0);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) { return (Map<String, Object>) value; }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> records(Object value) { return (List<Map<String, Object>>) value; }

    private static List<Map<String, Object>> series(App.PerformanceDashboard.Chart chart) {
        return records(chart.options().get("series"));
    }

    private static void finite(Object value) {
        if (value instanceof Map<?, ?> values) values.values().forEach(PerformanceDashboardTest::finite);
        else if (value instanceof List<?> values) values.forEach(PerformanceDashboardTest::finite);
        else if (value instanceof Number number && !Double.isFinite(number.doubleValue())) {
            throw new AssertionError("Chart data contains a non-finite value");
        }
    }

    private static StudentResult student(String username, double score, double penalty, List<String> reasons, List<String> flags) {
        List<TestCaseResult> tests = List.of(
                new TestCaseResult(1, "passing input", "yes", "yes", TestOutcome.PASSED, ""),
                new TestCaseResult(2, "failing input", "yes", "no", TestOutcome.FAILED, ""),
                new TestCaseResult(3, "not reached", "yes", "", TestOutcome.NOT_RUN, ""));
        PartResult part = new PartResult("Q1a", "Q1", "Tester", 10, score,
                score >= 10 ? GradeStatus.FULL_MARKS : score > 0 ? GradeStatus.PARTIAL : GradeStatus.ZERO,
                tests, List.of(), "tester output");
        return new StudentResult(username, "", List.of(new QuestionResult("Q1", 2, List.of(part))), penalty, reasons, flags);
    }

    private static void savedRun(List<StudentResult> students) throws Exception {
        Path root = Files.createTempDirectory("performance-dashboard-");
        try {
            ResultStore store = new ResultStore(root);
            Path folder = store.save(new GradingRun("20261029-120000", LocalDateTime.of(2026, 10, 29, 12, 0),
                    "dashboard fixture", students.subList(0, 3)));
            Map<Path, byte[]> before = new LinkedHashMap<>();
            try (var paths = Files.walk(folder)) {
                for (Path file : paths.filter(Files::isRegularFile).toList()) before.put(file, Files.readAllBytes(file));
            }
            GradingRun loaded = store.load(folder);
            check(App.PerformanceDashboard.overview(loaded.students(), 75).contains("73.33%")
                            && series(chart(App.PerformanceDashboard.charts(loaded.students()), "distribution"))
                                    .get(0).get("data").equals(List.of(0, 0, 1, 1, 1)),
                    "charts built from a real saved run preserve authoritative final grades");
            for (var entry : before.entrySet()) {
                check(Arrays.equals(entry.getValue(), Files.readAllBytes(entry.getKey())),
                        "dashboard rendering does not rewrite saved results");
            }
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path file : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            }
        }
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }
}

package grading;

import java.util.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;

import analytics.*;
import execution.ProcessTestExecutor;
import model.*;

/**
 * Self-checking tests for the grading engine and analytics. No external libraries:
 * run with test-grading.bat / test-grading.sh from the project root.
 */
public final class GradingSelfTest {

    private static int checks = 0;
    private static int failures = 0;

    private GradingSelfTest() {
    }

    public static void main(String[] args) throws Exception {
        parser();
        inspector();
        engineRules();
        studentTotals();
        statistics();
        histogram();
        classAnalytics();
        csvAndStore();
        roster();
        executor();

        System.out.println();
        System.out.println(failures == 0
                ? "ALL " + checks + " CHECKS PASSED"
                : failures + " OF " + checks + " CHECK(S) FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    // ------------------------------------------------------------------ parser

    private static void parser() {
        section("TesterOutputParser");
        TesterOutputParser parser = new TesterOutputParser();

        TesterOutput full = parser.parse(String.join("\n",
                "-------------------------------------------------------",
                "---------------------- Q1a ----------------------------",
                "Test 1: getIsogramWords([alice, ben, cathy])",
                "Expected  :|[alice, ben, cathy]|",
                "Actual    :|[alice, ben, cathy]|",
                "Passed",
                "-------------------------------------------------------",
                "Test 2: getIsogramWords([ellen, alan, zoe])",
                "debug print from student code",
                "Expected  :|[zoe]|",
                "Actual    :|[]|",
                "Failed",
                "-------------------------------------------------------",
                "Test 3: getIsogramWords(null)",
                "Failed -> Exception",
                "-------------------------------------------------------",
                "1.0", ""));
        check(full.testCases().size() == 3, "three test cases parsed");
        check(full.passedCount() == 1, "one passed");
        check(full.reportedScore().equals(OptionalDouble.of(1.0)), "score line read as 1.0");
        check(full.testCases().get(1).actual().equals("[]"), "actual value kept without pipes");
        check(full.testCases().get(1).outcome() == TestOutcome.FAILED, "plain Failed");
        check(full.testCases().get(2).outcome() == TestOutcome.EXCEPTION, "Failed -> Exception");

        TesterOutput dataException = parser.parse("Test 1: getTopStudent(is442.txt, IS101)\n"
                + "Failed -> Expecting a Data Exception\n0.0\n");
        check(dataException.testCases().get(0).outcome() == TestOutcome.FAILED
                && dataException.testCases().get(0).detail().equals("Expecting a Data Exception"),
                "Failed -> reason kept as detail");

        TesterOutput killed = parser.parse("Test 1: a()\nPassed\n-----\nTest 2: b()\nExpected  :|1|\n");
        check(!killed.finished(), "no score line means unfinished");
        check(killed.testCases().get(1).outcome() == TestOutcome.NOT_RUN, "test without verdict is NOT_RUN");

        TesterOutput multiLine = parser.parse("Test 1: show()\nExpected  :|line one\nline two|\n"
                + "Actual    :|line one\nline two|\nPassed\n1.0");
        check(multiLine.testCases().get(0).expected().equals("line one\nline two"), "multi-line expected value");

        TesterOutput crlf = parser.parse("Test 1: a()\r\nPassed\r\n3.0\r\n");
        check(crlf.passedCount() == 1 && crlf.reportedScore().getAsDouble() == 3.0, "CRLF output");

        check(parser.parse("").testCases().isEmpty() && !parser.parse("").finished(), "empty output");
        check(parser.parse(null).testCases().isEmpty(), "null output");
    }

    // --------------------------------------------------------------- inspector

    private static void inspector() throws IOException {
        section("TesterInfoReader");
        TesterInfoReader inspector = new TesterInfoReader("Tester.java");
        List<String> questions = List.of("Q1", "Q2", "Q3");

        Path testers = Path.of("data/Tester-Files");
        if (Files.isDirectory(testers)) {
            Map<String, double[]> expected = Map.of(
                    "Q1aTester.java", new double[] {3, 3},
                    "Q1bTester.java", new double[] {3, 3},
                    "Q2aTester.java", new double[] {5, 5},
                    "Q2bTester.java", new double[] {5, 5},
                    "Q3Tester.java", new double[] {4, 4});
            for (Map.Entry<String, double[]> e : expected.entrySet()) {
                TesterInfo spec = inspector.inspect(testers.resolve(e.getKey()), questions);
                check(spec.testCount() == e.getValue()[0] && spec.maxMarks() == e.getValue()[1],
                        e.getKey() + " -> " + spec.testCount() + " tests, " + spec.maxMarks() + " marks");
            }
            check(inspector.inspect(testers.resolve("Q2bTester.java"), questions).question().equals("Q2"),
                    "Q2b belongs to Q2");
        } else {
            System.out.println("  (skipped course testers: run from the project root)");
        }

        Path temp = Files.createTempDirectory("inspector");
        Path synthetic = temp.resolve("Q10aTester.java");
        Files.writeString(synthetic, String.join("\n",
                "public class Q10aTester extends Q10a {",
                "  // score += 99;  commented out, must not count",
                "  /* score += 50; */",
                "  static double score;",
                "  public static void main(String[] a) {",
                "    System.out.printf(\"Test %d: x%n\", 1); score += 0.5;",
                "    System.out.printf(\"Test %d: y%n\", 2); score += 1.5;",
                "  }",
                "}"));
        TesterInfo spec = inspector.inspect(synthetic, List.of("Q1", "Q10"));
        check(spec.part().equals("Q10a") && spec.question().equals("Q10"), "Q10a maps to Q10, not Q1");
        check(spec.testCount() == 2 && approx(spec.maxMarks(), 2.0), "fractional increments summed, comments ignored");
        check(approx(spec.marksPerTest(), 1.0), "marks per test");

        Path variable = temp.resolve("BonusTester.java");
        Files.writeString(variable, "class BonusTester { void t(){ score += weight; } }");
        check(Double.isNaN(inspector.inspect(variable, List.of()).maxMarks()), "non-literal increment -> unknown max");
        check(TesterInfoReader.questionFor("Q1a", List.of("Q1", "Q10")).equals("Q1"), "Q1a -> Q1");
        check(TesterInfoReader.questionFor("Lab3b", List.of()).equals("Lab3"), "fallback prefix Lab3b -> Lab3");
    }

    // ------------------------------------------------------------ engine rules

    private static final TesterInfo Q1A = new TesterInfo("Q1aTester", "Q1a", "Q1", Path.of("Q1aTester.java"), 4, 4);
    private static final TesterInfo Q1B = new TesterInfo("Q1bTester", "Q1b", "Q1", Path.of("Q1bTester.java"), 2, 2);
    private static final TesterInfo Q2 = new TesterInfo("Q2Tester", "Q2", "Q2", Path.of("Q2Tester.java"), 3, 6);

    private static MarkingScheme scheme(boolean partial, Map<AnomalyType, Double> penalties) {
        return MarkingScheme.of(List.of(Q2, Q1B, Q1A), List.of("Q1", "Q2"), Map.of("Q2", 1.0), penalties, partial);
    }

    private static String output(int tests, int passed, boolean finished) {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= tests; i++) {
            sb.append("Test ").append(i).append(": f(").append(i).append(")\n");
            sb.append(i <= passed ? "Passed\n" : "Failed\n");
        }
        if (finished) {
            sb.append(passed).append(".0\n");
        }
        return sb.toString();
    }

    private static ExecutionResult run(String tester, ExecutionStatus status, String stdout) {
        return new ExecutionResult("amy", tester, status, status == ExecutionStatus.COMPLETED ? 0 : 1, stdout,
                "", "", 10, false);
    }

    private static void engineRules() {
        section("GradingEngine rules");
        GradingEngine engine = new GradingEngine(scheme(true, Map.of()));

        PartResult full = engine.gradePart(Q1A, run("Q1aTester", ExecutionStatus.COMPLETED, output(4, 4, true)));
        check(full.awarded() == 4 && full.status() == GradeStatus.FULL_MARKS, "all passed -> full marks");

        PartResult partial = engine.gradePart(Q1A, run("Q1aTester", ExecutionStatus.COMPLETED, output(4, 1, true)));
        check(partial.awarded() == 1 && partial.status() == GradeStatus.PARTIAL, "1 of 4 -> partial 1");

        PartResult zero = engine.gradePart(Q1A, run("Q1aTester", ExecutionStatus.COMPLETED, output(4, 0, true)));
        check(zero.awarded() == 0 && zero.status() == GradeStatus.ZERO, "none passed -> zero");

        PartResult mismatch = engine.gradePart(Q1A, run("Q1aTester", ExecutionStatus.COMPLETED,
                "Test 1: f()\nPassed\nTest 2: g()\nPassed\nTest 3: h()\nFailed\nTest 4: i()\nFailed\n1.0\n"));
        check(mismatch.awarded() == 1, "reported score wins over Passed count");
        boolean hasMismatchRemark = false;
        for (var r : mismatch.remarks()) {
            if (r.contains("reported 1 but 2")) {
                hasMismatchRemark = true;
                break;
            }
        }
        check(hasMismatchRemark, "mismatch flagged");

        PartResult tooHigh = engine.gradePart(Q1A, run("Q1aTester", ExecutionStatus.COMPLETED, output(4, 4, false)
                + "9.0\n"));
        boolean hasClampedRemark = false;
        for (var r : tooHigh.remarks()) {
            if (r.contains("clamped")) {
                hasClampedRemark = true;
                break;
            }
        }
        check(tooHigh.awarded() == 4 && hasClampedRemark,
                "score above max is clamped and flagged");

        PartResult timeout = engine.gradePart(Q2, run("Q2Tester", ExecutionStatus.TIMEOUT,
                "Test 1: a()\nPassed\nTest 2: b()\n"));
        check(timeout.status() == GradeStatus.TIMEOUT && timeout.awarded() == 2, "timeout: 1 passed x 2 marks");
        check(timeout.testCases().size() == 3
                && timeout.testCases().get(2).outcome() == TestOutcome.NOT_RUN, "unreached test listed as not run");

        GradingEngine strict = new GradingEngine(scheme(false, Map.of()));
        PartResult noPartial = strict.gradePart(Q2, run("Q2Tester", ExecutionStatus.TIMEOUT, "Test 1: a()\nPassed\n"));
        check(noPartial.awarded() == 0 && noPartial.remarks().get(0).contains("no partial credit"),
                "partial credit off -> 0");

        PartResult crash = engine.gradePart(Q2, new ExecutionResult("amy", "Q2Tester", ExecutionStatus.RUNTIME_ERROR,
                1, "Test 1: a()\nPassed\nTest 2: b()\n", "Exception in thread \"main\" java.lang.StackOverflowError",
                "", 5, false));
        check(crash.status() == GradeStatus.RUNTIME_ERROR && crash.awarded() == 2
                && crash.remarks().get(0).contains("StackOverflowError"), "crash keeps passed tests and names the error");

        PartResult exited = engine.gradePart(Q2, run("Q2Tester", ExecutionStatus.COMPLETED, "Test 1: a()\nPassed\n"));
        check(exited.status() == GradeStatus.RUNTIME_ERROR && exited.remarks().get(0).contains("System.exit"),
                "exit 0 without a score line is treated as a crash");

        PartResult compile = engine.gradePart(Q1A, new ExecutionResult("amy", "Q1aTester",
                ExecutionStatus.COMPILE_ERROR, -1, "", "", "C:\\tmp\\x\\Q1a.java:5: error: ';' expected\n  int x\n", 5,
                false));
        check(compile.awarded() == 0 && compile.status() == GradeStatus.COMPILE_ERROR
                && compile.remarks().get(0).equals("Q1a.java:5: error: ';' expected"),
                "compile error -> 0 with the first error, path stripped");
        check(compile.testCases().size() == 4, "compile error still lists every test as not run");

        PartResult missing = engine.gradePart(Q1A, ExecutionResult.notRun("amy", "Q1aTester",
                ExecutionStatus.MISSING_SOURCE, "Q1a.java not found in Q1"));
        check(missing.status() == GradeStatus.MISSING && missing.remarks().get(0).equals("Q1a.java not found in Q1"),
                "missing source -> MISSING with reason");

        PartResult notRun = engine.gradePart(Q1A, null);
        check(notRun.status() == GradeStatus.NOT_GRADED && notRun.awarded() == 0, "no execution -> not graded");

        TesterInfo unknown = new TesterInfo("XTester", "X", "X", Path.of("XTester.java"), 2, Double.NaN);
        PartResult unknownMax = engine.gradePart(unknown, run("XTester", ExecutionStatus.COMPLETED, output(2, 2, true)));
        boolean hasUnknownMaximumRemark = false;
        for (var r : unknownMax.remarks()) {
            if (r.contains("grading.max.X")) {
                hasUnknownMaximumRemark = true;
                break;
            }
        }
        check(unknownMax.maxMarks() == 0 && hasUnknownMaximumRemark,
                "unknown max is flagged with the config key to set");

        PartResult truncated = engine.gradePart(Q1A, new ExecutionResult("amy", "Q1aTester",
                ExecutionStatus.COMPLETED, 0, output(4, 4, true), "", "", 5, true));
        boolean hasTruncationRemark = false;
        for (var r : truncated.remarks()) {
            if (r.contains("cut off")) {
                hasTruncationRemark = true;
                break;
            }
        }
        check(hasTruncationRemark, "truncated output flagged");
    }

    private static void studentTotals() {
        section("Student totals, weights and penalties");
        MarkingScheme weighted = MarkingScheme.of(List.of(Q1A, Q1B, Q2), List.of("Q1", "Q2"),
                Map.of("Q2", 0.5), Map.of(AnomalyType.MISSING_HEADER, 0.5), true);
        GradingEngine engine = new GradingEngine(weighted);

        StudentResult s = engine.grade("amy.tan.2025", "G1", List.of(
                run("Q1aTester", ExecutionStatus.COMPLETED, output(4, 3, true)),
                run("Q1bTester", ExecutionStatus.COMPLETED, output(2, 2, true)),
                run("Q2Tester", ExecutionStatus.COMPLETED,
                        "Test 1: a()\nPassed\nTest 2: b()\nPassed\nTest 3: c()\nFailed\n4.0\n")),
                List.of(new Anomaly(AnomalyType.MISSING_HEADER, "Q1/Q1a.java", true),
                        new Anomaly(AnomalyType.MISSING_HEADER, "Q1/Q1b.java", true),
                        new Anomaly(AnomalyType.MISSING_FILE, "Q3/Q3.java", false)));

        check(s.questions().get(0).question().equals("Q1") && s.questions().get(1).question().equals("Q2"),
                "questions follow config order");
        check(s.questions().get(0).parts().get(0).part().equals("Q1a"), "parts sorted within a question");
        check(s.question("Q1").get().awarded() == 5 && s.question("Q1").get().maxMarks() == 6, "Q1 = Q1a + Q1b");
        check(s.question("Q2").get().awarded() == 2 && s.question("Q2").get().maxMarks() == 3, "Q2 weighted x0.5");
        check(s.penalty() == 1 && s.penaltyReasons().size() == 2, "penalty per occurrence");
        check(s.total() == 6 && s.maxTotal() == 9, "total = 5 + 2 - 1 of 9");
        check(approx(s.percent(), 600.0 / 9), "percentage");
        boolean hasMissingFileFlag = false;
        for (var f : s.flags()) {
            if (f.contains("Required Java file is missing")) {
                hasMissingFileFlag = true;
                break;
            }
        }
        check(hasMissingFileFlag,
                "unfixed submission problem flagged");
        boolean hasNoHeaderFlag = true;
        for (var f : s.flags()) {
            if (f.contains("no name/email header")) {
                hasNoHeaderFlag = false;
                break;
            }
        }
        check(hasNoHeaderFlag, "auto-fixed problem not flagged");

        StudentResult floor = new GradingEngine(MarkingScheme.of(List.of(Q1B), List.of(), Map.of(),
                Map.of(AnomalyType.WRONG_FOLDER_NAME, 5.0), true)).grade("bob", Roster.UNASSIGNED,
                List.of(run("Q1bTester", ExecutionStatus.COMPLETED, output(2, 1, true))),
                List.of(new Anomaly(AnomalyType.WRONG_FOLDER_NAME, "", true)));
        check(floor.total() == 0, "total never below zero");

        StudentResult nothing = engine.grade("ghost", "G2", List.of(), List.of());
        boolean allPartsNotGraded = true;
        for (var p : nothing.parts()) {
            if (!(p.status() == GradeStatus.NOT_GRADED)) {
                allPartsNotGraded = false;
                break;
            }
        }
        check(nothing.total() == 0 && allPartsNotGraded,
                "no executions -> every part not graded");
    }

    // --------------------------------------------------------------- analytics

    private static void statistics() {
        section("Statistics");
        Statistics s = Statistics.of(2, 4, 4, 4, 5, 5, 7, 9);
        check(s.mean() == 5, "mean 5");
        check(s.median() == 4.5, "median 4.5");
        check(s.stdDev() == 2, "population sd 2");
        check(approx(s.sampleStdDev(), Math.sqrt(32.0 / 7)), "sample sd");
        check(s.min() == 2 && s.max() == 9, "min/max");
        check(s.q1() == 4 && s.q3() == 5.5, "quartiles (PERCENTILE.INC)");
        check(s.modes().equals(List.of(4.0)), "mode 4");
        check(approx(s.zScore(9), 2), "z-score");
        check(s.skewness() > 0, "right-skewed sample");

        Statistics one = Statistics.of(7);
        check(one.median() == 7 && one.stdDev() == 0 && one.skewness() == 0 && one.zScore(7) == 0,
                "single value");
        Statistics empty = Statistics.of();
        check(empty.isEmpty() && Double.isNaN(empty.mean()) && Double.isNaN(empty.median()), "empty -> NaN");
        check(Statistics.of(1, 2, 3, 4).percentile(90) == 3.7, "interpolated percentile");
    }

    private static void histogram() {
        section("Histogram and bell curve");
        double[] values = {5, 15, 15, 45, 55, 55, 55, 65, 95, 100};
        Histogram h = Histogram.of(values, 0, 100, 10);
        int sum = 0;
        for (int i = 0; i < h.bins(); i++) {
            sum += h.count(i);
        }
        check(sum == values.length, "every value lands in a bin");
        check(h.count(9) == 2, "100 goes in the last bin");
        check(h.count(5) == 3, "55 x3 in the 50-60 bin");
        check(h.label(0).equals("0-10"), "bin label");
        check(approx(Histogram.normalCdf(0), 0.5) && Math.abs(Histogram.normalCdf(1.96) - 0.975) < 1e-3,
                "normal CDF");

        double expected = 0;
        Histogram wide = Histogram.of(new double[] {40, 50, 60}, -1000, 1000, 20);
        for (int i = 0; i < wide.bins(); i++) {
            expected += wide.expected(i);
        }
        check(Math.abs(expected - 3) < 1e-3, "bell-curve counts sum to n over a wide range");

        Histogram flat = Histogram.of(new double[] {50, 50}, 0, 100, 10);
        check(flat.expected(5) == 2, "zero spread puts the whole curve in one bin");
    }

    private static StudentResult student(String name, String section, double q1a, double q2) {
        PartResult a = new PartResult("Q1a", "Q1", "Q1aTester", 4, q1a, GradeStatus.forScore(q1a, 4),
                List.of(new TestCaseResult(1, "f()", "", "", q1a > 0 ? TestOutcome.PASSED : TestOutcome.FAILED, "")),
                List.of(), "");
        PartResult b = new PartResult("Q2", "Q2", "Q2Tester", 6, q2, GradeStatus.forScore(q2, 6),
                List.of(new TestCaseResult(1, "g()", "", "", q2 >= 6 ? TestOutcome.PASSED : TestOutcome.FAILED, "")),
                List.of(), "");
        return new StudentResult(name, section, List.of(new QuestionResult("Q1", 1, List.of(a)),
                new QuestionResult("Q2", 1, List.of(b))), 0, List.of(), List.of());
    }

    private static List<StudentResult> sampleClass() {
        return List.of(
                student("a", "G1", 4, 6),
                student("b", "G1", 4, 3),
                student("c", "G1", 2, 3),
                student("d", "G2", 4, 1),
                student("e", "G2", 0, 0),
                student("f", "G2", 2, 6));
    }

    private static void classAnalytics() {
        section("ClassAnalytics");
        ClassAnalytics a = ClassAnalytics.compute(sampleClass());
        check(a.size() == 6 && a.maxTotal() == 10, "six students out of 10");
        check(approx(a.totals().mean(), 35.0 / 6), "mean total");

        ItemAnalytics q1 = a.questions().get(0);
        ItemAnalytics q2 = a.questions().get(1);
        check(approx(q1.facility(), 16.0 / 24), "Q1 facility = mean / max");
        check(approx(q2.facility(), 19.0 / 36), "Q2 facility");
        check(a.hardestQuestion().get().name().equals("Q2") && a.easiestQuestion().get().name().equals("Q1"),
                "hardest and easiest question");
        check(approx(q1.fullMarksRate(), 0.5) && approx(q1.zeroRate(), 1.0 / 6), "full and zero rates");
        // ranked by total: a 10, f 8, b 7, c 5, d 5, e 0 -> upper pair a, f; lower pair d, e
        check(q2.discrimination() > 0, "Q2 separates strong from weak students");
        check(a.parts().get(0).testCases().get(0).attempts() == 6
                && a.parts().get(0).testCases().get(0).passed() == 5, "test case pass counts");
        check(a.hardestTestCases(1).get(0).part().equals("Q2"), "hardest test case is in Q2");

        List<StudentStanding> st = a.standings();
        check(st.get(0).student().username().equals("a") && st.get(0).rank() == 1, "top student ranked 1");
        List<Integer> tiedRanks = new ArrayList<>();
        for (StudentStanding standing : st) {
            if (standing.student().total() == 5) {
                tiedRanks.add(standing.rank());
            }
        }
        check(tiedRanks.equals(List.of(4, 4)), "tied totals share rank 4");
        check(approx(a.passRate(), 5.0 / 6), "pass rate at 50%");
        check(a.atRisk().get(0).student().username().equals("e"), "weakest at-risk first");

        ClassAnalytics g2 = ClassAnalytics.compute(sampleClass(), "g2", ClassAnalytics.Settings.DEFAULT);
        check(g2.size() == 3 && g2.section().get().equals("g2"), "section filter is case-insensitive");
        check(g2.sections().size() == 2, "section comparison always covers the whole class");

        ClassAnalytics none = ClassAnalytics.compute(List.of());
        check(none.size() == 0 && none.questions().isEmpty() && Double.isNaN(none.passRate()), "empty class");
    }

    // ------------------------------------------------------------ persistence

    private static void csvAndStore() throws IOException {
        section("CSV and ResultStore");
        String[] tricky = {"plain", "comma, inside", "quote \"here\"", "line\nbreak", "=SUM(A1)", "-1.5", "'=x",
            "", "@cmd"};
        String line = Csv.row((Object[]) tricky);
        List<String> back = Csv.parse(line + "\n").get(0);
        check(back.equals(List.of(tricky)), "CSV round trip of tricky values");
        check(line.contains("\"'=SUM(A1)\""), "formula-looking text is neutralised for spreadsheets");
        check(line.contains(",-1.5,"), "negative numbers left alone");

        TestCaseResult tc = new TestCaseResult(2, "f(\"a,b\")", "[x,\ny]", "=1+1", TestOutcome.FAILED, "why, \"so\"");
        PartResult part = new PartResult("Q1a", "Q1", "Q1aTester", 3, 1.5, GradeStatus.PARTIAL,
                List.of(new TestCaseResult(1, "g()", "1", "1", TestOutcome.PASSED, ""), tc),
                List.of("1/2 tests passed", "Review: something, odd"), "raw\noutput \u00e9");
        StudentResult s = new StudentResult("2023-2024-amy.tan.2025", "G1",
                List.of(new QuestionResult("Q1", 2, List.of(part))), 0.5, List.of("-0.5 header"),
                List.of("Q1a: Review, please", "second flag"));
        GradingRun run = GradingRun.create("data/x", List.of(s, student("zed", "G2", 4, 6)));

        Path root = Files.createTempDirectory("store");
        ResultStore store = new ResultStore(root);
        Path saved = store.save(run);
        Path second = store.save(run);
        check(!saved.equals(second), "same-second runs get distinct folders");
        check(store.listRuns().size() == 2 && store.latestRun().isPresent(), "runs listed");

        GradingRun loaded = store.load(saved);
        StudentResult l = loaded.student("2023-2024-amy.tan.2025").orElseThrow();
        check(loaded.students().size() == 2, "both students reloaded");
        check(l.total() == s.total() && l.maxTotal() == s.maxTotal(), "totals survive (weight kept)");
        check(l.section().equals("G1") && l.penalty() == 0.5, "section and penalty survive");
        check(l.flags().equals(s.flags()) && l.penaltyReasons().equals(s.penaltyReasons()), "flags survive");
        PartResult lp = l.part("Q1a").orElseThrow();
        check(lp.status() == GradeStatus.PARTIAL && lp.remarks().equals(part.remarks()), "status and remarks survive");
        check(lp.testCases().get(1).equals(tc), "test case with commas, quotes, newlines survives");
        check(lp.rawOutput().equals(part.rawOutput()), "raw output survives (UTF-8)");
        check(loaded.runId().equals(saved.getFileName().toString()), "run id matches folder");

        Path sheet = root.resolve("marks.csv");
        store.writeScores(loaded, sheet);
        List<List<String>> rows = Csv.read(sheet);
        check(rows.get(0).containsAll(List.of("username", "section", "Q1a", "Q1 total", "total", "percent")),
                "marks sheet header");
        check(rows.size() == 3, "marks sheet has one row per student");

        boolean threw = false;
        try {
            store.load(root);
        } catch (IOException e) {
            threw = e.getMessage().contains("Not a saved grading run");
        }
        check(threw, "loading a non-run folder gives a readable error");
    }

    private static void roster() throws IOException {
        section("Roster");
        Path file = Files.createTempFile("roster", ".csv");
        Files.writeString(file, "username,section\n# comment\namy.tan.2025,G1\nBOB.LEE.2024, G2 \n",
                StandardCharsets.UTF_8);
        Roster roster = Roster.load(file);
        check(roster.size() == 2, "header and comment skipped");
        check(roster.sectionOf("amy.tan.2025").equals("G1"), "exact match");
        check(roster.sectionOf("2023-2024-bob.lee.2024").equals("G2"), "term-prefixed zip name matches, trimmed");
        check(roster.sectionOf("someone.else").equals(Roster.UNASSIGNED), "unknown -> Unassigned");
        check(Roster.load(null).size() == 0 && Roster.load(file.resolveSibling("nope.csv")).size() == 0,
                "missing roster -> empty");
    }

    // ---------------------------------------------------------------- executor

    private static void executor() throws IOException {
        section("ProcessTestExecutor (runs real JVMs, a few seconds)");
        Path root = Files.createTempDirectory("exec");
        Path testerDir = Files.createDirectories(root.resolve("testers"));
        Path tester = testerDir.resolve("QxTester.java");
        Files.writeString(tester, String.join("\n",
                "public class QxTester extends Qx {",
                "  private static double score;",
                "  public static void main(String[] args) {",
                "    System.out.printf(\"Test %d: twice(2)%n\", 1);",
                "    try { if (twice(2) == 4) { score += 1; System.out.println(\"Passed\"); }",
                "          else System.out.println(\"Failed\"); } catch (Exception e) { System.out.println(\"Failed -> Exception\"); }",
                "    System.out.printf(\"Test %d: data()%n\", 2);",
                "    try { if (data().equals(\"hello\")) { score += 1; System.out.println(\"Passed\"); }",
                "          else System.out.println(\"Failed\"); } catch (Exception e) { System.out.println(\"Failed -> Exception\"); }",
                "    System.out.println(score);",
                "  }",
                "}"));

        ProcessTestExecutor executor = new ProcessTestExecutor(Duration.ofSeconds(3), Duration.ofSeconds(30), 64 * 1024);
        TesterInfoReader inspector = new TesterInfoReader("Tester.java");
        TesterInfo spec = inspector.inspect(tester, List.of("Qx"));
        GradingEngine engine = new GradingEngine(MarkingScheme.of(List.of(spec), List.of("Qx"), Map.of(), Map.of(),
                true));

        Path good = student(root, "good", "static int twice(int x) { return x * 2; }\n"
                + "static String data() throws Exception { return java.nio.file.Files.readString("
                + "java.nio.file.Path.of(\"data.txt\")).trim(); }");
        Files.writeString(good.resolve("data.txt"), "hello");
        Files.writeString(good.resolve("Qx.class"), "stale class file that must be ignored");
        ExecutionResult ok = executor.execute("good", good, tester);
        PartResult okPart = engine.gradePart(spec, ok);
        check(ok.status() == ExecutionStatus.COMPLETED, "completes (status " + ok.status() + ")");
        check(okPart.awarded() == 2 && okPart.status() == GradeStatus.FULL_MARKS,
                "reads data files from the question folder -> 2/2 (got " + okPart.awarded() + ")");

        Path broken = student(root, "broken", "static int twice(int x) { return x * 2 }\nstatic String data() { return \"\"; }");
        ExecutionResult ce = executor.execute("broken", broken, tester);
        check(ce.status() == ExecutionStatus.COMPILE_ERROR && ce.compilerOutput().contains("Qx.java"),
                "compile error reported with the student file");

        Path loop = student(root, "loop", "static int twice(int x) { return x * 2; }\n"
                + "static String data() { while (true) { } }");
        long t0 = System.nanoTime();
        ExecutionResult to = executor.execute("loop", loop, tester);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        PartResult toPart = engine.gradePart(spec, to);
        check(to.status() == ExecutionStatus.TIMEOUT && ms < 10_000, "infinite loop stopped (" + ms + " ms)");
        check(toPart.awarded() == 1 && toPart.status() == GradeStatus.TIMEOUT, "test 1 still credited after timeout");

        Path exits = student(root, "exits", "static int twice(int x) { System.exit(0); return 0; }\n"
                + "static String data() { return \"\"; }");
        PartResult exitPart = engine.gradePart(spec, executor.execute("exits", exits, tester));
        check(exitPart.status() == GradeStatus.RUNTIME_ERROR, "System.exit in student code is caught");

        Path empty = Files.createDirectories(root.resolve("empty/Qx"));
        check(executor.execute("empty", empty, tester).status() == ExecutionStatus.MISSING_SOURCE,
                "missing Qx.java -> MISSING_SOURCE");
        check(executor.execute("none", root.resolve("nope"), tester).status() == ExecutionStatus.MISSING_SOURCE,
                "missing folder -> MISSING_SOURCE");
    }

    private static Path student(Path root, String name, String body) throws IOException {
        Path dir = Files.createDirectories(root.resolve(name).resolve("Qx"));
        Files.writeString(dir.resolve("Qx.java"), "public class Qx {\n" + body + "\n}\n");
        return dir;
    }

    // ----------------------------------------------------------------- helpers

    private static void section(String name) {
        System.out.println();
        System.out.println("-- " + name);
    }

    private static void check(boolean condition, String message) {
        checks++;
        System.out.println((condition ? "PASS  " : "FAIL  ") + message);
        if (!condition) {
            failures++;
        }
    }

    private static boolean approx(double a, double b) {
        return Math.abs(a - b) < 1e-9;
    }
}

package marking;

import static testsupport.Check.*;

import java.nio.file.Path;
import java.util.*;
import model.*;

/**
 * Unit tests for mark calculation, mapped to the exam rules:
 * rule 5a  - automated grading, marks come from the tester only
 * rule 7   - only code that compiles is graded (compile error = 0 for that part)
 * Question totals: Q1 = 6, Q2 = 10, Q3 = 4, paper = 20 marks.
 */
public final class GradingEngineTest {

    public static void main(String[] args) {
        fullAndPartialMarks();
        compileErrorScoresZero();
        missingSourceScoresZero();
        timeoutGetsPartialCredit();
        timeoutWithoutPartialCredit();
        misleadingScoreIsClampedAndFlagged();
        earlyExitIgnoresReportedScore();
        penaltiesAndWeights();
        markMathAndStatus();
        done("GradingEngineTest");
    }

    /** The IS442 sample paper: Q1a 3, Q1b 3, Q2a 5, Q2b 5, Q3 4. */
    static MarkingScheme examScheme(boolean partial, Map<String, Double> weights, Map<AnomalyType, Double> penalties) {
        List<TesterInfo> parts = List.of(
                part("Q1a", "Q1", 3, 3), part("Q1b", "Q1", 3, 3),
                part("Q2a", "Q2", 5, 5), part("Q2b", "Q2", 5, 5),
                part("Q3", "Q3", 4, 4));
        return MarkingScheme.of(parts, List.of("Q1", "Q2", "Q3"), weights, penalties, partial);
    }

    static TesterInfo part(String part, String question, int tests, double max) {
        return new TesterInfo(part + "Tester", part, question, Path.of(part + "Tester.java"), tests, max,
                List.of(part + ".java"));
    }

    static String testerOutput(int passed, int total, double score) {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= total; i++) {
            sb.append("Test ").append(i).append(": call()\n");
            sb.append(i <= passed ? "Passed\n" : "Failed\n");
        }
        return sb.append(score).append('\n').toString();
    }

    static ExecutionResult completed(String tester, String stdout) {
        return new ExecutionResult("s", tester, ExecutionStatus.COMPLETED, 0, stdout, "", "", 10, false);
    }

    private static void fullAndPartialMarks() {
        section("tester score becomes the part mark; totals follow the paper");
        MarkingScheme scheme = examScheme(true, Map.of(), Map.of());
        equal(20.0, scheme.maxTotal(), "paper is out of 20");
        StudentResult r = new GradingEngine(scheme).grade("ping.lee.2023", StudentResult.UNASSIGNED_SECTION, List.of(
                completed("Q1aTester", testerOutput(3, 3, 3.0)),
                completed("Q1bTester", testerOutput(3, 3, 3.0)),
                completed("Q2aTester", testerOutput(4, 5, 4.0)),
                completed("Q2bTester", testerOutput(0, 5, 0.0)),
                completed("Q3Tester", testerOutput(4, 4, 4.0))), List.of());
        near(14.0, r.total(), "3+3+4+0+4");
        near(6.0, r.question("Q1").orElseThrow().awarded(), "Q1 out of 6");
        near(4.0, r.question("Q2").orElseThrow().awarded(), "Q2 total");
        equal(GradeStatus.FULL_MARKS, r.part("Q1a").orElseThrow().status(), "full marks status");
        equal(GradeStatus.PARTIAL, r.part("Q2a").orElseThrow().status(), "partial status");
        equal(GradeStatus.ZERO, r.part("Q2b").orElseThrow().status(), "zero status");
        near(70.0, r.percent(), "percent of 20");
        that(!r.needsReview(), "clean run needs no review");
    }

    private static void compileErrorScoresZero() {
        section("rule 7: part that does not compile scores 0, other parts still graded");
        GradingEngine engine = new GradingEngine(examScheme(true, Map.of(), Map.of()));
        ExecutionResult broken = new ExecutionResult("s", "Q1aTester", ExecutionStatus.COMPILE_ERROR, 1, "", "",
                "Q1a.java:12: error: ';' expected\n1 error\n", 5, false);
        StudentResult r = engine.grade("s", "", List.of(broken, completed("Q1bTester", testerOutput(3, 3, 3))),
                List.of());
        PartResult q1a = r.part("Q1a").orElseThrow();
        near(0.0, q1a.awarded(), "compile error gets 0");
        equal(GradeStatus.COMPILE_ERROR, q1a.status(), "status is compile error");
        contains(q1a.remarks().get(0), "Q1a.java:12: error", "first compiler error kept as the reason");
        near(3.0, r.part("Q1b").orElseThrow().awarded(), "Q1b unaffected");
        that(r.needsReview(), "compile error is flagged for review");
        equal(GradeStatus.NOT_GRADED, r.part("Q3").orElseThrow().status(), "tester with no run is not graded");
    }

    private static void missingSourceScoresZero() {
        section("missing answer file (rule 10b: do not rename files) scores 0");
        GradingEngine engine = new GradingEngine(examScheme(true, Map.of(), Map.of()));
        StudentResult r = engine.grade("s", "", List.of(ExecutionResult.notRun("s", "Q3Tester",
                ExecutionStatus.MISSING_SOURCE, "ShapeComparator.java not found in Q3")), List.of());
        PartResult q3 = r.part("Q3").orElseThrow();
        equal(GradeStatus.MISSING, q3.status(), "missing status");
        near(0.0, q3.awarded(), "missing gets 0");
        contains(q3.remarks().get(0), "ShapeComparator.java", "reason names the missing file");
    }

    private static void timeoutGetsPartialCredit() {
        section("timeout: tests that passed before the limit earn max/testCount each");
        GradingEngine engine = new GradingEngine(examScheme(true, Map.of(), Map.of()));
        ExecutionResult timeout = new ExecutionResult("s", "Q2aTester", ExecutionStatus.TIMEOUT, -1,
                "Test 1: getAverageAge(persons.txt, LEE)\nPassed\nTest 2: getAverageAge(persons.txt, Lee)\n",
                "", "", 3000, false);
        PartResult q2a = engine.grade("s", "", List.of(timeout), List.of()).part("Q2a").orElseThrow();
        equal(GradeStatus.TIMEOUT, q2a.status(), "timeout status");
        near(1.0, q2a.awarded(), "1 of 5 tests passed = 1 mark");
        equal(5, q2a.totalTests(), "unreached tests are listed");
    }

    private static void timeoutWithoutPartialCredit() {
        section("timeout with grading.partial.credit=false scores 0");
        GradingEngine engine = new GradingEngine(examScheme(false, Map.of(), Map.of()));
        ExecutionResult timeout = new ExecutionResult("s", "Q2aTester", ExecutionStatus.TIMEOUT, -1,
                "Test 1: x\nPassed\nTest 2: y\n", "", "", 3000, false);
        near(0.0, engine.grade("s", "", List.of(timeout), List.of()).part("Q2a").orElseThrow().awarded(),
                "no partial credit");
    }

    private static void misleadingScoreIsClampedAndFlagged() {
        section("student code printing a fake score is clamped to the max and flagged");
        GradingEngine engine = new GradingEngine(examScheme(true, Map.of(), Map.of()));
        PartResult q1a = engine.grade("s", "", List.of(completed("Q1aTester", testerOutput(1, 3, 99.0))),
                List.of()).part("Q1a").orElseThrow();
        near(3.0, q1a.awarded(), "clamped to max 3");
        that(q1a.remarks().stream().anyMatch(m -> m.contains("outside")), "out-of-range score flagged");
        that(q1a.remarks().stream().anyMatch(m -> m.contains("Passed")), "Passed count mismatch flagged");
    }

    private static void earlyExitIgnoresReportedScore() {
        section("System.exit in student code mid-run: reported score ignored, passed tests credited");
        GradingEngine engine = new GradingEngine(examScheme(true, Map.of(), Map.of()));
        ExecutionResult exited = completed("Q1aTester", "Test 1: a\nPassed\n");
        PartResult q1a = engine.grade("s", "", List.of(exited), List.of()).part("Q1a").orElseThrow();
        equal(GradeStatus.RUNTIME_ERROR, q1a.status(), "early exit treated as a runtime problem");
        near(1.0, q1a.awarded(), "credited the 1 passed test");
    }

    private static void penaltiesAndWeights() {
        section("configured anomaly penalties and question weights");
        MarkingScheme scheme = examScheme(true, Map.of("Q3", 2.0),
                Map.of(AnomalyType.MISSING_HEADER, 0.5, AnomalyType.WRONG_FOLDER_NAME, 1.0));
        equal(24.0, scheme.maxTotal(), "Q3 weighted x2 raises the max to 24");
        List<Anomaly> anomalies = List.of(new Anomaly(AnomalyType.MISSING_HEADER, "Q1/Q1a.java", true),
                new Anomaly(AnomalyType.WRONG_FOLDER_NAME, "abc", false));
        StudentResult r = new GradingEngine(scheme).grade("s", "", List.of(
                completed("Q3Tester", testerOutput(4, 4, 4))), anomalies);
        near(1.5, r.penalty(), "0.5 + 1.0 penalty");
        near(8.0 - 1.5, r.total(), "weighted Q3 (8) minus penalty");
        that(r.flags().stream().anyMatch(f -> f.contains("Username folder name")), "unfixed anomaly flagged");
        that(r.flags().stream().noneMatch(f -> f.contains("no name/email header")), "auto-fixed header not flagged");

        StudentResult floor = new GradingEngine(scheme).grade("s", "", List.of(), anomalies);
        near(0.0, floor.total(), "total never goes below zero");
    }

    private static void markMathAndStatus() {
        section("MarkMath and GradeStatus helpers");
        near(1.67, MarkMath.round(5.0 / 3), "two-decimal rounding");
        equal("3", MarkMath.format(3.0), "whole marks shown without .0");
        equal("2.5", MarkMath.format(2.5), "half marks kept");
        equal("-", MarkMath.format(Double.NaN), "unknown mark");
        equal(GradeStatus.ZERO, GradeStatus.forScore(0, 3), "0/3");
        equal(GradeStatus.PARTIAL, GradeStatus.forScore(1, 3), "1/3");
        equal(GradeStatus.FULL_MARKS, GradeStatus.forScore(3, 3), "3/3");
        that(GradeStatus.COMPILE_ERROR.isProblem() && !GradeStatus.PARTIAL.isProblem(), "problem statuses");
    }
}

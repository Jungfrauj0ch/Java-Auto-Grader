package marking;

import java.util.*;
import model.*;
import marking.TesterOutputParser.TesterOutput;

/*
 * Converts tester runs into marks for one student.
 *
 * Rules, per sub-question:
 *
 *   - Tester finished - the score it printed is used, clamped to [0, max].
 *       If that score disagrees with the number of "Passed" lines the part is
 *       flagged for review, since student code can print misleading text.
 *   - Timed out / crashed / exited early - with partial credit on, each
 *       test that passed before it stopped earns max / testCount; otherwise 0.
 *   - Compile error / missing file / not run - 0, with the reason recorded.
 *
 * Question marks are the weighted sum of their parts. Configured penalties for
 * submission problems are then deducted from the total, which never goes below 0.
 *
 * The engine holds no per-student state and can grade students in parallel.
 */
public final class GradingEngine {

    /* Remarks starting with this marker are surfaced as review flags even when the status is normal. */
    static final String REVIEW_PREFIX = "Review: ";

    private static final int RAW_OUTPUT_LIMIT = 64 * 1024;

    private final MarkingScheme scheme;
    private final TesterOutputParser parser = new TesterOutputParser();

    public GradingEngine(MarkingScheme scheme) {
        this.scheme = scheme;
    }

    /*
     * username: student
     * section: tutorial section, or StudentResult.UNASSIGNED_SECTION
     * executions: one result per tester run; testers with no result are marked not graded
     * anomalies: problems found while arranging the submission, used for penalties and flags
     */
    public StudentResult grade(String username, String section, Collection<ExecutionResult> executions,
            List<Anomaly> anomalies) {

        Map<String, ExecutionResult> byTester = new HashMap<>();
        for (ExecutionResult execution : executions) {
            byTester.put(execution.testerName(), execution);
        }

        List<QuestionResult> questions = new ArrayList<>();
        List<String> flags = new ArrayList<>();

        for (String question : scheme.questions()) {
            List<PartResult> parts = new ArrayList<>();
            for (TesterInfo spec : scheme.partsOf(question)) {
                PartResult part = gradePart(spec, byTester.get(spec.testerName()));
                parts.add(part);
                addReviewFlags(part, flags);
            }
            questions.add(new QuestionResult(question, scheme.weight(question), parts));
        }

        double penalty = 0;
        List<String> penaltyReasons = new ArrayList<>();
        for (Anomaly anomaly : anomalies) {
            double deduction = scheme.penalty(anomaly.type());
            if (deduction > 0) {
                penalty += deduction;
                penaltyReasons.add("-" + MarkMath.format(deduction) + " " + anomaly.type().description()
                        + (anomaly.detail().isEmpty() ? "" : " (" + anomaly.detail() + ")"));
            }
            if (!anomaly.autoFixed()) {
                flags.add("Submission: " + anomaly.type().description()
                        + (anomaly.detail().isEmpty() ? "" : " (" + anomaly.detail() + ")"));
            }
        }

        return new StudentResult(username, section, questions, MarkMath.round(penalty), penaltyReasons, flags);
    }

    private static void addReviewFlags(PartResult part, List<String> flags) {
        if (part.status().isProblem()) {
            String detail = part.remarks().isEmpty() ? "" : " - " + part.remarks().get(0);
            flags.add(part.part() + ": " + part.status().label() + detail);
            return;
        }
        for (String remark : part.remarks()) {
            if (remark.startsWith(REVIEW_PREFIX)) {
                flags.add(part.part() + ": " + remark.substring(REVIEW_PREFIX.length()));
            }
        }
    }

    /** Grades one tester run, preserving failures as reviewable results. */
    PartResult gradePart(TesterInfo spec, ExecutionResult execution) {
        double max = MarkingScheme.safeMax(spec);
        List<String> remarks = new ArrayList<>();
        if (Double.isNaN(spec.maxMarks())) {
            remarks.add(REVIEW_PREFIX + "maximum marks unknown; set grading.max." + spec.part() + " in the config");
        }

        if (execution == null) {
            remarks.add(0, "Tester was not run");
            return result(spec, max, 0, GradeStatus.NOT_GRADED, placeholders(spec, "Tester was not run"), remarks, "");
        }

        switch (execution.status()) {
            case MISSING_SOURCE:
                remarks.add(0, firstLine(execution.stderr(), "Required source file is missing"));
                return result(spec, max, 0, GradeStatus.MISSING,
                        placeholders(spec, "Source missing"), remarks, execution.stderr());
            case COMPILE_ERROR:
                remarks.add(0, firstLine(firstCompileError(execution.compilerOutput()), "Compilation failed"));
                return result(spec, max, 0, GradeStatus.COMPILE_ERROR,
                        placeholders(spec, "Did not compile"), remarks, execution.compilerOutput());
            case NOT_RUN:
                remarks.add(0, firstLine(execution.stderr(), "Tester was not run"));
                return result(spec, max, 0, GradeStatus.NOT_GRADED,
                        placeholders(spec, "Tester was not run"), remarks, execution.stderr());
            default:
                return gradeRun(spec, max, execution, remarks);
        }
    }

    private PartResult gradeRun(TesterInfo spec, double max, ExecutionResult execution, List<String> remarks) {
        TesterOutput output = parser.parse(execution.stdout());
        int expectedTestCount = spec.testCount() > 0 ? spec.testCount() : output.testCases().size();
        List<TestCaseResult> cases = withUnreachedTests(output.testCases(), expectedTestCount);
        long passed = output.passedCount();
        double perTest = expectedTestCount > 0 && max > 0 ? max / expectedTestCount : 1.0;
        String raw = rawOutput(execution);

        if (execution.outputTruncated()) {
            remarks.add(REVIEW_PREFIX + "captured output was cut off");
        }

        // A numeric debug line is not a final score if the tester started but did not finish its tests.
        // CSV summaries can omit individual verdicts, so keep their existing scoring behaviour.
        boolean incompleteTests = !output.componentScores() && !output.testCases().isEmpty()
                && cases.stream().anyMatch(test -> test.outcome() == TestCaseResult.Outcome.NOT_RUN);
        if (execution.status() == ExecutionStatus.COMPLETED && output.finished() && !incompleteTests) {
            double reported = output.reportedScore().getAsDouble();
            double awarded = MarkMath.round(MarkMath.clamp(reported, 0, max));
            if (!output.componentScores() && !output.testCases().isEmpty()
                    && Math.abs(reported - passed * perTest) > MarkMath.EPSILON) {
                remarks.add(REVIEW_PREFIX + "tester reported " + MarkMath.format(reported) + " but "
                        + passed + " test(s) printed Passed");
            }
            if (reported > max + MarkMath.EPSILON || reported < -MarkMath.EPSILON) {
                remarks.add(REVIEW_PREFIX + "reported score " + MarkMath.format(reported)
                        + " is outside 0.." + MarkMath.format(max) + ", clamped");
            }
            remarks.add(0, output.testCases().isEmpty()
                    ? "Tester reported " + MarkMath.format(reported) + "/" + MarkMath.format(max)
                    : passed + "/" + cases.size() + " tests passed");
            return result(spec, max, awarded, GradeStatus.forScore(awarded, max), cases, remarks, raw);
        }

        GradeStatus status = failureStatus(execution);
        String what = execution.status() == ExecutionStatus.COMPLETED && output.finished() && incompleteTests
                ? "Exited before completing all tests; ignored the reported score"
                : failureDescription(execution, output);

        double awarded = scheme.partialCredit() ? MarkMath.round(MarkMath.clamp(passed * perTest, 0, max)) : 0;
        remarks.add(0, what + "; " + (scheme.partialCredit()
                ? "credited " + passed + " passed test(s)"
                : "no partial credit"));
        return result(spec, max, awarded, status, cases, remarks, raw);
    }

    private static GradeStatus failureStatus(ExecutionResult execution) {
        return execution.status() == ExecutionStatus.TIMEOUT
                ? GradeStatus.TIMEOUT
                : GradeStatus.RUNTIME_ERROR;
    }

    private static String failureDescription(ExecutionResult execution, TesterOutput output) {
        String lastTest = lastTestReached(output);
        if (execution.status() == ExecutionStatus.TIMEOUT) {
            return "Stopped at the time limit" + lastTest;
        }
        if (execution.status() == ExecutionStatus.COMPLETED) {
            return "Exited without printing a score" + lastTest + " (System.exit in student code?)";
        }
        return "Crashed" + lastTest + failureCause(execution);
    }

    private static String failureCause(ExecutionResult execution) {
        String exception = exceptionLine(execution.stderr());
        if (!exception.isEmpty()) {
            return " - " + exception;
        }
        if (execution.exitCode() >= 0) {
            return " (exit code " + execution.exitCode() + ")";
        }
        return " - " + firstLine(execution.stderr(), "tester process could not start");
    }

    private static PartResult result(TesterInfo spec, double max, double awarded, GradeStatus status,
            List<TestCaseResult> cases, List<String> remarks, String raw) {
        return new PartResult(spec.part(), spec.question(), spec.testerName(), max, awarded, status, cases,
                remarks, truncate(raw));
    }

    /* Pads the list with NOT_RUN entries for tests the tester never reached. */
    private static List<TestCaseResult> withUnreachedTests(List<TestCaseResult> printed, int expectedCount) {
        List<TestCaseResult> all = new ArrayList<>(printed);
        int highestNumber = printed.isEmpty() ? 0 : printed.get(0).number();
        for (TestCaseResult test : printed) {
            highestNumber = Math.max(highestNumber, test.number());
        }
        int next = highestNumber + 1;
        while (all.size() < expectedCount) {
            all.add(TestCaseResult.notRun(next++, "Not reached"));
        }
        return all;
    }

    private static List<TestCaseResult> placeholders(TesterInfo spec, String reason) {
        List<TestCaseResult> cases = new ArrayList<>();
        for (int i = 1; i <= spec.testCount(); i++) {
            cases.add(TestCaseResult.notRun(i, reason));
        }
        return cases;
    }

    private static String lastTestReached(TesterOutput output) {
        List<TestCaseResult> cases = output.testCases();
        return cases.isEmpty() ? " before the first test" : " during test " + cases.get(cases.size() - 1).number();
    }

    private static String firstCompileError(String compilerOutput) {
        for (String line : compilerOutput.split("\\R")) {
            if (line.contains("error:")) {
                int slash = Math.max(line.lastIndexOf('/'), line.lastIndexOf('\\'));
                return slash >= 0 ? line.substring(slash + 1).trim() : line.trim();
            }
        }
        return compilerOutput;
    }

    private static String exceptionLine(String stderr) {
        for (String line : stderr.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("Exception in thread") || trimmed.matches("^[\\w.$]+(Error|Exception)\\b.*")) {
                return trimmed;
            }
        }
        return "";
    }

    private static String firstLine(String text, String fallback) {
        if (text == null) {
            return fallback;
        }
        for (String line : text.split("\\R")) {
            if (!line.isBlank()) {
                return line.trim();
            }
        }
        return fallback;
    }

    private static String rawOutput(ExecutionResult execution) {
        StringBuilder raw = new StringBuilder(execution.stdout());
        if (!execution.stderr().isBlank()) {
            raw.append("\n--- stderr ---\n").append(execution.stderr());
        }
        return raw.toString();
    }

    private static String truncate(String text) {
        return text.length() <= RAW_OUTPUT_LIMIT ? text
                : text.substring(0, RAW_OUTPUT_LIMIT) + "\n... (output truncated)";
    }
}

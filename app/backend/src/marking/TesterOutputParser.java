package marking;

import marking.TestCaseResult.Outcome;

import java.util.*;
import java.util.regex.*;

/*
 * Turns the text a course tester prints into test cases and a score.
 *
 * The testers follow one convention:
 *
 * Test 1: getIsogramWords([alice, ben, cathy])
 * Expected  :|[alice, ben, cathy]|
 * Actual    :|[alice, ben, cathy]|
 * Passed                      (or "Failed", "Failed -> Exception", "Failed -> reason")
 * -------------------------------------------------------
 * ...
 * 3.0                         (total score, last line, printed after every test ran)
 *
 * Anything else, such as debug prints from the student's own code, is ignored.
 * A test that printed its header but no verdict (the tester was killed or crashed
 * mid-test) is recorded as Outcome.NOT_RUN.
 *
 * Instances are stateless and safe to share between threads.
 */
public final class TesterOutputParser {

    private static final Pattern TEST_HEADER = Pattern.compile("^Test\\s+(\\d+)\\s*:\\s?(.*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SCORED_TEST = Pattern.compile("^TC\\s+(\\d+)\\s*:\\s*(-?\\d+(?:\\.\\d+)?)$");
    private static final Pattern TOTAL_SCORE = Pattern.compile("^(?:Total|Score):\\s*(-?\\d+(?:\\.\\d+)?)\\s*/\\s*-?\\d+(?:\\.\\d+)?$");
    private static final Pattern EXPECTED = Pattern.compile("^Expected\\s*:\\|(.*)$");
    private static final Pattern ACTUAL = Pattern.compile("^Actual\\s*:\\|(.*)$");
    private static final Pattern PLAIN_EXPECTED = Pattern.compile("^Expected\\s*:\\s?(.*)$");
    private static final Pattern PLAIN_ACTUAL = Pattern.compile("^Actual\\s*:\\s?(.*)$");
    private static final Pattern FAILED = Pattern.compile("^Failed\\b(.*)$");
    private static final Pattern NUMBER = Pattern.compile("^-?\\d+(\\.\\d+)?([eE][-+]?\\d+)?$");

    public TesterOutput parse(String stdout) {
        String[] lines = (stdout == null ? "" : stdout).split("\\R", -1);
        int end = lastNonBlank(lines);

        String scoreLine = end < 0 ? "" : lines[end].trim();
        OptionalDouble reported = readReportedScore(scoreLine);
        boolean componentScores = reported.isPresent() && scoreLine.startsWith(",");
        if (reported.isEmpty()) {
            end = lines.length; // no score line, so every line may belong to a test
        }

        List<TestCaseResult> cases = new ArrayList<>();
        Builder current = null;

        for (int i = 0; i < end; i++) {
            String line = lines[i].trim();

            Matcher header = TEST_HEADER.matcher(line);
            if (header.matches()) {
                int number = testNumber(header.group(1));
                if (number < 0) {
                    continue;
                }
                completeTest(current, cases);
                current = new Builder(number, header.group(2));
                continue;
            }
            Matcher scoredTest = SCORED_TEST.matcher(line);
            if (scoredTest.matches()) {
                int number = testNumber(scoredTest.group(1));
                double score = Double.parseDouble(scoredTest.group(2));
                if (number >= 0 && Double.isFinite(score)) {
                    cases.add(new TestCaseResult(number, "", "", "",
                            score > 0 ? Outcome.PASSED : Outcome.FAILED, ""));
                }
                continue;
            }
            if (current == null || current.outcome != null) {
                continue; // output before the first test, or noise after a verdict
            }

            Matcher expected = EXPECTED.matcher(line);
            Matcher actual = ACTUAL.matcher(line);
            Matcher plainExpected = PLAIN_EXPECTED.matcher(line);
            Matcher plainActual = PLAIN_ACTUAL.matcher(line);

            if (expected.matches()) {
                Piped value = readPiped(lines, i, end, expected.group(1));
                current.expected = value.text;
                i = value.lastLine;
                continue;
            }
            if (actual.matches()) {
                Piped value = readPiped(lines, i, end, actual.group(1));
                current.actual = value.text;
                i = value.lastLine;
                continue;
            }
            if (plainExpected.matches()) {
                Piped value = readPlain(lines, i, end, plainExpected.group(1));
                current.expected = value.text;
                i = value.lastLine;
                continue;
            }
            if (plainActual.matches()) {
                Piped value = readPlain(lines, i, end, plainActual.group(1));
                current.actual = value.text;
                i = value.lastLine;
                continue;
            }
            readVerdict(current, line);
        }
        completeTest(current, cases);
        return new TesterOutput(cases, reported, componentScores);
    }

    private static void completeTest(Builder current, List<TestCaseResult> cases) {
        if (current != null) {
            cases.add(current.build());
        }
    }

    /** Accept a final numeric score, a Total:n/max or Score:n/max line, or a CSV summary. */
    private static OptionalDouble readReportedScore(String line) {
        if (NUMBER.matcher(line).matches()) {
            return finiteScore(line);
        }
        Matcher total = TOTAL_SCORE.matcher(line);
        if (total.matches()) {
            return finiteScore(total.group(1));
        }
        return csvScore(line);
    }

    /** Student debug output can resemble a test header without containing a usable identifier. */
    private static int testNumber(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException invalid) {
            return -1;
        }
    }

    private static OptionalDouble finiteScore(String text) {
        double score = Double.parseDouble(text);
        return Double.isFinite(score) ? OptionalDouble.of(score) : OptionalDouble.empty();
    }

    private static void readVerdict(Builder current, String line) {
        if (isPassed(line)) {
            current.outcome = Outcome.PASSED;
            return;
        }
        String reason = failureReason(line);
        if (reason == null) {
            return;
        }
        boolean exception = reason.equalsIgnoreCase("Exception");
        current.outcome = exception ? Outcome.EXCEPTION : Outcome.FAILED;
        current.detail = exception ? "" : reason;
    }

    private static boolean isPassed(String line) {
        return line.equals("Passed") || line.equals("PASS");
    }

    /** Accept a comma-prefixed score, or component marks followed by their checked total. */
    private static OptionalDouble csvScore(String line) {
        if (!line.startsWith(",")) {
            return OptionalDouble.empty();
        }
        String[] cells = line.substring(1).split(",", -1);
        if (cells.length == 1) {
            String score = cells[0].trim();
            return NUMBER.matcher(score).matches() ? finiteScore(score) : OptionalDouble.empty();
        }
        double sum = 0;
        for (int i = 0; i < cells.length; i++) {
            String cell = cells[i].trim();
            if (!NUMBER.matcher(cell).matches()) {
                return OptionalDouble.empty();
            }
            double value = Double.parseDouble(cell);
            if (!Double.isFinite(value)) {
                return OptionalDouble.empty();
            }
            if (i == cells.length - 1) {
                return Math.abs(sum - value) <= 0.000001 ? OptionalDouble.of(value) : OptionalDouble.empty();
            }
            sum += value;
        }
        return OptionalDouble.empty();
    }

    private static Piped readPlain(String[] lines, int start, int end, String first) {
        StringBuilder value = new StringBuilder(first);
        int last = start;
        for (int i = start + 1; i < end; i++) {
            String next = lines[i].trim();
            if (isTestBoundary(next)) {
                break;
            }
            if (!value.isEmpty()) {
                value.append('\n');
            }
            value.append(lines[i]);
            last = i;
        }
        return new Piped(value.toString().stripTrailing(), last);
    }

    private static boolean isTestBoundary(String line) {
        return TEST_HEADER.matcher(line).matches() || PLAIN_EXPECTED.matcher(line).matches()
                || PLAIN_ACTUAL.matcher(line).matches() || isPassed(line) || failureReason(line) != null;
    }

    /*
     * Reads a |value| that may span several lines (multi-line toString output).
     * If the closing pipe never appears, only the first line is kept.
     */
    private static Piped readPiped(String[] lines, int start, int end, String firstLine) {
        String first = stripCr(firstLine);
        if (first.endsWith("|")) {
            return new Piped(first.substring(0, first.length() - 1), start);
        }
        StringBuilder value = new StringBuilder(first);
        for (int i = start + 1; i < end && !TEST_HEADER.matcher(lines[i].trim()).matches(); i++) {
            String next = stripCr(lines[i]);
            value.append('\n').append(next);
            if (next.endsWith("|")) {
                return new Piped(value.substring(0, value.length() - 1), i);
            }
        }
        return new Piped(first, start);
    }

    private static String stripCr(String s) {
        return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
    }

    private static String failureReason(String line) {
        if (line.equals("FAIL")) {
            return "";
        }
        Matcher failed = FAILED.matcher(line);
        if (!failed.matches()) {
            return null;
        }
        String remainder = failed.group(1).trim();
        if (remainder.isEmpty()) {
            return "";
        }
        if (remainder.length() < 2 || remainder.charAt(0) != '-' || remainder.charAt(1) != '>') {
            return null;
        }
        return remainder.substring(2).trim();
    }

    private static int lastNonBlank(String[] lines) {
        for (int i = lines.length - 1; i >= 0; i--) {
            if (!lines[i].isBlank()) {
                return i;
            }
        }
        return -1;
    }

    private record Piped(String text, int lastLine) {
    }

    private static final class Builder {
        final int number;
        final String description;
        String expected = "";
        String actual = "";
        Outcome outcome;
        String detail = "";

        Builder(int number, String description) {
            this.number = number;
            this.description = description;
        }

        TestCaseResult build() {
            if (outcome == null) {
                return new TestCaseResult(number, description, expected, actual, Outcome.NOT_RUN,
                        "No verdict printed");
            }
            return new TestCaseResult(number, description, expected, actual, outcome, detail);
        }
    }

    /** Parsed test evidence and the optional final total; the collection is immutable. */
    public record TesterOutput(List<TestCaseResult> testCases, OptionalDouble reportedScore, boolean componentScores) {
        public TesterOutput {
            testCases = List.copyOf(testCases);
        }

        long passedCount() {
            long passed = 0;
            for (TestCaseResult testCase : testCases) {
                if (testCase.passed()) {
                    passed++;
                }
            }
            return passed;
        }

        boolean finished() {
            return reportedScore.isPresent();
        }
    }
}

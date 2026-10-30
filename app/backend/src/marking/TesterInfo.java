package marking;

import java.util.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.regex.*;

/*
 * What the grading engine knows about one tester before any student is run.
 *
 * testerName: tester class name, e.g. Q1aTester
 * part: sub-question it grades, e.g. Q1a
 * question: question the part belongs to, e.g. Q1
 * testerFile: tester source file
 * testCount: number of test cases found in the source (0 if unknown)
 * maxMarks: marks available, from the source or a config override (NaN if unknown)
 */
public record TesterInfo(
        String testerName,
        String part,
        String question,
        Path testerFile,
        int testCount,
        double maxMarks) {

    /* Marks one passed test case is worth, assuming every test carries equal weight. */
    public double marksPerTest() {
        return testCount > 0 && !Double.isNaN(maxMarks) ? maxMarks / testCount : 1.0;
    }

    TesterInfo withMaxMarks(double marks) {
        return new TesterInfo(testerName, part, question, testerFile, testCount, marks);
    }

    /** Lets upload checks use the same question naming rules as the grader. */
    public static String questionFor(String part, Collection<String> knownQuestions) {
        return TesterInfoReader.questionFor(part, knownQuestions);
    }
}

/* Reads a tester source file to find its question, test count and maximum marks. */
final class TesterInfoReader {

    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
    private static final Pattern LINE_COMMENT = Pattern.compile("//[^\\n]*");
    private static final Pattern SCORE_INCREMENT = Pattern.compile("\\bscore\\s*\\+=\\s*([^;]+);");
    private static final Pattern TEST_PRINT = Pattern.compile("\"Test\\s+%d");
    private static final Pattern TOTAL_PRINT = Pattern.compile("\\\"Total:%d\\s*/\\s*(\\d+(?:\\.\\d+)?)");
    private static final Pattern NUMBER = Pattern.compile("\\d+(\\.\\d+)?");
    private static final Pattern QUESTION_PREFIX = Pattern.compile("^([A-Za-z]+\\d+)");

    private final String testerSuffix;

    TesterInfoReader(String testerSuffix) {
        this.testerSuffix = testerSuffix;
    }

    TesterInfo inspect(Path testerFile, Collection<String> knownQuestions) throws IOException {
        String fileName = testerFile.getFileName().toString();
        String testerName = fileName.replaceFirst("\\.java$", "");
        String part = fileName.endsWith(testerSuffix)
                ? fileName.substring(0, fileName.length() - testerSuffix.length())
                : testerName;

        String source = stripComments(Files.readString(testerFile, StandardCharsets.UTF_8));
        ScoreSummary score = summarizeScoreIncrements(source);
        if (Double.isNaN(score.maximumMarks())) {
            Matcher total = TOTAL_PRINT.matcher(source);
            if (total.find()) {
                score = new ScoreSummary(score.incrementCount(), Double.parseDouble(total.group(1)));
            }
        }

        int testCount = count(TEST_PRINT, source);
        if (testCount == 0) {
            testCount = score.incrementCount();
        }
        return new TesterInfo(testerName, part, questionFor(part, knownQuestions), testerFile,
                testCount, score.maximumMarks());
    }

    private static ScoreSummary summarizeScoreIncrements(String source) {
        int count = 0;
        double marks = 0;
        Matcher increments = SCORE_INCREMENT.matcher(source);
        while (increments.find()) {
            count++;
            String amount = increments.group(1).trim();
            if (NUMBER.matcher(amount).matches()) {
                marks += Double.parseDouble(amount);
            } else {
                marks = Double.NaN;
            }
        }
        double maximum = count == 0 ? Double.NaN : marks;
        return new ScoreSummary(count, maximum);
    }

    private record ScoreSummary(int incrementCount, double maximumMarks) { }

    static String questionFor(String part, Collection<String> knownQuestions) {
        String lower = part.toLowerCase(Locale.ROOT);
        String match = null;
        for (String question : knownQuestions) {
            String candidate = question.toLowerCase(Locale.ROOT);
            if (!lower.startsWith(candidate)) {
                continue;
            }
            boolean endsAtBoundary = lower.length() == candidate.length()
                    || !Character.isDigit(lower.charAt(candidate.length()));
            if (endsAtBoundary && (match == null || question.length() > match.length())) {
                match = question;
            }
        }
        if (match != null) {
            return match;
        }
        Matcher matcher = QUESTION_PREFIX.matcher(part);
        return matcher.find() ? matcher.group(1) : part;
    }

    private static String stripComments(String source) {
        return LINE_COMMENT.matcher(BLOCK_COMMENT.matcher(source).replaceAll(" ")).replaceAll("");
    }

    private static int count(Pattern pattern, String text) {
        int count = 0;
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            count++;
        }
        return count;
    }
}

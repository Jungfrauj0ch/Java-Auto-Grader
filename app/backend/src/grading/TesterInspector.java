package grading;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Comparator;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads a tester's source to find out how many test cases it has and how many
 * marks it can award, so the maximum is known even for students whose code
 * never compiles.
 *
 * <p>
 * Marks are the sum of every {@code score += <number>} in the tester. If any
 * increment is not a plain number the maximum is reported as unknown (NaN) and
 * must be set with {@code grading.max.<part>} in the config.
 */
public final class TesterInspector {

    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
    private static final Pattern LINE_COMMENT = Pattern.compile("//[^\\n]*");
    private static final Pattern SCORE_INCREMENT = Pattern.compile("\\bscore\\s*\\+=\\s*([^;]+);");
    private static final Pattern TEST_PRINT = Pattern.compile("\"Test\\s+%d");
    private static final Pattern TOTAL_PRINT = Pattern.compile("\\\"Total:%d\\s*/\\s*(\\d+(?:\\.\\d+)?)");
    private static final Pattern NUMBER = Pattern.compile("\\d+(\\.\\d+)?");
    private static final Pattern QUESTION_PREFIX = Pattern.compile("^([A-Za-z]+\\d+)");

    private final String testerSuffix;

    /**
     * @param testerSuffix file-name suffix that marks a tester, e.g.
     *                     {@code Tester.java}
     */
    public TesterInspector(String testerSuffix) {
        this.testerSuffix = testerSuffix;
    }

    public TesterSpec inspect(Path testerFile, Collection<String> knownQuestions) throws IOException {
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

        return new TesterSpec(testerName, part, questionFor(part, knownQuestions), testerFile, testCount,
                score.maximumMarks());
    }

    private static ScoreSummary summarizeScoreIncrements(String source) {
        int count = 0;
        double marks = 0;
        Matcher increments = SCORE_INCREMENT.matcher(source);
        while (increments.find()) {
            count++;
            marks = addIncrement(marks, increments.group(1).trim());
        }
        return new ScoreSummary(count, count == 0 ? Double.NaN : marks);
    }

    private static double addIncrement(double currentTotal, String amount) {
        if (Double.isNaN(currentTotal) || !NUMBER.matcher(amount).matches()) {
            return Double.NaN;
        }
        return currentTotal + Double.parseDouble(amount);
    }

    private record ScoreSummary(int incrementCount, double maximumMarks) { }

    /**
     * Longest configured question that prefixes the part (Q10a -> Q10, not Q1),
     * else Q&lt;n&gt;.
     */
    static String questionFor(String part, Collection<String> knownQuestions) {
        String lower = part.toLowerCase(Locale.ROOT);
        return knownQuestions.stream()
                .filter(q -> lower.startsWith(q.toLowerCase(Locale.ROOT)))
                .filter(q -> lower.length() == q.length() || !Character.isDigit(lower.charAt(q.length())))
                .max(Comparator.comparingInt(String::length))
                .orElseGet(() -> {
                    Matcher m = QUESTION_PREFIX.matcher(part);
                    return m.find() ? m.group(1) : part;
                });
    }

    private static String stripComments(String source) {
        return LINE_COMMENT.matcher(BLOCK_COMMENT.matcher(source).replaceAll(" ")).replaceAll("");
    }

    private static int count(Pattern pattern, String text) {
        int n = 0;
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            n++;
        }
        return n;
    }
}

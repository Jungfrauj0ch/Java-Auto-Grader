package marking;

import compile.TesterFiles;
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
 * answerFiles: student source files needed by this tester, separate from official helpers
 */
public record TesterInfo(
        String testerName,
        String part,
        String question,
        Path testerFile,
        int testCount,
        double maxMarks,
        List<String> answerFiles) {

    public TesterInfo { answerFiles = List.copyOf(answerFiles); }

    public TesterInfo(String testerName, String part, String question, Path testerFile, int testCount, double maxMarks) {
        this(testerName, part, question, testerFile, testCount, maxMarks, List.of(part + ".java"));
    }

    /* Marks one passed test case is worth, assuming every test carries equal weight. */
    public double marksPerTest() {
        return testCount > 0 && !Double.isNaN(maxMarks) ? maxMarks / testCount : 1.0;
    }

    TesterInfo withMaxMarks(double marks) {
        return new TesterInfo(testerName, part, question, testerFile, testCount, marks, answerFiles);
    }
}

/* Reads a tester source file to find its question, test count and maximum marks. */
final class TesterInfoReader {

    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
    private static final Pattern LINE_COMMENT = Pattern.compile("//[^\\n]*");
    private static final Pattern SCORE_INCREMENT = Pattern.compile("\\bscore\\s*\\+=\\s*([^;]+);");
    private static final Pattern TEST_PRINT = Pattern.compile("\"Test\\s+%d");
    private static final Pattern TOTAL_PRINT = Pattern.compile("\\\"Total:%d\\s*/\\s*(\\d+(?:\\.\\d+)?)");
    private static final Pattern CSV_MAXIMUM = Pattern.compile("\\bTotal\\((\\d+(?:\\.\\d+)?)\\)");
    private static final Pattern TEST_COUNTER = Pattern.compile("\\bnumTests\\s*\\+\\+");
    private static final Pattern NUMBER = Pattern.compile("\\d+(\\.\\d+)?");
    private static final Pattern QUESTION_PREFIX = Pattern.compile("^([A-Za-z]+\\d+)");

    private final String testerSuffix;

    TesterInfoReader(String testerSuffix) {
        this.testerSuffix = testerSuffix;
    }

    TesterInfo inspect(Path testerFile, Collection<String> knownQuestions) throws IOException {
        return inspect(testerFile, knownQuestions, Map.of());
    }

    TesterInfo inspect(Path testerFile, Map<String, List<String>> expectedFiles) throws IOException {
        return inspect(testerFile, expectedFiles.keySet(), expectedFiles);
    }

    private TesterInfo inspect(Path testerFile, Collection<String> knownQuestions,
            Map<String, List<String>> expectedFiles) throws IOException {
        String fileName = testerFile.getFileName().toString();
        String testerName = fileName.replaceFirst("\\.java$", "");
        List<String> configuredFiles = expectedFiles.values().stream().flatMap(Collection::stream).distinct().toList();
        List<String> answers = TesterFiles.answerFiles(testerFile, configuredFiles);
        String part = testerName;
        // Keep existing report column names for suites using a configured suffix.
        if (!testerSuffix.isBlank() && fileName.length() > testerSuffix.length() && fileName.endsWith(testerSuffix)) {
            part = fileName.substring(0, fileName.length() - testerSuffix.length());
            if (answers.isEmpty()) { answers = List.of(part + ".java"); }
        }

        String source = stripComments(Files.readString(testerFile, StandardCharsets.UTF_8));
        ScoreSummary score = summarizeScoreIncrements(source);
        if (Double.isNaN(score.maximumMarks())) {
            Matcher total = TOTAL_PRINT.matcher(source);
            if (total.find()) {
                score = new ScoreSummary(score.incrementCount(), Double.parseDouble(total.group(1)));
            } else {
                Matcher csv = CSV_MAXIMUM.matcher(source);
                if (csv.find()) {
                    score = new ScoreSummary(score.incrementCount(), Double.parseDouble(csv.group(1)));
                }
            }
        }

        int testCount = count(TEST_PRINT, source);
        if (testCount == 0) { testCount = count(TEST_COUNTER, source); }
        if (testCount == 0) {
            testCount = score.incrementCount();
        }
        String question = questionFor(part, knownQuestions);
        for (var entry : expectedFiles.entrySet()) {
            if (entry.getValue().containsAll(answers) && !answers.isEmpty()) { question = entry.getKey(); break; }
        }
        if (testerFile.getParent() != null && testerFile.getParent().getFileName() != null) {
            String folder = testerFile.getParent().getFileName().toString();
            String containingQuestion = null;
            for (String known : knownQuestions) {
                if (known.equalsIgnoreCase(folder)) { containingQuestion = known; break; }
            }
            if (containingQuestion != null) { question = containingQuestion; }
            else if (folder.matches("(?i)Q\\d+")) { question = folder.toUpperCase(Locale.ROOT); }
        }
        if (answers.isEmpty()) {
            answers = expectedFiles.getOrDefault(question, List.of());
        }
        if (answers.isEmpty()) {
            throw new IOException("Could not infer student answer files for " + fileName
                    + ". Put the tester in its question folder and configure question." + question + " with the answer filenames.");
        }
        return new TesterInfo(testerName, part, question, testerFile,
                testCount, score.maximumMarks(), answers);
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

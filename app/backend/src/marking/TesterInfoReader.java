package marking;

import compile.TesterFiles;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/** Reads tester source to infer question membership, test counts and maximum marks. */
final class TesterInfoReader {

    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
    private static final Pattern LINE_COMMENT = Pattern.compile("//[^\\n]*");
    private static final Pattern SCORE_INCREMENT = Pattern.compile("\\bscore\\s*\\+=\\s*([^;]+);");
    private static final Pattern TEST_PRINT = Pattern.compile("\"Test\\s+%d");
    private static final Pattern TOTAL_PRINT = Pattern.compile("\\\"Total:%d\\s*/\\s*(\\d+(?:\\.\\d+)?)");
    private static final Pattern SCORE_PRINT = Pattern.compile(
            "\"Score:\\s*\"\\s*\\+[^;]*?\\+\\s*\"\\s*/\\s*(\\d+(?:\\.\\d+)?)\\s*\"");
    private static final Pattern CSV_MAXIMUM = Pattern.compile("\\bTotal\\((\\d+(?:\\.\\d+)?)\\)");
    private static final Pattern TEST_COUNTER = Pattern.compile("\\bnumTests\\s*\\+\\+");
    private static final Pattern NUMBER = Pattern.compile("\\d+(\\.\\d+)?");
    private static final Pattern QUESTION_PREFIX = Pattern.compile("^([A-Za-z]+\\d+)");

    private final String testerSuffix;

    TesterInfoReader(String testerSuffix) {
        this.testerSuffix = testerSuffix;
    }

    // AI-generated (OpenAI Codex): resolves answer dependencies and question membership, giving explicit folders priority.
    TesterInfo inspect(Path testerFile, Map<String, List<String>> expectedFiles) throws IOException {
        Set<String> knownQuestions = expectedFiles.keySet();
        String fileName = testerFile.getFileName().toString();
        String testerName = fileName.replaceFirst("\\.java$", "");
        List<String> configuredFiles = expectedFiles.values().stream().flatMap(Collection::stream).distinct().toList();
        List<String> answers = TesterFiles.answerFiles(testerFile, configuredFiles);
        String part = testerName;
        // Keep existing report column names for suites using a configured suffix.
        if (!testerSuffix.isBlank() && fileName.length() > testerSuffix.length() && fileName.endsWith(testerSuffix)) {
            part = fileName.substring(0, fileName.length() - testerSuffix.length());
            String answerFile = part + ".java";
            boolean hasMatchingStudentFile =
                    expectedFiles.isEmpty() && answers.contains(answerFile);
            if (answers.isEmpty() || hasMatchingStudentFile) {
                answers = List.of(answerFile);
            }
        }

        String source = stripComments(Files.readString(testerFile, StandardCharsets.UTF_8));
        ScoreSummary score = readScores(source);
        int testCount = count(TEST_PRINT, source);
        if (testCount == 0) {
            testCount = count(TEST_COUNTER, source);
        }
        if (testCount == 0) {
            testCount = score.incrementCount();
        }
        String question = questionFor(part, knownQuestions);
        for (var entry : expectedFiles.entrySet()) {
            if (!answers.isEmpty() && entry.getValue().containsAll(answers)) {
                question = entry.getKey();
                break;
            }
        }
        // An explicit question folder takes priority over a question inferred from the filename.
        if (testerFile.getParent() != null && testerFile.getParent().getFileName() != null) {
            String folder = testerFile.getParent().getFileName().toString();
            String containingQuestion = null;
            for (String known : knownQuestions) {
                if (known.equalsIgnoreCase(folder)) {
                    containingQuestion = known;
                    break;
                }
            }
            if (containingQuestion != null) {
                question = containingQuestion;
            } else if (folder.matches("(?i)Q\\d+")) {
                question = folder.toUpperCase(Locale.ROOT);
            }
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

    /** A Score summary declares its maximum explicitly; increments are only a fallback. */
    private static ScoreSummary readScores(String source) {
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
        Matcher score = SCORE_PRINT.matcher(source);
        if (score.find()) {
            // Mixed score++ and score += weights cannot be summed by SCORE_INCREMENT alone.
            maximum = Double.parseDouble(score.group(1));
        }
        if (Double.isNaN(maximum)) {
            Matcher total = TOTAL_PRINT.matcher(source);
            Matcher csv = CSV_MAXIMUM.matcher(source);
            if (total.find()) {
                maximum = Double.parseDouble(total.group(1));
            } else if (csv.find()) {
                maximum = Double.parseDouble(csv.group(1));
            }
        }
        return new ScoreSummary(count, maximum);
    }

    private record ScoreSummary(int incrementCount, double maximumMarks) { }

    // AI-generated (OpenAI Codex): uses the longest question prefix at a digit boundary so Q1 cannot match Q10.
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

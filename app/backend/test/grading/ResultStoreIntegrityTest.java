package grading;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;

/** AI-assisted (OpenAI Codex): focused regressions for saved marks and invalid numeric inputs. */
public final class ResultStoreIntegrityTest {
    private static int checks;

    private ResultStoreIntegrityTest() {
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("result-store-integrity-");
        try {
            roundTrip(root.resolve("round-trip"));
            invalidSavedNumbers(root.resolve("invalid-saved"));
            mismatchedMarks(root.resolve("mismatches"));
            legacyPenalty(root.resolve("legacy"));
            invalidModelNumbers(root.resolve("invalid-model"));
            studentRows(root.resolve("student-rows"));
            System.out.println("ResultStoreIntegrityTest: " + checks + " checks passed.");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }
    }

    // AI-assisted (OpenAI Codex): these decimals expose rounding of weights, part marks and penalties independently.
    private static GradingRun preciseRun() {
        List<QuestionResult> questions = List.of(
                new QuestionResult("Q1", 0.333333, List.of(part("Q1a", "Q1", 3.123456, 2.456789))),
                new QuestionResult("Q2", 1, List.of(part("Q2a", "Q2", 0.004, 0.004),
                        part("Q2b", "Q2", 0.004, 0.004))));
        return run(new StudentResult("amy", "G1", questions, 0.0051, List.of("penalty"), List.of("review")));
    }

    private static PartResult part(String part, String question, double max, double awarded) {
        return new PartResult(part, question, part + "Tester", max, awarded, GradeStatus.PARTIAL,
                List.of(new TestCaseResult(1, "sample", "expected", "actual", TestOutcome.FAILED, "detail")),
                List.of("remarks"), "raw output");
    }

    private static GradingRun run(StudentResult student) {
        return new GradingRun("20261012-120000", LocalDateTime.of(2026, 10, 12, 12, 0), "test", List.of(student));
    }

    private static GradingRun simpleRun(double weight, double max, double awarded, double penalty) {
        return run(new StudentResult("amy", "G1",
                List.of(new QuestionResult("Q1", weight, List.of(part("Q1a", "Q1", max, awarded)))),
                penalty, List.of(), List.of()));
    }

    private static void roundTrip(Path root) throws IOException {
        ResultStore store = new ResultStore(root);
        GradingRun original = preciseRun();
        StudentResult before = original.students().get(0);
        Path saved = store.save(original);
        StudentResult after = store.load(saved).students().get(0);
        check(before.total() == 0.82 && before.maxTotal() == 1.05, "independently expected rounded totals");
        check(after.equals(before), "all model inputs and details survive exactly");
        check(after.total() == before.total() && after.maxTotal() == before.maxTotal(), "marks survive reopening");
        List<String> scoresHeader = Csv.read(saved.resolve("scores.csv")).get(0);
        check(scoresHeader.equals(List.of("username", "section", "Q1a", "Q2a", "Q2b", "Q1 total", "Q2 total",
                "penalty", "total", "max", "percent", "status", "flags", "penalty_reasons")),
                "diagnostic scores schema unchanged");
        check(Csv.read(saved.resolve("parts.csv")).get(0).equals(List.of("username", "question", "weight", "part",
                "tester", "max", "awarded", "status", "passed", "tests", "remarks")), "parts schema unchanged");
    }

    private static void invalidSavedNumbers(Path root) throws IOException {
        ResultStore store = new ResultStore(root);
        for (String file : List.of("parts.csv", "scores.csv")) {
            List<String> fields = file.equals("parts.csv") ? List.of("weight", "max", "awarded")
                    : List.of("penalty", "total", "max");
            for (String field : fields) {
                for (String value : List.of("", "not-a-number", "NaN", "Infinity", "-Infinity")) {
                    Path saved = store.save(preciseRun());
                    replaceCell(saved.resolve(file), 1, field, value);
                    rejects(() -> store.load(saved), file, "'" + field + "'", "amy");
                }
                if (!field.equals("penalty")) {
                    Path saved = store.save(preciseRun());
                    removeColumn(saved.resolve(file), field);
                    rejects(() -> store.load(saved), file, "'" + field + "'", "<missing>");
                }
            }
        }
        Path saved = store.save(preciseRun());
        replaceCell(saved.resolve("tests.csv"), 1, "test", "NaN");
        rejects(() -> store.load(saved), "tests.csv", "'test'", "amy");
    }

    private static void mismatchedMarks(Path root) throws IOException {
        ResultStore store = new ResultStore(root);
        Path oldPrecision = store.save(preciseRun());
        replaceCell(oldPrecision.resolve("parts.csv"), 1, "weight", "0.33");
        rejects(() -> store.load(oldPrecision), "reconstructs", "precision", "amy");

        for (String field : List.of("total", "max")) {
            Path saved = store.save(preciseRun());
            replaceCell(saved.resolve("scores.csv"), 1, field, "19");
            rejects(() -> store.load(saved), "'" + field + "'", "reconstructs", "regrade");
        }

        Path conflictingWeight = store.save(preciseRun());
        replaceCell(conflictingWeight.resolve("parts.csv"), 3, "weight", "2");
        rejects(() -> store.load(conflictingWeight), "Conflicting weight", "amy", "Q2");
    }

    private static void legacyPenalty(Path root) throws IOException {
        ResultStore store = new ResultStore(root);
        Path saved = store.save(simpleRun(1, 10, 7.5, 0));
        removeColumn(saved.resolve("scores.csv"), "penalty");
        StudentResult loaded = store.load(saved).students().get(0);
        check(loaded.penalty() == 0 && loaded.total() == 7.5, "absent legacy penalty defaults to zero");
    }

    private static void invalidModelNumbers(Path root) throws IOException {
        ResultStore store = new ResultStore(root);
        for (double value : new double[] {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -1}) {
            rejects(() -> store.save(simpleRun(value, 10, 5, 0)), "weight", "amy");
            rejects(() -> store.save(simpleRun(1, value, 5, 0)), "max", "amy");
            rejects(() -> store.save(simpleRun(1, 10, value, 0)), "awarded", "amy");
            rejects(() -> store.save(simpleRun(1, 10, 5, value)), "penalty", "amy");
        }
        rejects(() -> store.save(simpleRun(2, Double.MAX_VALUE, 5, 0)), "weighted max", "amy");
        rejects(() -> store.writeScores(simpleRun(1, 10, Double.NaN, 0), root.resolve("export.csv")),
                "awarded", "amy");
        check(!Files.exists(root), "invalid models rejected before output is created");
    }

    // AI-assisted with Codex: incomplete history must not look like ordinary unmatched roster students.
    private static void studentRows(Path root) throws IOException {
        ResultStore store = new ResultStore(root);
        StudentResult amy = simpleRun(1, 20, 10, 0).students().get(0);
        StudentResult ben = new StudentResult("ben", "G2", amy.questions(), 0, List.of(), List.of());
        GradingRun pair = new GradingRun("20261012-120000", LocalDateTime.of(2026, 10, 12, 12, 0),
                "student-row fixture", List.of(amy, ben));

        Path missingScore = store.save(pair);
        removeStudent(missingScore.resolve("scores.csv"), "ben");
        rejects(() -> store.load(missingScore), "ben", "parts.csv", "scores.csv", "Regrade");

        Path duplicateScore = store.save(pair);
        List<List<String>> duplicate = mutableRows(duplicateScore.resolve("scores.csv"));
        duplicate.add(new ArrayList<>(duplicate.get(1)));
        writeRows(duplicateScore.resolve("scores.csv"), duplicate);
        rejects(() -> store.load(duplicateScore), "Duplicate student", "amy", "scores.csv", "Regrade");

        Path missingBoth = store.save(pair);
        removeStudent(missingBoth.resolve("scores.csv"), "ben");
        removeStudent(missingBoth.resolve("parts.csv"), "ben");
        rejects(() -> store.load(missingBoth), "student count", "is 2", "contains 1", "Regrade");

        for (String count : List.of("", "NaN", "-1", "1.5", "2147483648")) {
            Path invalidCount = store.save(pair);
            setStudentCount(invalidCount, count);
            rejects(() -> store.load(invalidCount), "Invalid saved student count", "run.properties", "Regrade");
        }
        Path wrongCount = store.save(pair);
        setStudentCount(wrongCount, "3");
        rejects(() -> store.load(wrongCount), "student count", "is 3", "contains 2", "Regrade");

        Path legacy = store.save(pair);
        setStudentCount(legacy, null);
        check(store.load(legacy).students().size() == 2, "legacy metadata without student count remains supported");
    }

    private static void removeStudent(Path file, String username) throws IOException {
        List<List<String>> rows = mutableRows(file);
        int column = rows.get(0).indexOf("username");
        rows.subList(1, rows.size()).removeIf(row -> row.get(column).equals(username));
        writeRows(file, rows);
    }

    private static void setStudentCount(Path directory, String count) throws IOException {
        Path file = directory.resolve("run.properties");
        Properties meta = new Properties();
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            meta.load(reader);
        }
        if (count == null) {
            meta.remove("students");
        } else {
            meta.setProperty("students", count);
        }
        try (var writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            meta.store(writer, "Student-count integrity fixture");
        }
    }

    private static void replaceCell(Path file, int rowNumber, String field, String value) throws IOException {
        List<List<String>> rows = mutableRows(file);
        int column = rows.get(0).indexOf(field);
        rows.get(rowNumber).set(column, value);
        writeRows(file, rows);
    }

    private static void removeColumn(Path file, String field) throws IOException {
        List<List<String>> rows = mutableRows(file);
        int column = rows.get(0).indexOf(field);
        for (List<String> row : rows) {
            row.remove(column);
        }
        writeRows(file, rows);
    }

    private static void writeRows(Path file, List<List<String>> rows) throws IOException {
        List<String> lines = new ArrayList<>();
        for (List<String> row : rows) {
            lines.add(Csv.row(row));
        }
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    private static List<List<String>> mutableRows(Path file) throws IOException {
        List<List<String>> rows = new ArrayList<>();
        for (List<String> row : Csv.read(file)) {
            rows.add(new ArrayList<>(row));
        }
        return rows;
    }

    private static void rejects(IoAction action, String... fragments) throws IOException {
        try {
            action.run();
        } catch (IOException e) {
            for (String fragment : fragments) {
                if (!e.getMessage().contains(fragment)) {
                    throw new AssertionError("Expected error containing '" + fragment + "', got: " + e.getMessage(), e);
                }
            }
            checks++;
            return;
        }
        throw new AssertionError("Expected IOException containing " + List.of(fragments));
    }

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError(label);
        }
        checks++;
    }

    @FunctionalInterface
    private interface IoAction {
        void run() throws IOException;
    }
}

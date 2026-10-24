package report.scoresheet;

import filesystem.FileTree;

import java.util.*;
import grading.*;
import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDateTime;

/** AI-assisted with Codex: independent reconciliation checks using synthetic identities and model fixtures. */
public final class ScoresheetReconciliationTest {
    private static final ScoresheetExporter EXPORTER = new ScoresheetExporter();
    private static int checks;

    private ScoresheetReconciliationTest() { }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("scoresheet-reconciliation-");
        try {
            matchingAndPreservation(root);
            existingMarks(root);
            missingAndExtraResults(root);
            scorePolicies(root);
            incompleteResults(root);
            invalidNumbers(root);
            reopenedEquivalence(root);
            System.out.println("ScoresheetReconciliationTest: " + checks + " checks passed.");
        } finally {
            {
                var paths = FileTree.walk(root);
                paths.sort(Comparator.reverseOrder());
                for (Path path : paths) { Files.delete(path); }
            }
        }
    }

    private static void matchingAndPreservation(Path root) throws IOException {
        List<String> raw = ScoresheetTemplateTest.row("#00001", " #AMY.TAN.2025 ", "");
        raw.set(2, "O'Example, Jr."); raw.set(3, "'=unchanged\nName");
        raw.set(4, "+literal@example.invalid"); raw.set(6, "20.000");
        ExportPreview preview = preview(root, List.of(raw), student(" 2023-2024-Amy.Tan.2025 ", 12.5));
        check(preview.canExport() && preview.matchedCount() == 1 && preview.rowCount() == 1, "canonical identity matched");
        check(preview.changes().equals(List.of(new ExportPreview.Change(2, " #AMY.TAN.2025 ", "", "12.5"))),
                "change identifies physical row and raw username");
        List<String> expected = new ArrayList<>(raw); expected.set(5, "12.5");
        check(preview.rows().equals(List.of(expected)), "only numerator changed, including raw formula-like identity text");
        raw.set(3, "mutated fixture");
        check(preview.rows().get(0).get(3).equals("'=unchanged\nName"), "preview snapshots source cells");
        try { preview.rows().get(0).set(5, "99"); throw new AssertionError("Mutable preview row"); }
        catch (UnsupportedOperationException expectedError) { checks++; }
        try { preview.changes().clear(); throw new AssertionError("Mutable changes"); }
        catch (UnsupportedOperationException expectedError) { checks++; }

        ExportPreview duplicate = preview(root, List.of(row("#amy", "")), student("amy", 4), student("2023-2024-AMY", 4));
        blocked(duplicate, "Duplicate or empty result username");
        ExportPreview suffix = preview(root, List.of(row("#amy", "")), student("other-amy", 4));
        blocked(suffix, "No students matched");
        ExportPreview blank = preview(root, List.of(row("#amy", "")), student(" ", 4));
        blocked(blank, "Duplicate or empty result username");
    }

    private static void existingMarks(Path root) throws IOException {
        ExportPreview equal = preview(root, List.of(row("#amy", " 12.500 ")), student("amy", 12.5));
        check(equal.canExport() && equal.changes().isEmpty(), "equal existing score is exportable without change");
        check(equal.rows().get(0).get(5).equals(" 12.500 "), "equal score text preserved exactly");
        for (String mark : List.of("12.49", "13", "not-a-mark", "NaN", "Infinity", "=12.5")) {
            ExportPreview conflict = preview(root, List.of(row("#amy", mark)), student("amy", 12.5));
            blocked(conflict, "existing mark");
            check(conflict.rows().get(0).get(5).equals(mark), "conflicting score never overwritten: " + mark);
        }
    }

    private static void missingAndExtraResults(Path root) throws IOException {
        List<List<String>> rows = List.of(ScoresheetTemplateTest.row("#001", "#missing", "7.00"),
                ScoresheetTemplateTest.row("#002", "#amy", ""), ScoresheetTemplateTest.row("#003", "#absent", ""));
        ExportPreview missing = preview(root, rows, student("amy", 8));
        check(missing.canExport() && missing.matchedCount() == 1 && missing.warnings().size() == 2,
                "missing results warn without dropping roster rows");
        check(missing.rows().get(0).equals(rows.get(0)) && missing.rows().get(2).equals(rows.get(2)),
                "unmatched existing mark and blank remain intact");
        check(missing.changes().get(0).rowNumber() == 3, "template ordering wins over result ordering");
        blocked(preview(root, List.of(row("#amy", "")), student("amy", 8), student("extra", 9)), "no template student: extra");
        blocked(preview(root, List.of(row("#amy", ""))), "No students matched");
    }

    private static void scorePolicies(Path root) throws IOException {
        check(preview(root, List.of(row("#amy", "")), student("amy", 0)).rows().get(0).get(5).equals("0"),
                "graded zero is written explicitly");
        StudentResult penalized = model(1, 20, 12.34, 0.67, GradeStatus.PARTIAL, List.of(), List.of());
        ExportPreview penalty = preview(root, List.of(row("#amy", "")), penalized);
        check(penalty.canExport() && penalty.changes().get(0).after().equals("11.67"), "fractional penalty applied exactly once");
        StudentResult floored = model(1, 20, 2, 5, GradeStatus.PARTIAL, List.of(), List.of());
        check(preview(root, List.of(row("#amy", "")), floored).changes().get(0).after().equals("0"), "penalty floor uses engine total");
        for (GradeStatus status : List.of(GradeStatus.TIMEOUT, GradeStatus.RUNTIME_ERROR, GradeStatus.COMPILE_ERROR, GradeStatus.MISSING)) {
            ExportPreview flagged = preview(root, List.of(row("#amy", "")), model(1, 20, 0, 0, status, List.of(), List.of()));
            check(flagged.canExport() && !flagged.warnings().isEmpty(), "engine-defined score eligible with warning: " + status);
        }
        ExportPreview review = preview(root, List.of(row("#amy", "")),
                model(1, 20, 10, 0, GradeStatus.PARTIAL, List.of(), List.of("Manual review requested")));
        boolean hasManualReviewWarning = false;
        for (var s : review.warnings()) {
            if (s.contains("Manual review requested")) {
                hasManualReviewWarning = true;
                break;
            }
        }
        check(review.canExport() && hasManualReviewWarning,
                "review flag remains visible without suppressing computed mark");
        List<String> mismatch = row("#amy", ""); mismatch.set(6, "100");
        blocked(preview(root, List.of(mismatch), student("amy", 10)), "will not be rescaled");
        List<String> rounded = row("#amy", ""); rounded.set(6, "20.004");
        check(preview(root, List.of(rounded), student("amy", 10)).canExport(), "denominator comparison uses engine precision");
        rounded.set(6, "20.005");
        blocked(preview(root, List.of(rounded), student("amy", 10)), "differs from grading maximum");
        List<String> tiny = row("#amy", ""); tiny.set(6, "0.01");
        check(preview(root, List.of(tiny), model(1, 0.005, 0.01, 0, GradeStatus.FULL_MARKS,
                List.of(), List.of())).canExport(), "engine rounding of sub-cent maximum remains exportable");

        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            check(preview(root, List.of(row("#amy", "")), student("amy", 12.5)).changes().get(0).after().equals("12.5"),
                    "mark formatting remains decimal-point under another locale");
        } finally { Locale.setDefault(previous); }
    }

    private static void incompleteResults(Path root) throws IOException {
        blocked(preview(root, List.of(row("#amy", "")), model(1, 20, 0, 0, GradeStatus.NOT_GRADED, List.of(), List.of())),
                "has not been graded");
        blocked(preview(root, List.of(row("#amy", "")), model(1, 0, 0, 0, GradeStatus.ZERO,
                List.of("Review: maximum marks unknown; set grading.max.Q1 in the config"), List.of())), "unknown maximum marks");
        StudentResult noQuestions = new StudentResult("amy", "G1", List.of(), 0, List.of(), List.of());
        blocked(preview(root, List.of(row("#amy", "")), noQuestions), "no graded questions");
        QuestionResult empty = new QuestionResult("Q1", 1, List.of());
        blocked(preview(root, List.of(row("#amy", "")), withQuestions("amy", List.of(empty))), "incomplete question");
        QuestionResult complete = new QuestionResult("Q1", 1, List.of(part("Q1", "Q1", 20, 10, GradeStatus.PARTIAL, List.of())));
        blocked(preview(root, List.of(row("#amy", "")), withQuestions("amy", List.of(complete, complete))), "duplicate/incomplete question");
        QuestionResult duplicatePart = new QuestionResult("Q1", 1, List.of(complete.parts().get(0), complete.parts().get(0)));
        blocked(preview(root, List.of(row("#amy", "")), withQuestions("amy", List.of(duplicatePart))), "duplicate or misplaced part");
        QuestionResult misplaced = new QuestionResult("Q1", 1, List.of(part("Q2", "Q2", 20, 10, GradeStatus.PARTIAL, List.of())));
        blocked(preview(root, List.of(row("#amy", "")), withQuestions("amy", List.of(misplaced))), "misplaced part");
        QuestionResult q2 = new QuestionResult("Q2", 1, List.of(part("Q2", "Q2", 0, 0, GradeStatus.ZERO, List.of())));
        blocked(preview(root, List.of(row("#amy", ""), ScoresheetTemplateTest.row("#002", "#bob", "")),
                withQuestions("amy", List.of(complete)), withQuestions("bob", List.of(complete, q2))), "incomplete compared with this run");
        check(preview(root, List.of(row("#amy", "")), withQuestions("amy", List.of(complete, q2))).canExport(),
                "known zero maximum is not mistaken for unknown maximum");
    }

    private static void invalidNumbers(Path root) throws IOException {
        for (double value : new double[] {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -1}) {
            blocked(preview(root, List.of(row("#amy", "")), model(value, 20, 10, 0, GradeStatus.PARTIAL, List.of(), List.of())), "invalid weight");
            blocked(preview(root, List.of(row("#amy", "")), model(1, value, 10, 0, GradeStatus.PARTIAL, List.of(), List.of())), "invalid awarded/maximum");
            blocked(preview(root, List.of(row("#amy", "")), model(1, 20, value, 0, GradeStatus.PARTIAL, List.of(), List.of())), "invalid awarded/maximum");
            blocked(preview(root, List.of(row("#amy", "")), model(1, 20, 10, value, GradeStatus.PARTIAL, List.of(), List.of())), "invalid penalty");
        }
        blocked(preview(root, List.of(row("#amy", "")), model(1, 20, 21, 0, GradeStatus.PARTIAL, List.of(), List.of())), "invalid awarded/maximum");
        blocked(preview(root, List.of(row("#amy", "")), model(1, Double.MAX_VALUE, 10, 0, GradeStatus.PARTIAL, List.of(), List.of())), "invalid awarded/maximum");
        blocked(preview(root, List.of(row("#amy", "")), model(1e10, 1e10, 1e10, 0, GradeStatus.PARTIAL, List.of(), List.of())), "invalid weighted marks");
    }

    private static void reopenedEquivalence(Path root) throws IOException {
        List<QuestionResult> questions = List.of(
                new QuestionResult("Q1", 0.333333, List.of(part("Q1", "Q1", 3.123456, 2.456789, GradeStatus.PARTIAL, List.of()))),
                new QuestionResult("Q2", 1, List.of(part("Q2a", "Q2", 0.004, 0.004, GradeStatus.PARTIAL, List.of()),
                        part("Q2b", "Q2", 0.004, 0.004, GradeStatus.PARTIAL, List.of()))));
        GradingRun run = run(new StudentResult("amy", "G1", questions, 0.0051, List.of(), List.of()));
        List<String> row = row("#amy", ""); row.set(6, "1.05");
        ScoresheetTemplate template = template(root, List.of(row));
        ResultStore store = new ResultStore(root.resolve("results"));
        ExportPreview fresh = EXPORTER.preview(run, template);
        ExportPreview loaded = EXPORTER.preview(store.load(store.save(run)), template);
        check(fresh.canExport() && loaded.canExport(), "precise model eligible before and after reload");
        check(fresh.changes().get(0).after().equals("0.82"), "export uses weighted marks and penalty, not rounded percent");
        check(fresh.rows().equals(loaded.rows()) && fresh.changes().equals(loaded.changes()), "fresh and reopened exports agree");
    }

    private static List<String> row(String username, String mark) { return ScoresheetTemplateTest.row("#001", username, mark); }
    private static StudentResult student(String username, double awarded) {
        return withQuestions(username, List.of(new QuestionResult("Q1", 1,
                List.of(part("Q1", "Q1", 20, awarded, GradeStatus.PARTIAL, List.of())))));
    }
    private static StudentResult withQuestions(String username, List<QuestionResult> questions) {
        return new StudentResult(username, "G1", questions, 0, List.of(), List.of());
    }
    private static StudentResult model(double weight, double max, double awarded, double penalty,
            GradeStatus status, List<String> remarks, List<String> flags) {
        return new StudentResult("amy", "G1", List.of(new QuestionResult("Q1", weight,
                List.of(part("Q1", "Q1", max, awarded, status, remarks)))), penalty, List.of(), flags);
    }
    private static PartResult part(String name, String question, double max, double awarded, GradeStatus status, List<String> remarks) {
        return new PartResult(name, question, name + "Tester", max, awarded, status, List.of(), remarks, "");
    }
    private static GradingRun run(StudentResult... students) {
        return new GradingRun("20261012-120000", LocalDateTime.of(2026, 10, 12, 12, 0), "synthetic", List.of(students));
    }
    private static ScoresheetTemplate template(Path root, List<List<String>> rows) throws IOException {
        Path file = root.resolve("template.csv"); ScoresheetTemplateTest.write(file, rows);
        return ScoresheetTemplate.load(file);
    }
    private static ExportPreview preview(Path root, List<List<String>> rows, StudentResult... students) throws IOException {
        return EXPORTER.preview(run(students), template(root, rows));
    }
    private static void blocked(ExportPreview preview, String fragment) {
        boolean hasExpectedConflict = false;
        for (var s : preview.conflicts()) {
            if (s.contains(fragment)) {
                hasExpectedConflict = true;
                break;
            }
        }
        check(!preview.canExport() && hasExpectedConflict,
                "expected blocker '" + fragment + "', got " + preview.conflicts());
    }
    private static void check(boolean condition, String message) {
        if (!condition) { throw new AssertionError(message); } checks++;
    }
}

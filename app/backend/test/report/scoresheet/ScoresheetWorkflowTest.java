package report.scoresheet;

import csv.CsvCodec;
import grading.GradeStatus;
import grading.GradingRun;
import grading.PartResult;
import grading.QuestionResult;
import grading.ResultStore;
import grading.StudentResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** AI-assisted with Codex: six synthetic students exercise save, reopen, preview and export together. */
public final class ScoresheetWorkflowTest {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("scoresheet-workflow-");
        int checks = 0;
        try {
            List<String> expectedMarks = List.of("20", "0", "13.25", "6", "15", "10.2");
            List<StudentResult> students = new ArrayList<>();
            List<List<String>> roster = new ArrayList<>();
            for (int i = 0; i < expectedMarks.size(); i++) {
                // Deliberately reverse template ordering relative to GradingRun's username sorting.
                String username = "student" + (6 - i) + ".example.2025";
                roster.add(ScoresheetTemplateTest.row("#000" + (i + 1), "#" + username, ""));
                PartResult part = new PartResult("Q1a", "Q1", "Q1aTester", 20,
                        Double.parseDouble(expectedMarks.get(i)), GradeStatus.PARTIAL, List.of(), List.of(), "");
                students.add(new StudentResult("2023-2024-" + username, i < 3 ? "G1" : "G2",
                        List.of(new QuestionResult("Q1", 1, List.of(part))), 0, List.of(),
                        i == 1 ? List.of("Check submission") : List.of()));
            }
            GradingRun run = new GradingRun("20261012-100000", LocalDateTime.of(2026, 10, 12, 10, 0), "synthetic", students);
            Path templateFile = root.resolve("template.csv");
            ScoresheetTemplateTest.write(templateFile, roster);
            ScoresheetTemplate template = ScoresheetTemplate.load(templateFile);
            ResultStore store = new ResultStore(root.resolve("results"));
            Path saved = store.save(run);
            GradingRun reopened = store.load(saved);
            ScoresheetExporter exporter = new ScoresheetExporter();
            Path freshFile = root.resolve("fresh.csv");
            Path reopenedFile = root.resolve("reopened.csv");
            exporter.write(exporter.preview(run, template), freshFile, List.of(store.root()), false);
            exporter.write(exporter.preview(reopened, template), reopenedFile, List.of(store.root()), false);
            require(Files.mismatch(freshFile, reopenedFile) == -1, "Fresh and reopened exports differ"); checks++;
            List<List<String>> exported = CsvCodec.read(reopenedFile);
            require(exported.size() == 7 && exported.get(0).equals(ScoresheetTemplate.HEADER), "Invalid course schema/count"); checks++;
            for (int i = 0; i < roster.size(); i++) {
                List<String> expected = new ArrayList<>(roster.get(i)); expected.set(5, expectedMarks.get(i));
                require(exported.get(i + 1).equals(expected), "Incorrect cells/order at student row " + (i + 2)); checks++;
            }
            require(store.load(saved).equals(reopened), "Export modified saved run"); checks++;
            require(CsvCodec.read(templateFile).subList(1, 7).equals(roster), "Export modified source template"); checks++;
            System.out.println("ScoresheetWorkflowTest: " + checks + " checks passed.");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) { Files.delete(path); }
            }
        }
    }

    private static void require(boolean ok, String message) {
        if (!ok) { throw new AssertionError(message); }
    }
}

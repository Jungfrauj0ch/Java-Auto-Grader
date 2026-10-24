package grader;

import filesystem.FileTree;

import java.util.*;
import csv.CsvCodec;
import grading.*;
import java.nio.file.*;
import report.scoresheet.*;
import report.diagnostics.*;

public final class PipelineWorkflowTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        try (PipelineFixture fixture = new PipelineFixture()) {
            Files.writeString(fixture.testers.resolve("Q1aTester.java"), """
                    public class Q1aTester extends Q1a {
                        public static void main(String[] args) {
                            double score = 0;
                            System.out.println("Test 1: first");
                            if (first()) { System.out.println("Passed"); score += 1; }
                            System.out.println("Test 2: second");
                            if (second()) { System.out.println("Passed"); score += 1; }
                            System.out.println(score);
                        }
                    }
                    """);
            PipelineFixture.zip(fixture.submissions.resolve("good.zip"), "good/Q1/Q1a.java",
                    "public class Q1a { public static boolean first() { return true; }"
                    + " public static boolean second() { return true; } }");
            PipelineFixture.zip(fixture.submissions.resolve("missing.zip"), "missing/readme.txt", "No source");
            PipelineFixture.zip(fixture.submissions.resolve("compile.zip"), "compile/Q1/Q1a.java",
                    "public class Q1a { invalid source }");
            PipelineFixture.zip(fixture.submissions.resolve("timeout.zip"), "timeout/Q1/Q1a.java",
                    "public class Q1a { public static boolean first() { return true; }"
                    + " public static boolean second() { while (true) {} } }");
            Map<Path, byte[]> originals = new HashMap<>();
            {
                var paths = FileTree.list(fixture.submissions);
                for (Path archive : paths) { originals.put(archive, Files.readAllBytes(archive)); }
            }
            List<PipelineStage> stages = new ArrayList<>();
            var result = new GradingPipeline(fixture.config, null).run(new PipelineListener() {
                @Override public void stage(PipelineStage stage) { stages.add(stage); }
            });
            require(stages.equals(List.of(PipelineStage.PREPARING, PipelineStage.ARRANGING,
                    PipelineStage.TESTING, PipelineStage.SAVING, PipelineStage.COMPLETED)), "complete lifecycle");
            require(result.run().students().size() == 4, "student errors do not abort the batch");
            expect(result, "good", GradeStatus.FULL_MARKS, 2);
            expect(result, "missing", GradeStatus.MISSING, 0);
            expect(result, "compile", GradeStatus.COMPILE_ERROR, 0);
            expect(result, "timeout", GradeStatus.TIMEOUT, 1);
            require(Files.isRegularFile(result.savedTo().resolve("arrangement-report.csv")), "saved arrangement report");
            ResultStore store = new ResultStore(result.settings().resultsDir());
            var reopened = store.load(result.savedTo());
            require(reopened.equals(result.run()), "persisted identity and marks equal the returned run");
            require(store.listRuns().size() == 1, "one complete run is visible");
            // Reports must remain useful after the disposable arrangement and execution inputs are gone.
            FileTree.deleteRecursively(fixture.root.resolve("work"));
            FileTree.deleteRecursively(fixture.root.resolve("arranged"));
            RunDiagnostics diagnostics = store.loadDiagnostics(result.savedTo());
            require(diagnostics.equals(result.diagnostics()), "saved diagnostics equal the published snapshot");
            require(diagnostics.outcome() == RunDiagnostics.Outcome.COMPLETED
                    && diagnostics.coverage() == RunDiagnostics.Coverage.COMPLETE, "mixed batch has complete captured diagnostics");
            require(diagnostics.runId().equals(reopened.runId()) && !diagnostics.attemptId().isBlank(), "run and attempt identities retained");
            boolean hasAutomaticFix = false;
            for (var e : diagnostics.entries()) {
                if (Boolean.TRUE.equals(e.autoFixed())) {
                    hasAutomaticFix = true;
                    break;
                }
            }
            require(hasAutomaticFix, "automatic fixes retained");
            boolean hasUnresolvedAnomaly = false;
            for (var e : diagnostics.entries()) {
                if (Boolean.FALSE.equals(e.autoFixed())) {
                    hasUnresolvedAnomaly = true;
                    break;
                }
            }
            require(hasUnresolvedAnomaly, "unresolved anomalies retained");
            Optional<DiagnosticEntry> compilationEntry = Optional.empty();
            for (var e : diagnostics.entries()) {
                if (e.student().equals("compile")
                    && e.code().equals("COMPILATION_FAILED")) {
                    compilationEntry = Optional.of(e);
                    break;
                }
            }
            var compiler = compilationEntry.orElseThrow();
            require(compiler.exitCode() != null && compiler.exitCode() != 0
                    && compiler.durationMillis() != null && compiler.question().equals("Q1")
                    && compiler.tester().equals("Q1aTester"), "compiler phase metadata and context retained");
            require(compiler.evidence().get("stderr").contains("error"), "full captured compiler diagnostics survive scratch cleanup");
            Optional<DiagnosticEntry> timeoutEntry = Optional.empty();
            for (var e : diagnostics.entries()) {
                if (e.student().equals("timeout")
                    && e.code().equals("EXECUTION_TIMEOUT")) {
                    timeoutEntry = Optional.of(e);
                    break;
                }
            }
            var timeout = timeoutEntry.orElseThrow();
            require(timeout.evidence().get("stdout").contains("Passed"), "partial timeout stdout survives scratch cleanup");
            boolean hasTimeoutGrade = false;
            for (var e : diagnostics.entries()) {
                if (e.student().equals("timeout")
                    && e.gradeStatus().equals("TIMEOUT")) {
                    hasTimeoutGrade = true;
                    break;
                }
            }
            require(hasTimeoutGrade, "grading interpretation retained separately from execution evidence");
            boolean hasMissingSource = false;
            for (var e : diagnostics.entries()) {
                if (e.student().equals("missing")
                    && e.executionStatus().equals("MISSING_SOURCE")) {
                    hasMissingSource = true;
                    break;
                }
            }
            require(hasMissingSource, "skipped execution is represented honestly");
            require(Files.isRegularFile(result.savedTo().resolve(DiagnosticsIO.CSV_FILE))
                    && Files.isRegularFile(result.savedTo().resolve(DiagnosticsIO.TEXT_FILE))
                    && Files.isRegularFile(result.savedTo().resolve(DiagnosticsIO.METADATA_FILE)), "all diagnostic report artifacts published");

            Path templateFile = fixture.root.resolve("template.csv");
            List<List<String>> rows = new ArrayList<>();
            rows.add(ScoresheetTemplate.HEADER);
            for (String username : List.of("timeout", "missing", "good", "compile")) {
                rows.add(List.of("#" + rows.size(), "#" + username, "Last", "First",
                        username + "@example.test", "", "2.00", "#"));
            }
            List<String> csvRows = new ArrayList<>();
            for (List<String> row : rows) {
                csvRows.add(CsvCodec.row(row));
            }
            Files.writeString(templateFile, String.join("\r\n", csvRows) + "\r\n");
            byte[] templateBefore = Files.readAllBytes(templateFile);
            var template = ScoresheetTemplate.load(templateFile);
            var exporter = new ScoresheetExporter();
            var preview = exporter.preview(result.run(), template);
            require(preview.canExport() && preview.matchedCount() == 4, "complete error results can export");
            require(!preview.warnings().isEmpty(), "review warnings survive export preview");
            Path fresh = fixture.root.resolve("fresh.csv");
            Path saved = fixture.root.resolve("reopened.csv");
            exporter.write(preview, fresh, List.of(store.root()), false);
            exporter.write(exporter.preview(reopened, template), saved, List.of(store.root()), false);
            require(Files.mismatch(fresh, saved) == -1, "fresh and reopened exports are identical");
            List<List<String>> exported = CsvCodec.read(saved);
            require(exported.get(0).equals(ScoresheetTemplate.HEADER), "course schema preserved");
            List<String> expectedMarks = List.of("1", "0", "2", "0");
            for (int i = 1; i < rows.size(); i++) {
                List<String> expected = new ArrayList<>(rows.get(i));
                expected.set(ScoresheetTemplate.NUMERATOR, expectedMarks.get(i - 1));
                require(exported.get(i).equals(expected), "only numerator changed, in template order: " + i);
            }
            require(Arrays.equals(templateBefore, Files.readAllBytes(templateFile)), "source template untouched");
            for (var original : originals.entrySet()) {
                require(Arrays.equals(original.getValue(), Files.readAllBytes(original.getKey())), "input archive untouched");
            }
            require(store.load(result.savedTo()).equals(reopened), "export does not mutate saved results");
            require(store.loadDiagnostics(result.savedTo()).equals(diagnostics), "export does not mutate saved diagnostics");
        }
        System.out.println("PipelineWorkflowTest: " + checks + " checks passed.");
    }

    private static void expect(GradingPipeline.Result result, String username, GradeStatus status, double mark) {
        StudentResult student = result.run().student(username).orElseThrow();
        require(student.parts().get(0).status() == status, username + " status: " + student.parts());
        require(student.total() == mark && student.maxTotal() == 2, username + " marks");
    }

    private static void require(boolean condition, String message) {
        if (!condition) { throw new AssertionError(message); }
        checks++;
    }
}

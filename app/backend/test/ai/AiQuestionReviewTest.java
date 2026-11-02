package ai;

import filesystem.FileTree;
import marking.GradeStatus;
import marking.GradingRun;
import marking.PartResult;
import marking.QuestionResult;
import marking.ResultStore;
import marking.StudentResult;
import marking.TestCaseResult;
import marking.TestOutcome;
import report.diagnostics.DiagnosticEntry;
import report.diagnostics.RunDiagnostics;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Question-scoped review uses complete files and one explicit, synthetic provider call. */
public final class AiQuestionReviewTest {
    private static final String USER = "question.fixture";
    private static final String CONTEXT = "Q1: add the supplied integer values without changing the input.";
    private static final AiSettings SETTINGS = new AiSettings("synthetic-model", "NO_REAL_KEY", 5, 3000, 48000);
    private static int checks;

    public static void main(String[] args) throws Exception {
        selectedEvidence();
        invalidSelection();
        persistenceAndChanges();
        historicalFullStudentReview();
        System.out.println("AiQuestionReviewTest: " + checks + " checks passed.");
    }

    private static void selectedEvidence() throws Exception {
        try (Fixture fixture = new Fixture()) {
            // A problem in Q10 must not prevent a Q1 review, even when Q1 is a prefix of Q10.
            Files.writeString(fixture.otherSource, "x".repeat(64 * 1024 + 1));
            AiRequest request = fixture.preview("Q1");
            Map<String, Object> evidence = Json.object(Json.read(request.evidenceJson()));
            List<Map<String, Object>> records = records(request);
            check(fixture.service.questions(fixture.saved, USER).equals(List.of("Q1", "Q10", "Q2")),
                    "question choices come from the selected saved student, including missing source questions");
            check(request.question().equals("Q1") && evidence.get("scope").equals("one_question")
                            && evidence.get("question").equals("Q1"),
                    "the preview explicitly identifies its selected question");
            check(!request.payload().contains("Q10") && !request.payload().contains("OTHER_QUESTION")
                            && !request.payload().contains("OTHER_STUDENT"),
                    "exact question selection excludes prefix neighbours and other students");
            check(records.stream().noneMatch(row -> "student_totals".equals(row.get("kind"))),
                    "a question review does not present an overall student total");
            Map<String, Object> total = records.stream().filter(row -> "question_result".equals(row.get("kind")))
                    .findFirst().orElseThrow();
            check(((Number) total.get("awarded")).doubleValue() == 6
                            && ((Number) total.get("maximum")).doubleValue() == 8
                            && ((Number) total.get("question_weight")).doubleValue() == 2,
                    "selected question marks use the grading engine's weighted totals");
            check(records.stream().filter(row -> "part_result".equals(row.get("kind"))).count() == 2
                            && request.payload().contains("Q1_SELECTED_TEST"),
                    "the selected question retains all its parts and test evidence");
            check(request.payload().contains("Q1_DIAGNOSTIC") && !request.payload().contains("GLOBAL_NOTICE"),
                    "only diagnostics belonging to the selected question enter its review");
            List<Map<String, Object>> sources = records.stream()
                    .filter(row -> "source_file".equals(row.get("kind"))).toList();
            check(sources.size() == 2 && sources.stream().allMatch(row -> row.get("file").toString().startsWith("Q1/")),
                    "all selected question Java files are included and tester files are excluded");
            check(sources.stream().anyMatch(row -> fixture.fullCode.equals(row.get("code")))
                            && request.payload().contains("COMPLETE_SOURCE_TAIL"),
                    "question scoping keeps full file contents beyond four thousand characters");
            check(fixture.calls.get() == 0, "local question selection and preview do not call the provider");

            Files.writeString(fixture.otherSource, "class Other { int OTHER_QUESTION = 10; }\n");
            AiRequest other = fixture.preview("Q10");
            check(other.question().equals("Q10") && !other.payload().contains("COMPLETE_SOURCE_TAIL")
                            && !other.payload().contains("Q1_SELECTED_TEST"),
                    "selecting the prefix neighbour reverses the source and result scope");
            check(!fixture.service.previewHash(request).equals(fixture.service.previewHash(other)),
                    "changing question requires a different approval hash");
            AiRequest noSource = fixture.preview("Q2");
            check(AiFacts.sourceEvidenceIds(noSource).isEmpty() && noSource.question().equals("Q2"),
                    "a missing-source question remains reviewable without borrowing another question's code");
            AiRequest wholeClass = fixture.service.preview(fixture.saved, AiTask.CLASS_REVIEW, "", "");
            check(wholeClass.question().isBlank() && wholeClass.payload().contains("Q10")
                            && AiFacts.sourceEvidenceIds(wholeClass).isEmpty(),
                    "class review still covers the class and does not disclose source files");
        }
    }

    private static void invalidSelection() throws Exception {
        try (Fixture fixture = new Fixture()) {
            rejects(() -> fixture.service.preview(fixture.saved, AiTask.STUDENT_FEEDBACK, USER, CONTEXT),
                    "the old student entry point cannot silently review all questions");
            for (String question : List.of("", " ", "Q", "Q99", "../Q1")) {
                rejects(() -> fixture.preview(question), "invalid or absent question is rejected: " + question);
            }
            rejects(() -> fixture.service.preview(fixture.saved, AiTask.CLASS_REVIEW, "", "Q1", ""),
                    "class review cannot acquire a hidden question filter");
            rejects(() -> fixture.service.questions(fixture.saved, "unknown.student"),
                    "question choices require an exact saved student");
            check(fixture.calls.get() == 0, "invalid selection is rejected before contacting the provider");
        }
    }

    private static void persistenceAndChanges() throws Exception {
        try (Fixture fixture = new Fixture()) {
            Map<String, String> grades = hashes(fixture.saved);
            AiRequest request = fixture.preview("Q1");
            AiReport report = fixture.service.generate(request);
            check(fixture.calls.get() == 1 && report.question().equals("Q1") && report.ratings().isEmpty()
                            && report.findings().size() == 1,
                    "one explicit request produces descriptive feedback for the selected question");
            check(report.text().contains("Q1") && report.text().contains("only")
                            && !report.text().contains("Q10"),
                    "the downloaded report labels its limited scope without other-question facts");
            Files.writeString(fixture.otherSource, "class Other { int OTHER_QUESTION_CHANGED = 11; }\n");
            check(fixture.preview("Q1").inputHash().equals(request.inputHash()),
                    "changing unselected code does not invalidate an unchanged selected preview");
            Path saved = fixture.service.save(fixture.saved, request, report);
            check(AiReviewService.loadReportData(saved).equals(report)
                            && AiReviewService.loadReport(saved).equals(report.text()),
                    "question identity, descriptive feedback and exact report text survive saving and reopening");
            check(Files.readString(saved.getParent().resolve("request.json")).equals(request.payload()),
                    "the saved request retains the exact approved question evidence");
            AiReport wrongQuestion = new AiReport(report.task(), report.runId(), report.student(), report.model(),
                    report.provider(), report.generatedAt(), report.inputHash(), report.summary(), report.findings(),
                    report.limitations(), report.promptVersion(), report.observedFacts(), report.ratings(), "Q10");
            rejects(() -> fixture.service.save(fixture.saved, request, wrongQuestion),
                    "a report cannot be relabelled as another question");
            Files.writeString(fixture.source, fixture.fullCode.replace("COMPLETE_SOURCE_TAIL", "CHANGED_SOURCE_TAIL"));
            check(!fixture.preview("Q1").inputHash().equals(request.inputHash()),
                    "changes at the end of selected source invalidate the preview");
            rejects(() -> fixture.service.save(fixture.saved, request, report),
                    "saving refuses a report whose selected source changed after approval");
            check(AiReviewService.loadReportData(saved).equals(report),
                    "an older report retains its saved code snapshot and question label");
            check(fixture.calls.get() == 1 && hashes(fixture.saved).equals(grades),
                    "validation and persistence neither regenerate advice nor change saved course marks");
        }
    }

    private static void historicalFullStudentReview() throws Exception {
        try (Fixture fixture = new Fixture()) {
            String evidence = Json.write(Map.of("scope", "one_student", "records", List.of(Map.of(
                    "kind", "source_file", "id", "E0001", "file", "Q1/Answer.java", "start_line", 1,
                    "end_line", 1, "code", "class Answer {}")),
                    "source_review", Map.of("note", "Synthetic full student review from v8.")));
            AiRequest previous = new AiRequest(AiTask.STUDENT_FEEDBACK, fixture.run.runId(), USER, CONTEXT, evidence,
                    AiRequest.hash("grading-assistant-v8", AiTask.STUDENT_FEEDBACK, CONTEXT, evidence),
                    Set.of("E0001"), "grading-assistant-v8");
            AiReport report = AiReport.parse(response(previous), previous, "synthetic-model", "Groq");
            check(report.question().isBlank() && !report.text().contains("Selected question")
                            && !report.text().contains("Question: Q1"),
                    "v8 full-student reports do not acquire a new question-only claim");
            String originalText = report.text();
            Path saved = AiReportStore.save(fixture.saved, previous, report);
            check(AiReviewService.loadReport(saved).equals(originalText)
                            && AiReviewService.loadReportData(saved).equals(report),
                    "v8 full-source history reopens with unchanged text and provenance");
            rejects(() -> fixture.service.generate(previous), "historical v8 previews cannot generate under current scope rules");
            check(fixture.calls.get() == 0, "historical preview rejection makes no provider request");
        }
    }

    private static List<Map<String, Object>> records(AiRequest request) {
        return Json.array(Json.object(Json.read(request.evidenceJson())).get("records")).stream().map(Json::object).toList();
    }

    private static String response(AiRequest request) {
        Set<String> sources = AiFacts.sourceEvidenceIds(request);
        String sourceId = sources.isEmpty() ? "" : sources.iterator().next();
        if (AiReport.usesDescriptiveFeedback(request.promptVersion())) {
            return Json.write(Map.of("findings", sourceId.isEmpty() ? List.of() : List.of(Map.of(
                    "next_step", "The selected sum method uses clear control flow and preserves its input. No change is needed.",
                    "evidence_ids", List.of(sourceId)))));
        }
        Map<String, Object> ratings = new LinkedHashMap<>();
        for (String category : List.of("code_quality", "problem_solving", "java_usage")) {
            ratings.put(category, Map.of("score", sourceId.isEmpty() ? 0 : 3,
                    "reason", sourceId.isEmpty() ? "Source evidence is unavailable."
                            : "The selected method has clear control flow; give its variables descriptive names.",
                    "evidence_ids", sourceId.isEmpty() ? List.of() : List.of(sourceId)));
        }
        return Json.write(Map.of("findings", List.of(), "ratings", ratings));
    }

    private static Map<String, String> hashes(Path folder) throws IOException {
        Map<String, String> result = new TreeMap<>();
        try (var paths = Files.walk(folder)) {
            for (Path file : paths.filter(Files::isRegularFile).toList()) {
                result.put(folder.relativize(file).toString(), AiRequest.sha256(Files.readString(file)));
            }
        }
        return result;
    }

    private static void check(boolean condition, String message) {
        if (!condition) { throw new AssertionError(message); }
        checks++;
    }

    private static void rejects(Checked action, String message) throws Exception {
        try { action.run(); }
        catch (IllegalArgumentException | IOException expected) { checks++; return; }
        throw new AssertionError(message);
    }

    @FunctionalInterface private interface Checked { void run() throws Exception; }

    private static final class Fixture implements AutoCloseable {
        final Path root = Files.createTempDirectory("ai-question-review-");
        final Path arranged = root.resolve("arranged/run-selected");
        final Path source = arranged.resolve(USER + "/Q1/Answer.java");
        final Path otherSource = arranged.resolve(USER + "/Q10/Other.java");
        final String fullCode = "class Answer {\n" + " // Complete retained code coverage\n".repeat(150)
                + " int sum(int first, int second) { return first + second; } // COMPLETE_SOURCE_TAIL\n}\n";
        final AtomicInteger calls = new AtomicInteger();
        final GradingRun run;
        final Path saved;
        final AiReviewService service;

        Fixture() throws Exception {
            Files.createDirectories(source.getParent());
            Files.createDirectories(otherSource.getParent());
            Files.writeString(source, fullCode);
            Files.writeString(source.resolveSibling("Helper.java"), "class Helper { int value = 3; }\n");
            Files.writeString(source.resolveSibling("Q1aTester.java"), "PRIVATE_TESTER_SOURCE");
            Files.writeString(otherSource, "class Other { int OTHER_QUESTION = 10; }\n");
            QuestionResult first = new QuestionResult("Q1", 2, List.of(
                    part("Q1a", "Q1", "Q1_SELECTED_TEST", true), part("Q1b", "Q1", "Q1_SECOND_TEST", false)));
            QuestionResult other = new QuestionResult("Q10", 1,
                    List.of(part("Q10a", "Q10", "OTHER_QUESTION_TEST", false)));
            QuestionResult missing = new QuestionResult("Q2", 1,
                    List.of(new PartResult("Q2a", "Q2", "Q2aTester", 2, 0, GradeStatus.MISSING, List.of(), List.of(), "")));
            StudentResult student = new StudentResult(USER, "", List.of(first, other, missing), 0, List.of(), List.of());
            StudentResult second = new StudentResult("other.fixture", "", List.of(new QuestionResult("Q1", 1,
                    List.of(part("Q1a", "Q1", "OTHER_STUDENT_TEST", false)))), 0, List.of(), List.of());
            run = new GradingRun("20261102-120000", LocalDateTime.of(2026, 11, 2, 12, 0), "synthetic uploads", List.of(student, second));
            RunDiagnostics diagnostics = new RunDiagnostics("question-attempt", run.runId(), RunDiagnostics.Outcome.COMPLETED,
                    RunDiagnostics.Coverage.COMPLETE, Instant.EPOCH, Instant.EPOCH.plusSeconds(1), run.source(), List.of(
                    DiagnosticEntry.message("ARRANGING", "RUN_LOG", DiagnosticEntry.Severity.INFO, "Arranged submissions: " + arranged),
                    DiagnosticEntry.builder("EXECUTION", "Q1_DIAGNOSTIC", DiagnosticEntry.Severity.INFO).student(USER).question("Q1").build(),
                    DiagnosticEntry.builder("EXECUTION", "OTHER_QUESTION_NOTICE", DiagnosticEntry.Severity.WARNING).student(USER).question("Q10").build(),
                    DiagnosticEntry.builder("PREPARING", "GLOBAL_NOTICE", DiagnosticEntry.Severity.INFO).student(USER).build()));
            saved = new ResultStore(root.resolve("results")).save(run, null, diagnostics);
            service = new AiReviewService(SETTINGS, request -> { calls.incrementAndGet(); return response(request); },
                    root.resolve("arranged"), "Tester.java");
        }

        AiRequest preview(String question) throws IOException {
            return service.preview(saved, AiTask.STUDENT_FEEDBACK, USER, question, CONTEXT);
        }

        private static PartResult part(String part, String question, String marker, boolean passed) {
            TestCaseResult test = new TestCaseResult(1, marker, "3", passed ? "3" : "2",
                    passed ? TestOutcome.PASSED : TestOutcome.FAILED, "");
            return new PartResult(part, question, part + "Tester", 2, passed ? 2 : 1,
                    passed ? GradeStatus.FULL_MARKS : GradeStatus.PARTIAL, List.of(test), List.of(), "");
        }

        @Override public void close() throws IOException { FileTree.deleteRecursively(root); }
    }
}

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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Synthetic source reviews only: feedback never changes saved marks or calls a real AI provider. */
public final class AiStudentReviewTest {
    private static final List<String> CATEGORIES = List.of("code_quality", "problem_solving", "java_usage");
    private static final String CONTEXT = "Q1a: return the sum of the supplied integers without changing the list.";
    private static final AiSettings SETTINGS = new AiSettings("synthetic-model", "AI_STUDENT_TEST_NO_KEY", 5, 3000, 18000);
    private static int checks;

    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            if (args.length != 3 || !args[0].equals("--preview-hash")) {
                throw new IllegalArgumentException("Expected --preview-hash <saved run> <arranged root>");
            }
            AiReviewService service = new AiReviewService(SETTINGS,
                    request -> { throw new AssertionError("A local preview must not call a provider"); },
                    Path.of(args[2]), "Tester");
            System.out.println(service.previewHash(service.preview(Path.of(args[1]),
                    AiTask.STUDENT_FEEDBACK, "student.fixture", "Q1", CONTEXT)));
            return;
        }
        descriptiveFeedback();
        sourceRatings();
        invalidRatings();
        insufficientEvidence();
        separatePersistence();
        representativeFeedback();
        historicalSourceReview();
        System.out.println("AiStudentReviewTest: " + checks + " checks passed.");
    }

    private static void descriptiveFeedback() throws Exception {
        AiRequest request = request(true, CONTEXT);
        AiReport report = parse(feedback("E0002"), request);
        check(report.ratings().isEmpty() && report.data().keySet().equals(Set.of("findings")),
                "new student reports contain descriptive feedback without numerical ratings");
        check(report.findings().size() == 1 && report.findings().get(0).title().equals("Code feedback")
                        && report.findings().get(0).nextStep().contains("No change is needed"),
                "a source-grounded strength does not require an invented improvement");
        check(report.findings().get(0).explanation().contains("Q1/Utility1.java")
                        && report.summary().equals("1 feedback note for instructor review."),
                "Java still supplies observations and summary beside descriptive feedback");
        check(!report.text().contains(" / 5") && !report.text().contains("Scale:")
                        && !report.text().contains("Ratings") && report.text().contains("Marks are unchanged"),
                "new downloads omit the rating scale and retain the grading boundary");
        check(Json.object(AiReport.schema(request).get("properties")).keySet().equals(Set.of("findings")),
                "new student response schema asks only for evidence-linked feedback");
        rejects(() -> parse(response("E0002"), request), "unsolicited numerical ratings are rejected in new reports");
        Map<String, Object> forged = new LinkedHashMap<>(feedback("E0002"));
        forged.put("summary", "Invented overall grade");
        rejects(() -> parse(forged, request), "the model still cannot supply Java-owned summary or grades");
        check(parse(report.data(), request).findings().equals(report.findings()),
                "descriptive feedback survives serialization without numeric placeholders");
        check(!request.inputHash().equals(historicalRequest(true, CONTEXT).inputHash()),
                "the descriptive format requires a new preview even with unchanged source");
        AiReport noSource = parse(feedback(""), request(false, ""));
        check(noSource.ratings().isEmpty() && !noSource.text().contains("Not assessed"),
                "missing source produces no artificial rating categories");
        check(noSource.limitations().stream().anyMatch(line -> line.contains("No assessment context")),
                "missing requirements remain visible in descriptive reports");
    }

    private static void sourceRatings() throws Exception {
        AiRequest request = historicalRequest(true, CONTEXT);
        AiReport report = parse(response("E0002"), request);
        check(report.ratings().size() == 3 && report.ratings().stream().map(AiReport.Rating::category).toList().equals(CATEGORIES),
                "student report has exactly the three Java-owned rating categories");
        check(report.findings().size() == 1 && report.findings().get(0).evidenceIds().equals(List.of("E0002")),
                "source-only improvement remains useful when all recorded tests passed");
        check(report.ratings().stream().allMatch(rating -> rating.score() == 3
                        && rating.observations().contains("Q1/Utility1.java") && rating.observations().contains("1")),
                "numeric ratings carry source observations computed from the cited record");
        check(report.text().contains("Code quality: 3 / 5") && report.text().contains("Problem-solving approach: 3 / 5")
                        && report.text().contains("Java usage: 3 / 5") && report.text().contains("Marks are unchanged"),
                "text report presents advisory ratings without changing its grading boundary");
        check(report.limitations().stream().anyMatch(line -> line.contains("reviewed code only"))
                        && report.limitations().contains("Synthetic complete source files for this test only."),
                "ratings disclose their source coverage and limited scope");
        check(parse(report.data(), request).ratings().equals(report.ratings()),
                "serializing and reparsing ratings preserves reasons and Java observations");
        for (int score = 1; score <= 5; score++) {
            Map<String, Object> data = response("E0002");
            rating(data, "code_quality").put("score", score);
            check(parse(data, request).ratings().get(0).score() == score, "rating scale accepts " + score);
        }
        AiRequest classRequest = new AiRequest(AiTask.CLASS_REVIEW, request.runId(), "", request.context(),
                request.evidenceJson(), AiRequest.hash(AiTask.CLASS_REVIEW, request.context(), request.evidenceJson()),
                request.evidenceIds());
        rejects(() -> parse(response("E0002"), classRequest), "class review cannot accept student ratings");
        AiReport classReport = parse(Map.of("findings", List.of()), classRequest);
        check(classReport.ratings().isEmpty(), "class review keeps its findings-only contract");
        Path root = Files.createTempDirectory("ai-v10-ratings-history-");
        try {
            Path savedRun = Files.createDirectories(root.resolve("results").resolve(request.runId()));
            Path saved = AiReportStore.save(savedRun, request, report);
            String original = report.text();
            check(AiReviewService.loadReport(saved).equals(original)
                            && AiReviewService.loadReportData(saved).equals(report),
                    "saved v10 numerical reports reopen with their original wording and ratings");
            check(Files.readString(saved).equals(original), "viewing historical ratings does not rewrite the download");
        } finally {
            FileTree.deleteRecursively(root);
        }
    }

    private static void invalidRatings() throws Exception {
        AiRequest request = historicalRequest(true, CONTEXT);
        for (Object invalidScore : List.of(-1, 6, 2.5, "3", true)) {
            Map<String, Object> data = response("E0002");
            rating(data, "code_quality").put("score", invalidScore);
            rejects(() -> parse(data, request), "out-of-range or non-integer score rejected: " + invalidScore);
        }
        Map<String, Object> missing = response("E0002");
        ratings(missing).remove("java_usage");
        rejects(() -> parse(missing, request), "a missing category is rejected");
        Map<String, Object> extra = response("E0002");
        ratings(extra).put("student_ability", rating(extra, "code_quality"));
        rejects(() -> parse(extra, request), "an unrequested category is rejected");
        Map<String, Object> inventedFact = response("E0002");
        rating(inventedFact, "code_quality").put("observations", "AI invented factual observation");
        rejects(() -> parse(inventedFact, request), "model cannot write the Java-owned source observations");
        for (List<?> references : List.of(List.of("E9999"), List.of("E0002", "E0002"),
                List.of("E0001"), List.of(), List.of(42))) {
            Map<String, Object> data = response("E0002");
            rating(data, "code_quality").put("evidence_ids", references);
            rejects(() -> parse(data, request), "numeric ratings need distinct known source citations");
        }
        for (Object reason : List.of("", " \n\t", "x".repeat(1001), "bad\0text", 42)) {
            Map<String, Object> data = response("E0002");
            rating(data, "java_usage").put("reason", reason);
            rejects(() -> parse(data, request), "invalid rating explanation is rejected");
        }
    }

    private static void insufficientEvidence() throws Exception {
        AiRequest noSource = historicalRequest(false, CONTEXT);
        AiReport report = parse(response(""), noSource);
        check(report.ratings().stream().allMatch(rating -> rating.score() == 0 && rating.evidenceIds().isEmpty()),
                "no source permits explicitly unassessed ratings");
        check(report.text().contains("Not assessed") && !report.text().contains("0 / 5"),
                "not assessed is not a failing numeric rating");
        Map<String, Object> inventedScore = response("");
        rating(inventedScore, "java_usage").put("score", 4);
        rating(inventedScore, "java_usage").put("evidence_ids", List.of("E0001"));
        rejects(() -> parse(inventedScore, noSource), "test outcomes alone cannot establish code quality");
        AiRequest noContext = historicalRequest(true, "");
        rejects(() -> parse(response("E0002"), noContext), "problem-solving rating needs question requirements");
        Map<String, Object> partial = response("E0002");
        rating(partial, "problem_solving").put("score", 0);
        rating(partial, "problem_solving").put("reason", "Provide the actual question requirements before assessing the approach.");
        rating(partial, "problem_solving").put("evidence_ids", List.of());
        AiReport limited = parse(partial, noContext);
        check(limited.ratings().get(0).score() == 3 && limited.ratings().get(1).score() == 0,
                "code quality can be assessed while problem-solving remains unassessed");
        check(limited.limitations().stream().anyMatch(line -> line.contains("No assessment context")),
                "missing requirements are visible in report limitations");
    }

    private static void separatePersistence() throws Exception {
        Path root = Files.createTempDirectory("ai-student-review-");
        try {
            Path arranged = Files.createDirectories(root.resolve("arranged/run-fixture"));
            Path source = Files.createDirectories(arranged.resolve("student.fixture/Q1")).resolve("Utility1.java");
            String completeCode = "class Utility1 {\n    static int sum(int[] values) {\n        int total = 0;\n"
                    + "        for (int value : values) total += value;\n        return total;\n    }\n"
                    + "    // Retain this line for full-file coverage.\n".repeat(140)
                    + "    // FULL_SOURCE_TAIL_OLD\n}\n";
            Files.writeString(source, completeCode);
            TestCaseResult test = new TestCaseResult(1, "sum two integers", "3", "3", TestOutcome.PASSED, "");
            PartResult part = new PartResult("Q1a", "Q1", "Q1aTester", 2, 2, GradeStatus.FULL_MARKS,
                    List.of(test), List.of(), "");
            StudentResult student = new StudentResult("student.fixture", "", List.of(new QuestionResult("Q1", 1, List.of(part))),
                    0, List.of(), List.of());
            GradingRun run = new GradingRun("20261031-120000", LocalDateTime.of(2026, 10, 31, 12, 0),
                    root.resolve("uploads").toString(), List.of(student));
            Instant start = Instant.parse("2026-10-31T04:00:00Z");
            RunDiagnostics diagnostics = new RunDiagnostics("source-review-fixture", run.runId(), RunDiagnostics.Outcome.COMPLETED,
                    RunDiagnostics.Coverage.COMPLETE, start, start.plusSeconds(1), run.source(), List.of(
                    DiagnosticEntry.message("ARRANGING", "RUN_LOG", DiagnosticEntry.Severity.INFO,
                            "Arranged submissions: " + arranged)));
            Path saved = new ResultStore(root.resolve("results")).save(run, null, diagnostics);
            Map<String, String> grades = hashes(saved);
            AtomicInteger providerCalls = new AtomicInteger();
            AiReviewService service = new AiReviewService(SETTINGS, request -> {
                providerCalls.incrementAndGet();
                return Json.write(feedback(AiFacts.sourceEvidenceIds(request).iterator().next()));
            }, root.resolve("arranged"), "Tester");
            AiRequest request = service.preview(saved, AiTask.STUDENT_FEEDBACK, "student.fixture", "Q1", CONTEXT);
            check(!AiFacts.sourceEvidenceIds(request).isEmpty(), "student preview captures the selected retained code");
            check(request.payload().contains("FULL_SOURCE_TAIL_OLD"), "student preview includes the complete source beyond four thousand characters");
            checkFreshProcessPreview(saved, root.resolve("arranged"), service.previewHash(request));
            AiReport report = service.generate(request);
            Path file = service.save(saved, request, report);
            check(AiReviewService.loadReportData(file).equals(report)
                            && AiReviewService.loadReport(file).equals(report.text()),
                    "saved descriptive feedback and source references round-trip with their original timestamp and text");
            List<AiReport.Finding> changedFindings = new ArrayList<>(report.findings());
            AiReport.Finding first = changedFindings.get(0);
            changedFindings.set(0, new AiReport.Finding(first.title(), "Forged Java source observation",
                    first.nextStep(), first.priority(), first.evidenceIds()));
            AiReport forged = new AiReport(report.task(), report.runId(), report.student(), report.model(), report.provider(),
                    report.generatedAt(), report.inputHash(), report.summary(), changedFindings, report.limitations(),
                    report.promptVersion(), report.observedFacts(), report.ratings(), report.question());
            rejects(() -> service.save(saved, request, forged), "saving cannot replace Java source observations");
            Files.writeString(source, completeCode.replace("FULL_SOURCE_TAIL_OLD", "FULL_SOURCE_TAIL_NEW"));
            AiRequest changed = service.preview(saved, AiTask.STUDENT_FEEDBACK, "student.fixture", "Q1", CONTEXT);
            check(!request.inputHash().equals(changed.inputHash())
                            && !service.previewHash(request).equals(service.previewHash(changed)),
                    "editing the source tail invalidates the reviewed input hash");
            rejects(() -> service.save(saved, request, report), "stale source prevents saving an outdated review");
            check(AiReviewService.loadReportData(file).equals(report), "historical review still uses its saved source snapshot");
            Files.writeString(source, "class Utility1 {\n" + "// padding\n".repeat(2200) + "}\n");
            rejects(() -> service.preview(saved, AiTask.STUDENT_FEEDBACK, "student.fixture", "Q1", CONTEXT),
                    "a full-code request beyond the configured input limit is blocked before generation");
            Files.writeString(source, "x".repeat(64 * 1024 + 1));
            rejects(() -> service.preview(saved, AiTask.STUDENT_FEEDBACK, "student.fixture", "Q1", CONTEXT),
                    "a source file beyond the read limit cannot become a partial review");
            check(providerCalls.get() == 1, "oversized previews never make an extra provider request");
            check(hashes(saved).equals(grades), "reviews and source edits leave every saved grading file unchanged");
        } finally {
            FileTree.deleteRecursively(root);
        }
    }

    private static void historicalSourceReview() throws Exception {
        AiRequest current = request(true, CONTEXT);
        Map<String, Object> evidence = Json.object(Json.read(current.evidenceJson()));
        evidence.put("scope", "one_student");
        evidence.remove("question");
        List<Map<String, Object>> records = Json.array(evidence.get("records")).stream().map(Json::object).toList();
        records.stream().filter(row -> "source_file".equals(row.get("kind")))
                .forEach(row -> row.put("kind", "source_excerpt"));
        evidence.put("records", records);
        evidence.put("source_review", Map.of("note", "Synthetic source excerpts for this test only."));
        String json = Json.write(evidence);
        AiRequest previous = new AiRequest(current.task(), current.runId(), current.student(), current.context(), json,
                AiRequest.hash("grading-assistant-v7", current.task(), current.context(), json),
                current.evidenceIds(), "grading-assistant-v7");
        AiReport report = parse(response("E0002"), previous);
        check(report.ratings().get(0).observations().contains("source excerpt, lines 1-2")
                        && !report.text().contains("complete source file"),
                "historical source excerpts keep their original descriptions");
        check(report.limitations().contains("Source excerpts and output samples may be incomplete; missing evidence does not prove success or failure."),
                "historical v7 limitations are not replaced with full-source claims");
        check(previous.previewText().contains("Available student code excerpts"), "historical v7 previews retain their original scope");
        Path root = Files.createTempDirectory("ai-v7-history-");
        try {
            Path savedRun = Files.createDirectories(root.resolve("results").resolve(current.runId()));
            Path saved = AiReportStore.save(savedRun, previous, report);
            check(AiReviewService.loadReport(saved).equals(report.text())
                            && AiReviewService.loadReportData(saved).equals(report),
                    "historical v7 ratings and exact text still reopen unchanged");
        } finally {
            FileTree.deleteRecursively(root);
        }
    }

    /** Checks the full local report flow for three representative outcomes; it does not test model quality. */
    private static void representativeFeedback() throws Exception {
        Path root = Files.createTempDirectory("ai-feedback-outcomes-");
        try {
            for (GradeStatus status : List.of(GradeStatus.FULL_MARKS, GradeStatus.PARTIAL, GradeStatus.COMPILE_ERROR)) {
                Path scenario = Files.createDirectories(root.resolve(status.name()));
                Path arranged = Files.createDirectories(scenario.resolve("arranged/run-fixture/student.fixture/Q1"));
                String code = status == GradeStatus.COMPILE_ERROR
                        ? "class Utility1 { int sum(int[] values) { return 0 } }\n"
                        : status == GradeStatus.PARTIAL
                        ? "class Utility1 { int sum(int[] values) { return values[0]; } }\n"
                        : "class Utility1 { int sum(int[] values) { int total = 0; for (int value : values) total += value; return total; } }\n";
                Files.writeString(arranged.resolve("Utility1.java"), code);
                TestOutcome outcome = status == GradeStatus.FULL_MARKS ? TestOutcome.PASSED
                        : status == GradeStatus.PARTIAL ? TestOutcome.FAILED : TestOutcome.NOT_RUN;
                TestCaseResult test = new TestCaseResult(1, "sum two integers", "3",
                        outcome == TestOutcome.PASSED ? "3" : outcome == TestOutcome.FAILED ? "1" : "", outcome, "");
                double awarded = status == GradeStatus.FULL_MARKS ? 2 : status == GradeStatus.PARTIAL ? 1 : 0;
                PartResult part = new PartResult("Q1a", "Q1", "Q1aTester", 2, awarded, status, List.of(test), List.of(), "");
                StudentResult student = new StudentResult("student.fixture", "", List.of(new QuestionResult("Q1", 1, List.of(part))),
                        0, List.of(), List.of());
                GradingRun run = new GradingRun("20261102-120000", LocalDateTime.of(2026, 11, 2, 12, 0),
                        "synthetic submissions", List.of(student));
                RunDiagnostics diagnostics = new RunDiagnostics("feedback-outcome", run.runId(), RunDiagnostics.Outcome.COMPLETED,
                        RunDiagnostics.Coverage.COMPLETE, Instant.EPOCH, Instant.EPOCH.plusSeconds(1), run.source(), List.of(
                        DiagnosticEntry.message("ARRANGING", "RUN_LOG", DiagnosticEntry.Severity.INFO,
                                "Arranged submissions: " + scenario.resolve("arranged/run-fixture"))));
                Path saved = new ResultStore(scenario.resolve("results")).save(run, null, diagnostics);
                Map<String, String> originalGrades = hashes(saved);
                AtomicInteger calls = new AtomicInteger();
                AiReviewService service = new AiReviewService(SETTINGS, request -> {
                    calls.incrementAndGet();
                    check(request.payload().contains(status.name()) && request.payload().contains(outcome.name()),
                            "preview retains the Java-calculated outcome for " + status);
                    String id = AiFacts.sourceEvidenceIds(request).iterator().next();
                    String advice = status == GradeStatus.FULL_MARKS
                            ? "The sum method uses a clear accumulator and leaves the input unchanged. No change is needed."
                            : status == GradeStatus.PARTIAL
                            ? "The sum method only returns the first element. Trace how each supplied integer contributes to the total."
                            : "Check the return statement in Utility1.sum against the compiler diagnostic; it appears to be missing a semicolon.";
                    return Json.write(Map.of("findings", List.of(Map.of("next_step", advice, "evidence_ids", List.of(id)))));
                }, scenario.resolve("arranged"), "Tester");
                AiRequest request = service.preview(saved, AiTask.STUDENT_FEEDBACK, "student.fixture", "Q1", CONTEXT);
                check(calls.get() == 0 && request.payload().contains("assessment_context"),
                        "preview is local and includes the actual fixture requirements for " + status);
                AiReport report = service.generate(request);
                Path exported = service.save(saved, request, report);
                check(report.ratings().isEmpty() && report.findings().size() == 1
                                && !report.text().contains(" / 5") && report.observedFacts().contains(status.name()),
                        "descriptive feedback keeps the recorded result separate for " + status);
                check(AiReviewService.loadReport(exported).equals(report.text())
                                && AiReviewService.loadReportData(exported).equals(report),
                        "the descriptive download and reopened report match for " + status);
                check(calls.get() == 1 && hashes(saved).equals(originalGrades),
                        "one synthetic generation leaves all marks and run files unchanged for " + status);
            }
        } finally {
            FileTree.deleteRecursively(root);
        }
    }

    /** Javelit starts a new backend JVM for each preview/generation; map iteration must not alter the hash. */
    private static void checkFreshProcessPreview(Path saved, Path arranged, String expectedHash) throws Exception {
        String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        Path java = Path.of(System.getProperty("java.home"), "bin", executable);
        for (int attempt = 0; attempt < 2; attempt++) {
            Path log = Files.createTempFile(saved.getParent().getParent(), "preview-child-", ".txt");
            ProcessBuilder builder = new ProcessBuilder(java.toString(), "-cp", System.getProperty("java.class.path"),
                    AiStudentReviewTest.class.getName(), "--preview-hash", saved.toString(), arranged.toString());
            builder.environment().remove(SETTINGS.keyEnvironment());
            builder.environment().remove("GROQ_API_KEY");
            builder.redirectErrorStream(true).redirectOutput(log.toFile());
            Process process = builder.start();
            try {
                check(process.waitFor(15, TimeUnit.SECONDS), "fresh JVM preview completes within its timeout");
                check(process.exitValue() == 0, "fresh JVM preview succeeds without an API key: " + Files.readString(log));
                check(Files.readString(log).trim().equals(expectedHash),
                        "the same source preview has an identical approval hash in a fresh JVM");
            } finally {
                if (process.isAlive()) {
                    process.destroyForcibly();
                    process.waitFor(5, TimeUnit.SECONDS);
                }
                Files.deleteIfExists(log);
            }
        }
    }

    private static AiRequest request(boolean source, String context) {
        return request(source, context, AiRequest.PROMPT_VERSION);
    }

    private static AiRequest historicalRequest(boolean source, String context) {
        return request(source, context, "grading-assistant-v10");
    }

    private static AiRequest request(boolean source, String context, String version) {
        List<Map<String, Object>> records = new ArrayList<>();
        records.add(Map.of("kind", "test_result", "id", "E0001", "part", "Q1a", "test_number", 1, "outcome", "PASSED"));
        if (source) {
            records.add(Map.of("kind", "source_file", "id", "E0002", "file", "Q1/Utility1.java",
                    "start_line", 1, "end_line", 2, "code", "class Utility1 { int sum(int[] values) {\n"
                            + "int total = 0; for (int value : values) total += value; return total; } }\n"));
        }
        String evidence = Json.write(Map.of("scope", "one_question", "question", "Q1", "records", records,
                "source_review", Map.of("note", "Synthetic complete source files for this test only.")));
        return new AiRequest(AiTask.STUDENT_FEEDBACK, "synthetic-run", "student.fixture", context, evidence,
                AiRequest.hash(version, AiTask.STUDENT_FEEDBACK, context, evidence),
                source ? Set.of("E0001", "E0002") : Set.of("E0001"), version);
    }

    private static Map<String, Object> feedback(String sourceId) {
        return Map.of("findings", sourceId.isEmpty() ? List.of() : List.of(Map.of("evidence_ids", List.of(sourceId),
                "next_step", "The sum method uses a clear accumulator with a descriptive name. No change is needed.")));
    }

    private static Map<String, Object> response(String sourceId) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("findings", sourceId.isEmpty() ? List.of() : List.of(Map.of("evidence_ids", List.of(sourceId),
                "next_step", "Review the variable names in the cited method for clarity.")));
        Map<String, Object> ratings = new LinkedHashMap<>();
        for (String category : CATEGORIES) {
            Map<String, Object> rating = new LinkedHashMap<>();
            rating.put("score", sourceId.isEmpty() ? 0 : 3);
            rating.put("reason", sourceId.isEmpty() ? "Source evidence is unavailable; inspect the code before assessing it."
                    : "The reviewed method is straightforward. Give its variables names that explain their purpose.");
            rating.put("evidence_ids", sourceId.isEmpty() ? List.of() : List.of(sourceId));
            ratings.put(category, rating);
        }
        data.put("ratings", ratings);
        return data;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> ratings(Map<String, Object> response) {
        return (Map<String, Object>) response.get("ratings");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> rating(Map<String, Object> response, String category) {
        return (Map<String, Object>) ratings(response).get(category);
    }

    private static AiReport parse(Map<String, Object> response, AiRequest request) {
        return AiReport.parse(Json.write(response), request, "synthetic-model", "Groq");
    }

    private static Map<String, String> hashes(Path root) throws IOException {
        Map<String, String> result = new TreeMap<>();
        try (var paths = Files.walk(root)) {
            for (Path file : paths.filter(Files::isRegularFile).toList()) {
                result.put(root.relativize(file).toString(), AiRequest.sha256(Files.readString(file)));
            }
        }
        return result;
    }

    private static void rejects(Checked action, String message) throws Exception {
        try { action.run(); }
        catch (IllegalArgumentException | IOException expected) { checks++; return; }
        throw new AssertionError(message);
    }

    private static void check(boolean condition, String message) {
        if (!condition) { throw new AssertionError(message); }
        checks++;
    }

    @FunctionalInterface private interface Checked { void run() throws Exception; }
}

package ai;

import filesystem.FileTree;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Synthetic responses only: verifies no-change wording and historical report compatibility. */
public final class AiStarterReviewTest {
    private static int checks;
    private static final String OLD_SUMMARY = "No focused suggestions were returned. "
            + "This does not establish that the submissions are correct.";
    private static final String NO_CHANGES = "No supported changes suggested for the reviewed code. "
            + "This is not a guarantee of correctness.";

    public static void main(String[] args) throws Exception {
        emptyAndFilteredFindings();
        contextOnlyFeedback();
        historicalReport();
        System.out.println("AiStarterReviewTest: " + checks + " checks passed.");
    }

    private static void emptyAndFilteredFindings() {
        AiRequest request = request(AiRequest.PROMPT_VERSION);
        AiReport noChanges = parse(request, List.of());
        check(noChanges.summary().equals(NO_CHANGES),
                "an intentionally empty student review does not invent an improvement to fill space");
        check(noChanges.ratings().isEmpty(), "an empty descriptive report does not invent numerical ratings");
        check(noChanges.text().contains(NO_CHANGES) && noChanges.text().contains("Marks are unchanged"),
                "the downloaded no-change report retains its advisory boundary");

        AiReport filtered = parse(request, List.of(Map.of("next_step", "Recheck the already passing test.",
                "evidence_ids", List.of("E0001"))));
        check(filtered.findings().isEmpty() && filtered.summary().equals(NO_CHANGES),
                "discarded suggestions leave no supported change without claiming the code is correct");
        AiReport reparsed = AiReport.parse(Json.write(filtered.data()), request, "synthetic-model", "Groq");
        check(reparsed.summary().equals(filtered.summary()) && reparsed.findings().equals(filtered.findings())
                        && reparsed.ratings().equals(filtered.ratings()),
                "reparsing the saved filtered response preserves the summary and descriptive feedback");

        AiRequest classReview = new AiRequest(AiTask.CLASS_REVIEW, request.runId(), "", "", request.evidenceJson(),
                AiRequest.hash(AiTask.CLASS_REVIEW, "", request.evidenceJson()), request.evidenceIds());
        AiReport classReport = AiReport.parse(Json.write(Map.of("findings", List.of())), classReview, "synthetic-model");
        check(classReport.summary().equals(OLD_SUMMARY), "class review keeps its existing empty-findings wording");
    }

    private static void contextOnlyFeedback() {
        AiRequest original = request(AiRequest.PROMPT_VERSION);
        Map<String, Object> evidence = Json.object(Json.read(original.evidenceJson()));
        Map<String, Object> source = Json.object(Json.array(evidence.get("records")).get(1));
        source.put("review_start_line", 1);
        source.put("review_end_line", 0);
        source.put("context_only_start_line", 1);
        source.put("context_only_end_line", 4);
        evidence.put("records", List.of(Json.array(evidence.get("records")).get(0), source));
        String json = Json.write(evidence);
        AiRequest request = new AiRequest(original.task(), original.runId(), original.student(), original.context(), json,
                AiRequest.hash(original.task(), original.context(), json), original.evidenceIds());
        check(AiFacts.sourceEvidenceIds(request).isEmpty(), "context-only code is excluded from student review evidence");
        AiReport report = parse(request, List.of(Map.of("next_step", "Rename variables in the supplied main method.",
                "evidence_ids", List.of("E0002"))));
        check(report.findings().isEmpty() && report.summary().equals(NO_CHANGES),
                "feedback based only on supplied context code is excluded");
        Map<String, Object> properties = Json.object(AiReport.schema(request).get("properties"));
        check(properties.keySet().equals(Set.of("findings")),
                "context-only source does not add numeric placeholders to the response schema");
    }

    private static void historicalReport() throws Exception {
        AiRequest previous = request("grading-assistant-v9");
        AiReport report = parse(previous, List.of());
        check(report.summary().equals(OLD_SUMMARY) && !report.text().contains(NO_CHANGES),
                "v9 reports retain their original no-findings summary");
        check(report.observedFacts().contains("Q1/Q1a.java: complete source file, lines 1-4."),
                "historical source descriptions do not acquire inferred authorship ranges");
        check(report.question().equals("Q1") && report.text().contains("Question: Q1 only"),
                "v9 reports remain scoped to their original question");
        check(!previous.inputHash().equals(request(AiRequest.PROMPT_VERSION).inputHash()),
                "the revised prompt needs a fresh preview even when the underlying code is unchanged");
        Path root = Files.createTempDirectory("ai-v9-starter-history-");
        try {
            Path savedRun = Files.createDirectories(root.resolve("results").resolve(previous.runId()));
            Path saved = AiReportStore.save(savedRun, previous, report);
            String original = Files.readString(saved);
            check(AiReportStore.load(saved).equals(original) && AiReportStore.loadData(saved).equals(report),
                    "a saved v9 report reopens with exactly its original text and provenance");
            check(Files.readString(saved).equals(original), "opening history does not rewrite a saved report");
        } finally {
            FileTree.deleteRecursively(root);
        }
    }

    private static AiRequest request(String version) {
        String context = "Q1a: return the sum of the supplied integers.";
        String evidence = Json.write(Map.of("scope", "one_question", "question", "Q1",
                "records", List.of(
                        Map.of("kind", "test_result", "id", "E0001", "part", "Q1a", "test_number", 1, "outcome", "PASSED"),
                        Map.of("kind", "source_file", "id", "E0002", "file", "Q1/Q1a.java", "start_line", 1,
                                "end_line", 4, "code", "class Q1a {\n int sum(int[] values) {\n"
                                        + "  int total = 0; for (int value : values) total += value; return total;\n } }\n")),
                "source_review", Map.of("note", "Synthetic complete source files for this test only.")));
        return new AiRequest(AiTask.STUDENT_FEEDBACK, "synthetic-run", "student.fixture", context, evidence,
                AiRequest.hash(version, AiTask.STUDENT_FEEDBACK, context, evidence), Set.of("E0001", "E0002"), version);
    }

    private static AiReport parse(AiRequest request, List<Map<String, Object>> findings) {
        if (AiReport.usesDescriptiveFeedback(request.promptVersion())) {
            return AiReport.parse(Json.write(Map.of("findings", findings)), request, "synthetic-model", "Groq");
        }
        Map<String, Object> ratings = new LinkedHashMap<>();
        for (String category : List.of("code_quality", "problem_solving", "java_usage")) {
            ratings.put(category, Map.of("score", 4, "reason",
                    "Q1/Q1a.java lines 2-3 use a clear accumulator and preserve the required integer sum. No change needed.",
                    "evidence_ids", List.of("E0002")));
        }
        return AiReport.parse(Json.write(Map.of("findings", findings, "ratings", ratings)), request, "synthetic-model", "Groq");
    }

    private static void check(boolean condition, String message) {
        if (!condition) { throw new AssertionError(message); }
        checks++;
    }
}

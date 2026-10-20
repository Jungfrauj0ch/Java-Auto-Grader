package ai;

import config.AppConfig;
import filesystem.FileTree;
import grading.GradeStatus;
import grading.GradingRun;
import grading.PartResult;
import grading.QuestionResult;
import grading.ResultStore;
import grading.StudentResult;
import grading.TestCaseResult;
import grading.TestOutcome;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import report.diagnostics.DiagnosticEntry;
import report.diagnostics.RunDiagnostics;

/** AI-assisted with Codex: fake-provider review must preserve saved grades and disclose only bounded selected evidence. */
public final class AiReviewTest {
    private static final String FIRST = "2023-2024-alpha.fixture.2025";
    private static final String SECOND = "2023-2024-alphabet.fixture.2025";
    private static final String SECTION = "SECTION_PRIVATE_SENTINEL";
    private static final String RAW = "RAW_PROCESS_PRIVATE_SENTINEL";
    private static final String SOURCE = "SOURCE_CODE_PRIVATE_SENTINEL";
    private static final String EMAIL = "contact.fixture@example.test";
    private static final String WINDOWS_PATH = "C:\\private-student\\submission\\Answer.java";
    private static final String UNIX_PATH = "/home/private-student/submission/Answer.java";
    private static final AiSettings SETTINGS = new AiSettings("fake-model", "AI_REVIEW_TEST_NO_KEY", 5, 1000, 32000);
    private static int checks;

    private AiReviewTest() { }

    public static void main(String[] args) throws Exception {
        previewsAndModes();
        boundedEvidence();
        rejectedResponsesAndProviderFailure();
        separateReportPersistence();
        preparedContextPersistence();
        jsonBoundaryChecks();
        unicodePersistence();
        unicodeClipping();
        staleSnapshot();
        emptyRun();
        System.out.println("AiReviewTest: " + checks + " checks passed.");
    }

    private static void previewsAndModes() throws Exception {
        try (Fixture fixture = new Fixture(2, 2)) {
            Map<String, String> originalFiles = hashes(fixture.saved);
            AtomicInteger calls = new AtomicInteger();
            AtomicReference<AiRequest> received = new AtomicReference<>();
            AiReviewService service = new AiReviewService(SETTINGS, request -> {
                calls.incrementAndGet(); received.set(request); return response(request);
            });
            String context = "Explain boundary cases for " + FIRST + " and " + SECOND + "; contact " + EMAIL
                    + "; files " + WINDOWS_PATH + " and " + UNIX_PATH;
            for (AiTask task : AiTask.values()) {
                int before = calls.get();
                AiRequest request = service.preview(fixture.saved, task,
                        task == AiTask.STUDENT_FEEDBACK ? FIRST : "", context);
                check(calls.get() == before, "preview never calls provider: " + task);
                check(request.task() == task && request.runId().equals(fixture.run.runId()), "local request identity");
                check(!request.evidenceIds().isEmpty(), "preview contains citable evidence");
                check(request.inputHash().equals(AiRequest.hash(task, request.context(), request.evidenceJson())),
                        "hash covers the exact provider payload");
                String payload = request.payload();
                for (String excluded : List.of(FIRST, SECOND, EMAIL, WINDOWS_PATH, UNIX_PATH, SECTION, RAW, SOURCE,
                        fixture.root.toString(), fixture.root.toString().replace('\\', '/'), fixture.run.runId())) {
                    check(!payload.contains(excluded), "private data absent from provider payload");
                }
                check(!Json.object(Json.read(payload)).containsKey("student"), "local selected identity is not a payload field");
                check(request.previewText().contains(request.inputHash()) && request.previewText().contains(payload),
                        "preview shows the exact hashed request");
                AiReport report = service.generate(request);
                check(calls.get() == before + 1 && received.get().equals(request), "explicit generation sends preview unchanged");
                check(report.task() == task && report.runId().equals(request.runId()) && report.student().equals(request.student())
                        && report.model().equals(SETTINGS.model()) && report.inputHash().equals(request.inputHash()),
                        "report records mode, identity, model and exact input provenance");
            }
            rejects(() -> service.preview(fixture.saved, AiTask.STUDENT_FEEDBACK, "alpha.fixture", ""),
                    "partial student identity cannot select a different student");
            rejects(() -> service.preview(fixture.saved, AiTask.STUDENT_FEEDBACK, "missing.fixture", ""),
                    "unknown student rejected");
            rejects(() -> service.preview(fixture.saved, AiTask.STUDENT_FEEDBACK, "", ""), "student mode requires selection");
            AiRequest selected = service.preview(fixture.saved, AiTask.STUDENT_FEEDBACK, FIRST, "");
            check(selected.student().equals(FIRST), "selected identity retained locally");
            check(!selected.payload().contains("SECOND_STUDENT_TEST"), "student mode excludes other students' test evidence");
            check(selected.payload().contains("FIRST_STUDENT_TEST"), "student mode keeps selected test evidence");
            check(service.preview(fixture.saved, AiTask.STUDENT_FEEDBACK, FIRST.toUpperCase(java.util.Locale.ROOT), "")
                    .equals(selected), "case-insensitive exact selection resolves to canonical identity");
            for (String sensitive : List.of(FIRST, SECOND, EMAIL, WINDOWS_PATH, UNIX_PATH)) {
                AiRequest redacted = service.preview(fixture.saved, AiTask.CLASS_REVIEW, "", sensitive);
                check(!redacted.context().contains(sensitive) && redacted.context().contains("["),
                        "individual identity/email/path context is redacted");
            }
            Path config = Files.writeString(fixture.root.resolve("ai.properties"),
                    "ai.api.key.env=AI_REVIEW_TEST_INTENTIONALLY_ABSENT_941827\n", StandardCharsets.UTF_8);
            AiRequest withoutKey = new AiReviewService(AppConfig.load(config))
                    .preview(fixture.saved, AiTask.CLASS_REVIEW, "", "");
            check(!withoutKey.evidenceIds().isEmpty(), "production preview does not require API credentials");
            check(hashes(fixture.saved).equals(originalFiles), "preview and generation leave all saved files unchanged");
            check(fixture.store.load(fixture.saved).equals(fixture.run), "preview and generation leave mark model unchanged");
        }
    }

    // AI-assisted with Codex: omission counters reconcile with the source facts, and omitted IDs cannot be cited.
    private static void boundedEvidence() throws Exception {
        try (Fixture fixture = new Fixture(1, 120, 500)) {
            AiSettings bounded = new AiSettings("fake-model", "AI_REVIEW_TEST_NO_KEY", 5, 1000, 4000);
            AiReviewService service = new AiReviewService(bounded, request -> { throw new AssertionError("preview called provider"); });
            for (AiTask task : AiTask.values()) {
                String student = task == AiTask.STUDENT_FEEDBACK ? FIRST : "";
                AiRequest request = service.preview(fixture.saved, task, student, "");
                Map<String, Object> evidence = Json.object(Json.read(request.evidenceJson()));
                List<?> records = Json.array(evidence.get("records"));
                int omitted = ((Number) evidence.get("omitted_records")).intValue();
                check(request.payload().length() <= bounded.maxInputCharacters(), "complete task payload stays within configured cap");
                check(!records.isEmpty() && records.size() <= 500 && omitted > 0, "bounded evidence retains facts and declares omissions");
                check(records.size() + omitted == 123, "included plus omitted facts reconcile with totals, part, tests and diagnostic code");
                check(((Number) evidence.get("text_fields_shortened")).intValue() > 0, "long text shortening is explicit");
                var retainedIds = records.stream().map(row -> Json.string(Json.object(row).get("id")))
                        .collect(java.util.stream.Collectors.toSet());
                check(retainedIds.equals(request.evidenceIds()), "only retained records can be cited");
                check(service.preview(fixture.saved, task, student, "").equals(request), "bounded selection and hash are deterministic");
                check(Json.array(evidence.get("limitations")).size() > 0, "payload discloses evidence limits");
            }
            rejects(() -> service.preview(fixture.saved, AiTask.CLASS_REVIEW, "", "x".repeat(6001)),
                    "overlong context rejected without truncating instructor instructions silently");
            rejects(() -> service.preview(fixture.saved, AiTask.CLASS_REVIEW, "", "x".repeat(3500)),
                    "context cannot consume the configured evidence budget");
        }
    }

    private static void rejectedResponsesAndProviderFailure() throws Exception {
        try (Fixture fixture = new Fixture(2, 2)) {
            AiReviewService previewer = new AiReviewService(SETTINGS, AiReviewTest::response);
            AiRequest request = previewer.preview(fixture.saved, AiTask.CLASS_REVIEW, "", "");
            Map<String, String> originalFiles = hashes(fixture.saved);
            List<String> invalid = List.of("not JSON", "{}", "[]", "{\"summary\":true,\"findings\":[],\"limitations\":[]}",
                    "{\"summary\":\"\",\"findings\":[],\"limitations\":[]}",
                    "{\"summary\":\"Summary\",\"findings\":[],\"limitations\":[],\"extra\":true}",
                    response("E_UNKNOWN", "high"), response(firstId(request), "urgent"),
                    Json.write(Map.of("summary", "Summary", "findings", List.of(Map.of("title", "Finding",
                            "explanation", "Explanation", "next_step", "Review test", "priority", "low",
                            "evidence_ids", List.of())), "limitations", List.of())));
            for (String value : invalid) {
                AiReviewService invalidProvider = new AiReviewService(SETTINGS, ignored -> value);
                rejects(() -> invalidProvider.generate(request), "malformed or ungrounded provider response rejected");
            }
            AiReviewService emptyProvider = new AiReviewService(SETTINGS, ignored -> Json.write(Map.of(
                    "summary", "No additional findings supported by this evidence.", "findings", List.of(),
                    "limitations", List.of("No source code supplied."))));
            check(emptyProvider.generate(request) != null, "empty findings are valid, without invented findings");
            IOException unavailable = new IOException("fake provider unavailable");
            AiReviewService unavailableProvider = new AiReviewService(SETTINGS, ignored -> { throw unavailable; });
            rejects(() -> unavailableProvider.generate(request), "provider failure is surfaced");
            AtomicInteger forgedCalls = new AtomicInteger();
            AiReviewService guarded = new AiReviewService(SETTINGS, ignored -> {
                forgedCalls.incrementAndGet(); return response(request);
            });
            AiRequest forged = new AiRequest(request.task(), request.runId(), request.student(), "Changed context",
                    request.evidenceJson(), request.inputHash(), request.evidenceIds());
            rejects(() -> guarded.generate(forged), "modified request cannot retain an earlier input hash");
            check(forgedCalls.get() == 0, "invalid request rejected before provider call");
            AiRequest invalidIds = new AiRequest(request.task(), request.runId(), request.student(), request.context(),
                    request.evidenceJson(), request.inputHash(), java.util.Set.of("E9999"));
            rejects(() -> guarded.generate(invalidIds), "local evidence ID list must match the hashed records");
            check(forgedCalls.get() == 0, "invalid evidence IDs rejected before provider call");
            check(hashes(fixture.saved).equals(originalFiles), "rejected responses and provider failure cannot change saved data");
        }
    }

    private static void separateReportPersistence() throws Exception {
        try (Fixture fixture = new Fixture(2, 2)) {
            AiReviewService service = new AiReviewService(SETTINGS, AiReviewTest::response);
            AiRequest request = service.preview(fixture.saved, AiTask.STUDENT_FEEDBACK, FIRST, "Review boundary cases");
            AiReport report = service.generate(request);
            Map<String, String> originalFiles = hashes(fixture.saved);
            Path first = service.save(fixture.saved, request, report);
            check(Files.isRegularFile(first) && first.getFileName().toString().equals("report.txt"), "separate readable report saved");
            check(first.startsWith(fixture.saved.getParent().resolve(".ai-reviews")) && !first.startsWith(fixture.saved),
                    "AI files live outside immutable grade bundle");
            String firstText = service.loadReport(first);
            check(firstText.contains("Fixture summary") && firstText.contains(firstId(request)), "saved report retains findings and citations");
            check(firstText.contains(request.inputHash()), "human report records exact request hash");
            check(Files.readString(first.getParent().resolve("request.json")).equals(request.payload()), "persisted request is exactly the preview payload");
            Properties metadata = new Properties();
            try (var reader = Files.newBufferedReader(first.getParent().resolve("review.properties"), StandardCharsets.UTF_8)) {
                metadata.load(reader);
            }
            check(metadata.getProperty("input.sha256").equals(request.inputHash())
                    && metadata.getProperty("sha256.request.json").equals(AiRequest.sha256(request.payload()))
                    && metadata.getProperty("sha256.report.txt").equals(AiRequest.sha256(firstText)), "persisted provenance and artifact hashes match content");
            check(metadata.getProperty("run.id").equals(request.runId()) && metadata.getProperty("task").equals(request.task().option())
                    && metadata.getProperty("student").equals(request.student()), "local report metadata identifies selected run and student");
            Map<String, String> firstFiles = hashes(first.getParent());
            Path second = service.save(fixture.saved, request, report);
            check(!first.equals(second) && hashes(first.getParent()).equals(firstFiles), "repeated saves create separate immutable reports");
            check(service.loadReport(second).equals(firstText), "reopening preserves report text");
            check(fixture.store.listRuns().equals(List.of(fixture.saved)), "AI reports do not enter grading history");
            check(hashes(fixture.saved).equals(originalFiles), "save and reopen preserve every saved grading artifact");
            AiRequest other = service.preview(fixture.saved, AiTask.TEST_IDEAS, "", "Different review");
            rejects(() -> service.save(fixture.saved, other, report), "report cannot be attached to another request");
            check(hashes(fixture.saved).equals(originalFiles), "mismatched report does not alter grading artifacts");
            for (String name : List.of("report.txt", "request.json", "response.json")) {
                Path artifact = second.getParent().resolve(name);
                byte[] bytes = Files.readAllBytes(artifact);
                Files.writeString(artifact, "Modified " + name, StandardCharsets.UTF_8);
                rejects(() -> service.loadReport(second), "modified artifact fails integrity validation");
                Files.write(artifact, bytes);
                Files.delete(artifact);
                rejects(() -> service.loadReport(second), "missing artifact fails integrity validation");
                Files.write(artifact, bytes);
            }
            Path metadataFile = second.getParent().resolve("review.properties");
            byte[] metadataBytes = Files.readAllBytes(metadataFile);
            Files.delete(metadataFile);
            rejects(() -> service.loadReport(second), "missing provenance metadata rejected");
            Files.write(metadataFile, metadataBytes);
            Properties alteredMetadata = new Properties();
            try (var reader = Files.newBufferedReader(metadataFile, StandardCharsets.UTF_8)) { alteredMetadata.load(reader); }
            alteredMetadata.setProperty("input.sha256", "0".repeat(64));
            try (var writer = Files.newBufferedWriter(metadataFile, StandardCharsets.UTF_8)) {
                alteredMetadata.store(writer, "Fixture metadata tampering");
            }
            rejects(() -> service.loadReport(second), "changed request provenance cannot pass artifact-only integrity checks");
            Files.write(metadataFile, metadataBytes);
            check(service.loadReport(second).equals(firstText), "uncorrupted saved report remains readable");
        }
    }

    // AI-assisted with Codex: saving must use the exact approved context, including its redaction and shortening.
    private static void preparedContextPersistence() throws Exception {
        try (Fixture fixture = new Fixture(1, 1, 0, "student")) {
            AtomicInteger calls = new AtomicInteger();
            AiReviewService service = new AiReviewService(SETTINGS, request -> {
                calls.incrementAndGet();
                return response(request);
            });
            Map<String, String> originalFiles = hashes(fixture.saved);
            String expandingContext = " student".repeat(750);
            check(expandingContext.length() == 6000, "expansion fixture starts at the permitted context limit");
            for (String context : List.of("student", expandingContext)) {
                for (AiTask task : AiTask.values()) {
                    AiRequest request = service.preview(fixture.saved, task,
                            task == AiTask.STUDENT_FEEDBACK ? "student" : "", context);
                    if (context.equals("student")) {
                        check(request.context().equals("[student]"),
                                "username matching the redaction placeholder is replaced exactly once");
                    } else {
                        check(request.context().length() == 6000 && request.context().endsWith("…[shortened]"),
                                "redaction expansion is explicitly shortened within the context limit");
                    }
                    check(!request.context().contains("[[student]]"),
                            "prepared context has no repeated placeholder redaction");
                    Map<String, Object> evidence = Json.object(Json.read(request.evidenceJson()));
                    check(((Number) evidence.get("text_fields_shortened")).intValue() == 0,
                            "context shortening does not change the evidence-field shortening count");
                    check(service.preview(fixture.saved, task, request.student(), context).equals(request),
                            "unchanged source context produces a stable preview and hash");
                    AiReport report = service.generate(request);
                    int callsBeforeSave = calls.get();
                    Path savedReport = service.save(fixture.saved, request, report);
                    check(calls.get() == callsBeforeSave, "saving prepared context does not regenerate the report");
                    check(Files.readString(savedReport.getParent().resolve("request.json")).equals(request.payload()),
                            "saved request preserves the exact approved redacted context and evidence");
                    check(AiReviewService.loadReport(savedReport).equals(report.text()),
                            "report with prepared context saves and reopens without a false stale-evidence error");
                }
            }
            check(calls.get() == 6, "each requested report invokes only its fake provider once");
            check(hashes(fixture.saved).equals(originalFiles), "prepared-context saves leave all grading artifacts unchanged");
        }
    }

    // AI-assisted with Codex: reject malformed provider escapes and nesting before accepting structured evidence.
    private static void jsonBoundaryChecks() throws Exception {
        for (String sign : List.of("+", "-")) {
            String signedEscape = "\"" + '\\' + "u" + sign + "123\"";
            rejects(() -> Json.read(signedEscape), "Unicode escape accepts hexadecimal digits only");
        }
        rejects(() -> Json.read("[".repeat(60) + "0" + "]".repeat(60)),
                "excessively nested JSON arrays are rejected");
        rejects(() -> Json.read("{\"nested\":".repeat(60) + "null" + "}".repeat(60)),
                "excessively nested JSON objects are rejected");
        String text = "Quotes \" and backslash \\ and slash /; controls \b\f\n\r\t"
                + (char) 0 + "; Unicode café " + new String(Character.toChars(0x1f600));
        check(Json.read(Json.write(text)).equals(text), "JSON quoting round trips controls, punctuation and Unicode");
        Map<String, Object> structured = Map.of("message", text, "values", List.of("plain", text));
        check(Json.read(Json.write(structured)).equals(structured), "structured JSON preserves quoted evidence text");
        String legalEscapes = "\"" + '\\' + "u0041" + '\\' + "u00e9\"";
        check(Json.read(legalEscapes).equals("Aé"), "ordinary four-digit Unicode escapes remain valid");
    }

    // AI-assisted with Codex: accepted provider text must survive UTF-8 persistence without changing its meaning.
    private static void unicodePersistence() throws Exception {
        try (Fixture fixture = new Fixture(1, 1)) {
            AiReviewService previewer = new AiReviewService(SETTINGS, AiReviewTest::response);
            AiRequest request = previewer.preview(fixture.saved, AiTask.CLASS_REVIEW, "", "");
            Map<String, String> originalFiles = hashes(fixture.saved);
            for (String hex : List.of("d800", "dc00")) {
                String loneSurrogate = String.valueOf((char) Integer.parseInt(hex, 16));
                String escapedResponse = "{\"summary\":\"" + '\\' + "u" + hex + "\",\"findings\":[],\"limitations\":[]}";
                String literalResponse = "{\"summary\":\"" + loneSurrogate + "\",\"findings\":[],\"limitations\":[]}";
                for (String invalidResponse : List.of(escapedResponse, literalResponse)) {
                    AiReviewService invalidProvider = new AiReviewService(SETTINGS, ignored -> invalidResponse);
                    rejects(() -> invalidProvider.generate(request), "lone surrogate provider text is rejected before persistence");
                }
                rejects(() -> Json.write(loneSurrogate), "JSON writer rejects a lone surrogate rather than replacing it");
            }
            String emoji = new String(Character.toChars(0x1f600));
            AiReviewService emojiProvider = new AiReviewService(SETTINGS, value -> {
                Map<String, Object> data = Json.object(Json.read(response(value)));
                data.put("summary", "A valid Unicode summary " + emoji);
                return Json.write(data);
            });
            AiReport report = emojiProvider.generate(request);
            check(report.summary().equals("A valid Unicode summary " + emoji), "valid surrogate pair survives response parsing");
            Path saved = emojiProvider.save(fixture.saved, request, report);
            String reopened = AiReviewService.loadReport(saved);
            check(reopened.equals(report.text()) && reopened.contains(emoji), "emoji report saves and reopens with exact text");
            Map<String, Object> response = Json.object(Json.read(Files.readString(saved.getParent().resolve("response.json"))));
            check(response.get("summary").equals(report.summary()), "saved structured response preserves the emoji");
            check(hashes(fixture.saved).equals(originalFiles), "Unicode handling leaves all saved grades unchanged");
        }
    }

    // AI-assisted with Codex: the truncation boundary may fall between a supplementary character's UTF-16 units.
    private static void unicodeClipping() throws Exception {
        String emoji = new String(Character.toChars(0x1f600));
        int prefixLimit = 360 - "…[shortened]".length();
        String description = "x".repeat(prefixLimit - 1) + emoji + " boundary detail".repeat(10);
        try (Fixture fixture = new Fixture(1, 1, 0, FIRST, description)) {
            AiReviewService service = new AiReviewService(SETTINGS, AiReviewTest::response);
            AiRequest request = service.preview(fixture.saved, AiTask.STUDENT_FEEDBACK, FIRST, "");
            Map<String, Object> evidence = Json.object(Json.read(request.evidenceJson()));
            String clipped = Json.array(evidence.get("records")).stream().map(Json::object)
                    .filter(record -> record.get("kind").equals("test_result"))
                    .map(record -> Json.string(record.get("description"))).findFirst().orElseThrow();
            check(clipped.length() <= 360 && clipped.endsWith("…[shortened]"), "pair-boundary evidence remains explicitly bounded");
            check(new String(clipped.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8).equals(clipped),
                    "clipped evidence contains no orphan surrogate replaced by UTF-8 encoding");
            check(Json.object(Json.read(request.payload())).containsKey("evidence"), "clipped evidence remains valid JSON");
            AiReport report = service.generate(request);
            check(AiReviewService.loadReport(service.save(fixture.saved, request, report)).equals(report.text()),
                    "pair-boundary evidence remains valid through report generation, saving and reopening");
        }
    }

    private static void staleSnapshot() throws Exception {
        try (Fixture fixture = new Fixture(2, 2)) {
            AiReviewService service = new AiReviewService(SETTINGS, AiReviewTest::response);
            AiRequest request = service.preview(fixture.saved, AiTask.CLASS_REVIEW, "", "");
            AiReport report = service.generate(request);
            List<StudentResult> students = new ArrayList<>(fixture.run.students());
            StudentResult original = students.get(0);
            PartResult old = original.parts().get(0);
            PartResult changed = new PartResult(old.part(), old.question(), old.testerName(), old.maxMarks(), 0,
                    GradeStatus.ZERO, old.testCases(), old.remarks(), old.rawOutput());
            students.set(0, new StudentResult(original.username(), original.section(),
                    List.of(new QuestionResult("Q1", 1, List.of(changed))), 0, List.of(), original.flags()));
            GradingRun updated = new GradingRun(fixture.run.runId(), fixture.run.createdAt(), fixture.run.source(), students);
            Path replacement = new ResultStore(fixture.root.resolve("replacement-results")).save(updated, null, fixture.diagnostics);
            try (var files = Files.walk(replacement)) {
                for (Path file : files.filter(Files::isRegularFile).toList()) {
                    Path destination = fixture.saved.resolve(replacement.relativize(file));
                    Files.createDirectories(destination.getParent());
                    Files.copy(file, destination, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            check(fixture.store.load(fixture.saved).equals(updated), "stale test uses a valid changed saved run");
            Map<String, String> changedFiles = hashes(fixture.saved);
            rejects(() -> service.save(fixture.saved, request, report), "changed saved evidence requires a new preview");
            check(hashes(fixture.saved).equals(changedFiles), "stale-request rejection preserves the current saved run");
        }
    }

    private static void emptyRun() throws Exception {
        try (Fixture fixture = new Fixture(0, 0)) {
            AiReviewService service = new AiReviewService(SETTINGS, request -> { throw new AssertionError("provider called for empty run"); });
            rejects(() -> service.preview(fixture.saved, AiTask.CLASS_REVIEW, "", ""), "empty saved run cannot produce an AI review");
        }
    }

    private static String response(AiRequest request) { return response(firstId(request), "medium"); }
    private static String firstId(AiRequest request) { return request.evidenceIds().stream().sorted().findFirst().orElseThrow(); }
    private static String response(String evidence, String priority) {
        return Json.write(Map.of("summary", "Fixture summary", "findings", List.of(Map.of(
                "title", "Check a boundary", "explanation", "The referenced test supports further review.",
                "next_step", "Try an empty input.", "priority", priority, "evidence_ids", List.of(evidence))),
                "limitations", List.of("Source code was not supplied.")));
    }

    private static Map<String, String> hashes(Path folder) throws IOException {
        Map<String, String> values = new LinkedHashMap<>();
        try (var paths = Files.walk(folder)) {
            for (Path path : paths.filter(Files::isRegularFile).sorted().toList()) {
                values.put(folder.relativize(path).toString(), java.util.HexFormat.of().formatHex(sha256(Files.readAllBytes(path))));
            }
        }
        return values;
    }
    private static byte[] sha256(byte[] bytes) {
        try { return java.security.MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    private static void check(boolean valid, String message) { if (!valid) throw new AssertionError(message); checks++; }
    @FunctionalInterface private interface Checked { void run() throws Exception; }
    private static void rejects(Checked action, String message) throws Exception {
        try { action.run(); }
        catch (IOException | IllegalArgumentException | IllegalStateException expected) { checks++; return; }
        throw new AssertionError(message);
    }

    private static final class Fixture implements AutoCloseable {
        final Path root = Files.createTempDirectory("ai-review-test-");
        final ResultStore store = new ResultStore(root.resolve("results"));
        final GradingRun run;
        final RunDiagnostics diagnostics;
        final Path saved;

        Fixture(int count, int testsPerStudent) throws Exception { this(count, testsPerStudent, 0); }

        Fixture(int count, int testsPerStudent, int padding) throws Exception {
            this(count, testsPerStudent, padding, FIRST);
        }

        Fixture(int count, int testsPerStudent, int padding, String firstUsername) throws Exception {
            this(count, testsPerStudent, padding, firstUsername, null);
        }

        Fixture(int count, int testsPerStudent, int padding, String firstUsername, String descriptionOverride) throws Exception {
            List<StudentResult> students = new ArrayList<>();
            List<DiagnosticEntry> entries = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                String user = i == 0 ? firstUsername : i == 1 ? SECOND : "fixture.student." + i;
                List<TestCaseResult> tests = new ArrayList<>();
                for (int number = 1; number <= testsPerStudent; number++) {
                    String description = (i == 0 ? "FIRST_STUDENT_TEST" : "SECOND_STUDENT_TEST")
                            + " " + number + " " + "x".repeat(padding) + " " + user + " " + EMAIL + " " + WINDOWS_PATH + " " + UNIX_PATH;
                    if (descriptionOverride != null) { description = descriptionOverride; }
                    tests.add(new TestCaseResult(number, description, "expected", "actual", TestOutcome.FAILED, "Test detail"));
                }
                PartResult part = new PartResult("Q1a", "Q1", "Q1aTester", 2, 1, GradeStatus.PARTIAL, tests,
                        List.of("Review " + user + " " + EMAIL), RAW);
                students.add(new StudentResult(user, SECTION, List.of(new QuestionResult("Q1", 1, List.of(part))),
                        0, List.of(), List.of("Review fixture result")));
                entries.add(DiagnosticEntry.builder("EXECUTION", "EXECUTION_RESULT", DiagnosticEntry.Severity.WARNING)
                        .student(user).question("Q1").part("Q1a").tester("Q1aTester")
                        .evidence("stdout", RAW).evidence("stderr", SOURCE).build());
            }
            run = new GradingRun("20261020-220000", LocalDateTime.of(2026, 10, 20, 22, 0),
                    root.resolve("private-submissions").toString(), students);
            Instant start = Instant.parse("2026-10-20T14:00:00Z");
            diagnostics = new RunDiagnostics("fixture-attempt", run.runId(), RunDiagnostics.Outcome.COMPLETED,
                    RunDiagnostics.Coverage.COMPLETE, start, start.plusSeconds(2), run.source(), entries);
            saved = store.save(run, null, diagnostics);
            Files.writeString(root.resolve("Answer.java"), SOURCE, StandardCharsets.UTF_8);
        }
        @Override public void close() throws IOException { FileTree.deleteRecursively(root); }
    }
}

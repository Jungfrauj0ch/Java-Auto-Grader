package ai;

import config.AppConfig;
import filesystem.FileTree;
import marking.GradeStatus;
import marking.GradingRun;
import marking.PartResult;
import marking.QuestionResult;
import marking.ResultStore;
import marking.StudentResult;
import marking.TestCaseResult;
import marking.TestOutcome;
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
        safeValidationDiagnostics();
        separateReportPersistence();
        providerProvenance();
        observedFactsAndPromptVersions();
        javaOwnsReportObservations();
        feedbackFocus();
        previousPromptCompatibility();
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
            for (AiTask task : AiTask.available()) {
                int before = calls.get();
                AiRequest request = service.preview(fixture.saved, task,
                        task == AiTask.STUDENT_FEEDBACK ? FIRST : "", task == AiTask.STUDENT_FEEDBACK ? "Q1" : "", context);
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
                Path savedReport = service.save(fixture.saved, request, report);
                check(AiReviewService.loadReport(savedReport).equals(report.text()),
                        "checks and local observations save and reopen for " + task);
            }
            rejects(() -> service.preview(fixture.saved, AiTask.STUDENT_FEEDBACK, "alpha.fixture", "Q1", ""),
                    "partial student identity cannot select a different student");
            rejects(() -> service.preview(fixture.saved, AiTask.STUDENT_FEEDBACK, "missing.fixture", "Q1", ""),
                    "unknown student rejected");
            rejects(() -> service.preview(fixture.saved, AiTask.STUDENT_FEEDBACK, "", "Q1", ""), "student mode requires selection");
            AiRequest selected = service.preview(fixture.saved, AiTask.STUDENT_FEEDBACK, FIRST, "Q1", "");
            check(selected.student().equals(FIRST), "selected identity retained locally");
            check(!selected.payload().contains("SECOND_STUDENT_TEST"), "student mode excludes other students' test evidence");
            check(selected.payload().contains("FIRST_STUDENT_TEST"), "student mode keeps selected test evidence");
            check(service.preview(fixture.saved, AiTask.STUDENT_FEEDBACK, FIRST.toUpperCase(java.util.Locale.ROOT), "Q1", "")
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
            for (AiTask task : AiTask.available()) {
                String student = task == AiTask.STUDENT_FEEDBACK ? FIRST : "";
                AiRequest request = service.preview(fixture.saved, task, student, task == AiTask.STUDENT_FEEDBACK ? "Q1" : "", "");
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
                check(schemaEvidenceIds(request).equals(request.evidenceIds().stream().sorted().toList()),
                        "response schema permits only retained evidence, excluding omitted records");
                check(service.preview(fixture.saved, task, student, task == AiTask.STUDENT_FEEDBACK ? "Q1" : "", "").equals(request), "bounded selection and hash are deterministic");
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
            List<String> invalid = List.of("not JSON", "{}", "[]", "{\"findings\":true}",
                    "{\"findings\":[],\"extra\":true}",
                    response("E_UNKNOWN", "Review the case."), response(firstId(request), ""),
                    response(firstId(request), "x".repeat(2001)), response(firstId(request), "bad\0text"),
                    Json.write(Map.of("findings", List.of(Map.of("next_step", "Review the case.", "evidence_ids", List.of())))),
                    Json.write(Map.of("findings", List.of(Map.of("next_step", "Review the case.",
                            "evidence_ids", List.of(firstId(request), firstId(request)))))),
                    Json.write(Map.of("findings", java.util.Collections.nCopies(5,
                            Map.of("next_step", "Review the case.", "evidence_ids", List.of(firstId(request)))))));
            for (String value : invalid) {
                AiReviewService invalidProvider = new AiReviewService(SETTINGS, ignored -> value);
                rejects(() -> invalidProvider.generate(request), "malformed or ungrounded provider response rejected");
            }
            AiReviewService emptyProvider = new AiReviewService(SETTINGS, ignored -> "{\"findings\":[]}");
            check(emptyProvider.generate(request).findings().isEmpty(), "empty findings are valid, without invented findings");
            AiReviewService fourChecks = new AiReviewService(SETTINGS, ignored -> Json.write(Map.of("findings",
                    java.util.Collections.nCopies(4, Map.of("next_step", "x".repeat(2000),
                            "evidence_ids", List.of(firstId(request)))))));
            check(fourChecks.generate(request).findings().size() == 4, "four checks at the text limit are accepted");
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

    private static void safeValidationDiagnostics() throws Exception {
        try (Fixture fixture = new Fixture(2, 2)) {
            AiReviewService previewer = new AiReviewService(SETTINGS, AiReviewTest::response);
            AiRequest request = previewer.preview(fixture.saved, AiTask.CLASS_REVIEW, "", "");
            Map<String, String> originalFiles = hashes(fixture.root);
            String id = firstId(request);
            String privateText = "PRIVATE_PROVIDER_CONTENT " + WINDOWS_PATH;
            Map<String, Object> finding = Map.of("next_step", privateText, "evidence_ids", List.of(id));
            Map<String, String> cases = new LinkedHashMap<>();
            cases.put(Json.write(Map.of("findings", List.of(), privateText, true)),
                    "The report must contain only the findings field.");
            cases.put(Json.write(Map.of("findings", privateText)), "The findings field must be a list.");
            cases.put(Json.write(Map.of("findings", java.util.Collections.nCopies(5, finding))),
                    "The report contains more than four suggestions.");
            cases.put(Json.write(Map.of("findings", List.of(privateText))), "Each suggestion must be an object.");
            cases.put(Json.write(Map.of("findings", List.of(Map.of("next_step", privateText)))),
                    "Each suggestion must contain only next_step and evidence_ids.");
            cases.put(reportFields(privateText, privateText), "Evidence references must be a list.");
            cases.put(reportFields(privateText, List.of()), "Each suggestion must cite at least one evidence record.");
            cases.put(reportFields(privateText, java.util.Collections.nCopies(13, id)),
                    "A suggestion cites more than twelve evidence records.");
            cases.put(reportFields(privateText, List.of(42)), "Evidence IDs must be text.");
            cases.put(reportFields(privateText, List.of(privateText)),
                    "A suggestion cites an evidence ID that was not in the preview.");
            cases.put(reportFields(privateText, List.of(id, id)), "A suggestion repeats an evidence ID.");
            cases.put(reportFields(42, List.of(id)), "Report text must be a string.");
            cases.put(reportFields(" \t\n", List.of(id)), "Report text must not be blank.");
            cases.put(reportFields(privateText + "x".repeat(2001), List.of(id)),
                    "Report text exceeds the 2000-character limit.");
            cases.put(reportFields(privateText + "\0", List.of(id)), "Report text contains a null character.");
            for (var example : cases.entrySet()) {
                AtomicInteger calls = new AtomicInteger();
                AiReviewService service = new AiReviewService(SETTINGS, ignored -> {
                    calls.incrementAndGet(); return example.getKey();
                });
                try {
                    service.generate(request);
                    throw new AssertionError("Invalid report accepted: " + example.getValue());
                } catch (IOException expected) {
                    check(expected.getMessage().equals("AI report validation failed: " + example.getValue()
                                    + " No grades were changed."),
                            "validation reports the failed rule: " + example.getValue());
                    java.io.StringWriter trace = new java.io.StringWriter();
                    expected.printStackTrace(new java.io.PrintWriter(trace));
                    check(!trace.toString().contains("PRIVATE_PROVIDER_CONTENT")
                                    && !trace.toString().contains(WINDOWS_PATH),
                            "validation diagnostics never expose model content or local paths");
                }
                check(calls.get() == 1, "validation failure does not automatically retry");
            }
            for (String malformed : List.of("not JSON " + privateText, Json.write(List.of(privateText)))) {
                AiReviewService service = new AiReviewService(SETTINGS, ignored -> malformed);
                try {
                    service.generate(request);
                    throw new AssertionError("Malformed report accepted");
                } catch (IOException expected) {
                    check(expected.getMessage().equals("The AI response was not a valid evidence-linked report. No grades were changed."),
                            "unexpected parsing failures retain a safe generic message");
                    java.io.StringWriter trace = new java.io.StringWriter();
                    expected.printStackTrace(new java.io.PrintWriter(trace));
                    check(!trace.toString().contains("PRIVATE_PROVIDER_CONTENT")
                                    && !trace.toString().contains(WINDOWS_PATH),
                            "generic parsing errors do not expose malformed content through their cause");
                }
            }
            check(hashes(fixture.root).equals(originalFiles),
                    "validation failures preserve grades and do not save rejected reports");
        }
    }

    private static String reportFields(Object nextStep, Object evidenceIds) {
        return Json.write(Map.of("findings", List.of(Map.of("next_step", nextStep, "evidence_ids", evidenceIds))));
    }

    private static List<?> schemaEvidenceIds(AiRequest request) {
        Map<String, Object> properties = Json.object(AiReport.schema(request).get("properties"));
        Map<String, Object> findings = Json.object(properties.get("findings"));
        Map<String, Object> fields = Json.object(Json.object(findings.get("items")).get("properties"));
        return Json.array(Json.object(Json.object(fields.get("evidence_ids")).get("items")).get("enum"));
    }

    private static void separateReportPersistence() throws Exception {
        try (Fixture fixture = new Fixture(2, 2)) {
            AiReviewService service = new AiReviewService(SETTINGS, AiReviewTest::response);
            AiRequest request = service.preview(fixture.saved, AiTask.STUDENT_FEEDBACK, FIRST, "Q1", "Review boundary cases");
            AiReport report = service.generate(request);
            Map<String, String> originalFiles = hashes(fixture.saved);
            Path first = service.save(fixture.saved, request, report);
            check(Files.isRegularFile(first) && first.getFileName().toString().equals("report.txt"), "separate readable report saved");
            check(first.startsWith(fixture.saved.getParent().resolve(".ai-reviews")) && !first.startsWith(fixture.saved),
                    "AI files live outside immutable grade bundle");
            String firstText = service.loadReport(first);
            check(AiReviewService.loadReportData(first).equals(report),
                    "structured loading preserves every validated current report field");
            check(ui.javelit.AiReportView.historyLabel(first).equals(ui.javelit.AiReportView.label(report)),
                    "history label uses validated report metadata");
            check(firstText.contains("Review the supplied test case.") && firstText.contains(firstId(request)),
                    "saved report retains checks and citations");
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
            AiRequest other = service.preview(fixture.saved, AiTask.CLASS_REVIEW, "", "Different review");
            rejects(() -> service.save(fixture.saved, other, report), "report cannot be attached to another request");
            check(hashes(fixture.saved).equals(originalFiles), "mismatched report does not alter grading artifacts");
            for (String name : List.of("report.txt", "request.json", "response.json")) {
                Path artifact = second.getParent().resolve(name);
                byte[] bytes = Files.readAllBytes(artifact);
                Files.writeString(artifact, "Modified " + name, StandardCharsets.UTF_8);
                rejects(() -> service.loadReport(second), "modified artifact fails integrity validation");
                rejects(() -> AiReviewService.loadReportData(second), "structured loading rejects modified artifacts");
                Files.write(artifact, bytes);
                Files.delete(artifact);
                rejects(() -> service.loadReport(second), "missing artifact fails integrity validation");
                rejects(() -> AiReviewService.loadReportData(second), "structured loading rejects missing artifacts");
                Files.write(artifact, bytes);
            }
            Path metadataFile = second.getParent().resolve("review.properties");
            byte[] metadataBytes = Files.readAllBytes(metadataFile);
            Files.delete(metadataFile);
            rejects(() -> service.loadReport(second), "missing provenance metadata rejected");
            Files.writeString(metadataFile, "version=1\nmodel=\\uZZZZ\n", StandardCharsets.UTF_8);
            try {
                AiReviewService.loadReportData(second);
                throw new AssertionError("malformed properties must not open");
            } catch (IOException expected) {
                check(expected.getMessage().equals("AI report metadata is malformed."),
                        "malformed metadata is a report IO error, not an uncaught UI argument error");
            }
            check(ui.javelit.AiReportView.historyLabel(second).startsWith("Unreadable report"),
                    "malformed metadata remains selectable as unreadable history");
            Files.write(metadataFile, metadataBytes);
            Properties alteredMetadata = new Properties();
            try (var reader = Files.newBufferedReader(metadataFile, StandardCharsets.UTF_8)) { alteredMetadata.load(reader); }
            alteredMetadata.setProperty("input.sha256", "0".repeat(64));
            try (var writer = Files.newBufferedWriter(metadataFile, StandardCharsets.UTF_8)) {
                alteredMetadata.store(writer, "Fixture metadata tampering");
            }
            rejects(() -> service.loadReport(second), "changed request provenance cannot pass artifact-only integrity checks");
            rejects(() -> AiReviewService.loadReportData(second), "structured loading rejects inconsistent provenance");
            Files.write(metadataFile, metadataBytes);
            check(service.loadReport(second).equals(firstText), "uncorrupted saved report remains readable");
        }
    }

    private static void providerProvenance() throws Exception {
        try (Fixture fixture = new Fixture(1, 1)) {
            AiSettings groq = new AiSettings("openai/gpt-oss-20b", "GROQ_TEST_KEY", 5, 3000, 16000);
            AiReviewService service = new AiReviewService(groq, AiReviewTest::response);
            AiRequest request = service.preview(fixture.saved, AiTask.CLASS_REVIEW, "", "");
            Map<String, String> before = hashes(fixture.saved);
            AiReport report = service.generate(request);
            check(report.provider().equals("Groq") && report.model().equals(groq.model()),
                    "provider and model are supplied locally, not invented by the response");
            Path saved = service.save(fixture.saved, request, report);
            String text = AiReviewService.loadReport(saved);
            check(text.contains("Provider: Groq") && text.contains("Model: openai/gpt-oss-20b"),
                    "saved Groq report reopens with its provenance");
            Path metadataFile = saved.getParent().resolve("review.properties");
            Properties metadata = new Properties();
            try (var reader = Files.newBufferedReader(metadataFile)) { metadata.load(reader); }
            check(metadata.getProperty("provider").equals("Groq"), "provider is retained in metadata");
            metadata.setProperty("provider", "OpenAI");
            try (var writer = Files.newBufferedWriter(metadataFile)) { metadata.store(writer, "test alteration"); }
            rejects(() -> AiReviewService.loadReport(saved), "changed provider cannot pass report consistency checks");

            // Recreate the previous stored format: no provider field or provider line in the text.
            AiRequest oldRequest = legacyRequest(request);
            AiReport legacy = AiReport.parse(response(oldRequest), oldRequest, "older-model");
            Path oldReport = AiReportStore.save(fixture.saved, oldRequest, legacy);
            check(AiReviewService.loadReport(oldReport).equals(legacy.text()), "old reports remain readable");
            check(!Files.readString(oldReport.getParent().resolve("review.properties")).contains("provider="),
                    "legacy fixture really omits provider metadata");
            AiReport oldOpenAi = AiReport.parse(response(oldRequest), oldRequest, "older-model", "OpenAI");
            Path oldOpenAiFile = AiReportStore.save(fixture.saved, oldRequest, oldOpenAi);
            check(AiReviewService.loadReport(oldOpenAiFile).equals(oldOpenAi.text()),
                    "historical OpenAI report remains readable without its old provider implementation");
            check(before.equals(hashes(fixture.saved)), "provider provenance never changes saved grades");
        }
    }

    private static AiRequest legacyRequest(AiRequest current) {
        return requestForVersion(current, AiRequest.LEGACY_PROMPT_VERSION);
    }

    private static AiRequest requestForVersion(AiRequest current, String version) {
        String hash = AiRequest.hash(version, current.task(), current.context(), current.evidenceJson());
        return new AiRequest(current.task(), current.runId(), current.student(), current.context(),
                current.evidenceJson(), hash, current.evidenceIds(), version);
    }

    private static void observedFactsAndPromptVersions() throws Exception {
        try (Fixture fixture = new Fixture(2, 2)) {
            AtomicInteger calls = new AtomicInteger();
            AiReviewService service = new AiReviewService(SETTINGS, request -> {
                calls.incrementAndGet();
                return response(request);
            });
            AiRequest request = service.preview(fixture.saved, AiTask.CLASS_REVIEW, "", "");
            AiReport report = service.generate(request);
            check(report.promptVersion().equals(AiRequest.PROMPT_VERSION), "new reports identify the revised prompt");
            check(report.observedFacts().equals(AiFacts.summary(request)) && !report.observedFacts().isBlank(),
                    "observed facts are calculated from the preview, never supplied by the model");
            check(report.text().indexOf("Observed results — calculated locally")
                            < report.text().indexOf("Review the supplied test case."),
                    "the same frontend/download text puts observed results before AI checks");
            Path saved = service.save(fixture.saved, request, report);
            check(AiReviewService.loadReport(saved).equals(report.text()), "facts survive saving and reopening");
            AiReport forged = new AiReport(report.task(), report.runId(), report.student(), report.model(),
                    report.provider(), report.generatedAt(), report.inputHash(), report.summary(),
                    report.findings(), report.limitations(), report.promptVersion(), "Invented local facts");
            rejects(() -> service.save(fixture.saved, request, forged), "programmatic reports cannot replace calculated facts");

            AiRequest oldRequest = legacyRequest(request);
            check(!oldRequest.inputHash().equals(request.inputHash()), "prompt change invalidates old input approval");
            int before = calls.get();
            rejects(() -> service.generate(oldRequest), "old requests cannot generate with the new instructions");
            check(calls.get() == before, "stale prompt rejected before provider call");
            AiReport oldReport = AiReport.parse(response(oldRequest), oldRequest, "old-model", "Groq");
            check(oldReport.observedFacts().isEmpty() && !oldReport.text().contains("Observed results — calculated locally"),
                    "old reports retain their original format without inserting new facts retrospectively");
            Path oldFile = AiReportStore.save(fixture.saved, oldRequest, oldReport);
            check(AiReviewService.loadReport(oldFile).equals(oldReport.text()), "v1 Groq report remains readable");
            check(AiReviewService.loadReportData(oldFile).equals(oldReport),
                    "structured loading retains all v1 fields without adding Java observations");
            Properties metadata = new Properties();
            Path metadataFile = oldFile.getParent().resolve("review.properties");
            try (var reader = Files.newBufferedReader(metadataFile)) { metadata.load(reader); }
            metadata.setProperty("prompt.version", AiRequest.PROMPT_VERSION);
            try (var writer = Files.newBufferedWriter(metadataFile)) { metadata.store(writer, "test alteration"); }
            rejects(() -> AiReviewService.loadReport(oldFile), "old report cannot silently acquire a newer prompt version");
        }
    }

    // AI-assisted with Codex: the model can suggest checks, but it cannot supply the observations around them.
    private static void javaOwnsReportObservations() throws Exception {
        try (Fixture fixture = new Fixture(2, 2)) {
            AiReviewService service = new AiReviewService(SETTINGS, AiReviewTest::response);
            AiRequest request = service.preview(fixture.saved, AiTask.CLASS_REVIEW, "", "");
            Map<String, Object> test = Json.array(Json.object(Json.read(request.evidenceJson())).get("records"))
                    .stream().map(Json::object).filter(row -> "test_summary".equals(row.get("kind")))
                    .findFirst().orElseThrow();
            String id = Json.string(test.get("id"));
            String step = "Re-run the supplied test and compare its expected and actual output.";
            AiReport report = AiReport.parse(response(id, step), request, "fake-model", "Groq");
            AiReport alternative = AiReport.parse(response(id, "Trace the same test with the student."),
                    request, "fake-model", "Groq");
            AiReport.Finding finding = report.findings().get(0);
            check(finding.explanation().contains("[" + id + "] Q1a test 1: 0 passed, 2 failed, 0 not run, 0 exceptions (2 observations)."),
                    "each check includes the exact Java outcome counts for its cited test");
            check(!finding.explanation().contains("students; mean"), "a check does not borrow observations from uncited totals");
            check(finding.explanation().equals(alternative.findings().get(0).explanation())
                            && report.summary().equals(alternative.summary())
                            && report.observedFacts().equals(alternative.observedFacts()),
                    "changing AI advice cannot change the summary or recorded observations");
            check(report.text().contains(step) && !report.data().containsKey("limitations"),
                    "useful AI checks remain visible without AI-written limitations");
            check(report.data().keySet().equals(java.util.Set.of("findings"))
                            && Json.object(Json.array(report.data().get("findings")).get(0)).keySet()
                            .equals(java.util.Set.of("next_step", "evidence_ids")),
                    "only checks and references are stored as the provider response");

            for (String field : List.of("summary", "limitations")) {
                Map<String, Object> injected = new LinkedHashMap<>(report.data());
                injected.put(field, field.equals("summary") ? "Every student failed." : List.of("No tests ran."));
                rejects(() -> AiReport.parse(Json.write(injected), request, "fake-model"),
                        "AI cannot reintroduce a contradictory " + field);
            }
            for (String field : List.of("title", "explanation", "priority")) {
                Map<String, Object> injected = new LinkedHashMap<>(Json.object(Json.array(report.data().get("findings")).get(0)));
                injected.put(field, "Every student failed.");
                rejects(() -> AiReport.parse(Json.write(Map.of("findings", List.of(injected))), request, "fake-model"),
                        "AI cannot supply the Java-owned finding " + field);
            }

            Map<String, String> gradesBefore = hashes(fixture.saved);
            Path saved = service.save(fixture.saved, request, report);
            check(AiReviewService.loadReport(saved).equals(report.text()), "selected Java observations survive persistence");
            for (AiReport forged : List.of(
                    content(report, "All students failed.", report.findings(), report.limitations(), report.observedFacts()),
                    content(report, report.summary(), report.findings(), List.of("Invented limitation"), report.observedFacts()),
                    content(report, report.summary(), report.findings(), report.limitations(), "Invented observed facts"))) {
                rejects(() -> service.save(fixture.saved, request, forged), "save rejects altered Java-owned report content");
            }
            for (AiReport.Finding forged : List.of(
                    new AiReport.Finding("Invented title", finding.explanation(), finding.nextStep(), finding.priority(), finding.evidenceIds()),
                    new AiReport.Finding(finding.title(), "All students passed.", finding.nextStep(), finding.priority(), finding.evidenceIds()),
                    new AiReport.Finding(finding.title(), finding.explanation(), finding.nextStep(), "high", finding.evidenceIds()))) {
                AiReport changed = content(report, report.summary(), List.of(forged), report.limitations(), report.observedFacts());
                rejects(() -> service.save(fixture.saved, request, changed), "save rejects altered Java-owned finding content");
            }
            check(hashes(fixture.saved).equals(gradesBefore), "facts-boundary validation cannot change grades");
        }
    }

    private static AiReport content(AiReport original, String summary, List<AiReport.Finding> findings,
                                    List<String> limitations, String observedFacts) {
        return new AiReport(original.task(), original.runId(), original.student(), original.model(), original.provider(),
                original.generatedAt(), original.inputHash(), summary, findings, limitations, original.promptVersion(), observedFacts,
                original.ratings(), original.question());
    }

    private static void feedbackFocus() throws Exception {
        try (Fixture fixture = new Fixture(1, 1)) {
            Path run = saveFocusRun(fixture.root, false);
            Map<String, String> gradesBefore = hashes(run);
            AiReviewService service = new AiReviewService(SETTINGS, AiReviewTest::response);
            // Mixed-question suggestions belong to class review; student isolation has its own suite.
            for (AiTask task : List.of(AiTask.CLASS_REVIEW)) {
                AiRequest request = service.preview(run, task, task == AiTask.STUDENT_FEEDBACK ? FIRST : "", "");
                String partKind = task == AiTask.STUDENT_FEEDBACK ? "part_result" : "part_summary";
                String totals = evidenceId(request, task == AiTask.STUDENT_FEEDBACK ? "student_totals" : "class_totals", null);
                String passed = evidenceId(request, partKind, "Q1a");
                String failed = evidenceId(request, partKind, "Q2b");
                String missing = evidenceId(request, partKind, "Q3");
                String info = evidenceId(request, "diagnostic_count", null);
                String response = Json.write(Map.of("findings", List.of(
                        checkData("Check the rubric again for full marks.", totals, passed),
                        checkData("Compare Q2b's output with the supplied expected student and GPA.", failed),
                        checkData("Correct the already reported header warning.", info),
                        checkData("Locate the required Q3 source before running its tester.", missing))));
                AiReport report = AiReport.parse(withUnassessedRatings(request, response), request, "fake-model", "Groq");
                check(report.findings().size() == 2
                                && report.findings().get(0).evidenceIds().equals(List.of(failed))
                                && report.findings().get(1).evidenceIds().equals(List.of(missing)),
                        task + " retains failed and missing parts without generic full-mark or INFO-only advice");
                check(report.observedFacts().contains("Q1a") && report.observedFacts().contains("FULL_MARKS")
                                && report.observedFacts().contains("INFO:MISSING_HEADER"),
                        "filtering advice does not hide successful results or recorded diagnostics");
                Path saved = service.save(run, request, report);
                check(AiReviewService.loadReport(saved).equals(report.text())
                                && AiReviewService.loadReportData(saved).equals(report),
                        "focused advice survives saving and reopening for " + task);
                rejects(() -> AiReport.parse(Json.write(Map.of("findings", List.of(
                        checkData("", passed)))), request, "fake-model"),
                        "malformed text in a pass-only finding is validated before filtering");
                rejects(() -> AiReport.parse(Json.write(Map.of("findings", List.of(
                        checkData("Check the successful part.", passed, "E9999")))), request, "fake-model"),
                        "unknown references cannot hide in a finding that would be filtered");
            }
            check(hashes(run).equals(gradesBefore), "focused reports leave every saved grading file unchanged");

            Path passingRun = saveFocusRun(fixture.root, true);
            AiRequest passing = service.preview(passingRun, AiTask.STUDENT_FEEDBACK, FIRST, "Q1", "");
            String passed = evidenceId(passing, "part_result", "Q1a");
            String generic = response(passed, "Check the rubric again for full marks.");
            AiReport empty = AiReport.parse(withUnassessedRatings(passing, generic), passing, "fake-model", "Groq");
            check(empty.findings().isEmpty() && empty.summary().contains("No supported changes suggested")
                            && empty.summary().contains("not a guarantee") && empty.observedFacts().contains("FULL_MARKS"),
                    "all-passing feedback does not manufacture problems or claim proven correctness");
            Path savedEmpty = service.save(passingRun, passing, empty);
            check(AiReviewService.loadReport(savedEmpty).equals(empty.text()), "an empty focused report can be reopened");

            rejects(() -> service.preview(passingRun, AiTask.TEST_IDEAS, "", ""), "new test-idea previews are disabled");
            AiRequest ideas = requestForVersion(AiEvidence.build(fixture.store.load(passingRun),
                    fixture.store.loadDiagnostics(passingRun), AiTask.TEST_IDEAS, "", "Preserve the specified return type.",
                    SETTINGS.maxInputCharacters()), "grading-assistant-v6");
            String successfulPart = evidenceId(ideas, "part_summary", "Q1a");
            check(AiReport.parse(response(successfulPart, "Add an empty-input test using the specified return type."),
                            ideas, "fake-model").findings().size() == 1,
                    "historical test ideas retain their original successful-case advice");
            AiReport oldIdeas = AiReport.parse(response(successfulPart, "Keep the historical idea."), ideas, "fake-model");
            Path oldIdeasFile = AiReportStore.save(passingRun, ideas, oldIdeas);
            check(AiReviewService.loadReport(oldIdeasFile).equals(oldIdeas.text()), "saved test ideas still reopen unchanged");
            rejects(() -> service.generate(ideas), "old test ideas cannot trigger another provider request");

            AiRequest previous = requestForVersion(passing, "grading-assistant-v5");
            AiReport historical = AiReport.parse(generic, previous, "fake-model", "Groq");
            check(historical.findings().size() == 1 && historical.text().contains("Check the rubric again"),
                    "historical v5 advice is preserved rather than filtered by newer rules");
            Path oldFile = AiReportStore.save(passingRun, previous, historical);
            check(AiReviewService.loadReport(oldFile).equals(historical.text()),
                    "v5 report reopens with its original advice and text");
            AtomicInteger calls = new AtomicInteger();
            AiReviewService guarded = new AiReviewService(SETTINGS, request -> {
                calls.incrementAndGet(); return generic;
            });
            check(!service.previewHash(passing).equals(service.previewHash(previous)), "v5 approval cannot authorize current feedback");
            rejects(() -> guarded.generate(previous), "v5 previews cannot request current generation");
            check(calls.get() == 0, "stale v5 requests fail before contacting the provider");
        }
    }

    private static Map<String, Object> checkData(String step, String... ids) {
        return Map.of("next_step", step, "evidence_ids", List.of(ids));
    }

    private static String evidenceId(AiRequest request, String kind, String part) {
        return Json.array(Json.object(Json.read(request.evidenceJson())).get("records")).stream().map(Json::object)
                .filter(row -> kind.equals(row.get("kind")) && (part == null || part.equals(row.get("part"))))
                .map(row -> Json.string(row.get("id"))).findFirst().orElseThrow();
    }

    private static Path saveFocusRun(Path root, boolean passingOnly) throws Exception {
        PartResult full = new PartResult("Q1a", "Q1", "Q1aTester", 1, 1, GradeStatus.FULL_MARKS,
                List.of(new TestCaseResult(1, "Known successful input", "ok", "ok", TestOutcome.PASSED, "")), List.of(), "");
        PartResult partial = new PartResult("Q2b", "Q2", "Q2bTester", 2, 1, GradeStatus.PARTIAL,
                List.of(new TestCaseResult(1, "First student", "A,4.0", "A,4.0", TestOutcome.PASSED, ""),
                        new TestCaseResult(2, "Top student", "B,4.1", "A,4.0", TestOutcome.FAILED, "")), List.of(), "");
        PartResult missing = new PartResult("Q3", "Q3", "Q3Tester", 1, 0, GradeStatus.MISSING,
                List.of(new TestCaseResult(1, "Sort shapes", "", "", TestOutcome.NOT_RUN, "Source missing")), List.of(), "");
        List<QuestionResult> questions = new ArrayList<>();
        questions.add(new QuestionResult("Q1", 1, List.of(full)));
        if (!passingOnly) {
            questions.add(new QuestionResult("Q2", 1, List.of(partial)));
            questions.add(new QuestionResult("Q3", 1, List.of(missing)));
        }
        String runId = passingOnly ? "20261030-000002" : "20261030-000001";
        GradingRun run = new GradingRun(runId, LocalDateTime.of(2026, 10, 30, 0, 0), "focus fixture",
                List.of(new StudentResult(FIRST, "", questions, 0, List.of(), List.of())));
        RunDiagnostics diagnostics = new RunDiagnostics("focus-attempt", runId, RunDiagnostics.Outcome.COMPLETED,
                RunDiagnostics.Coverage.COMPLETE, Instant.EPOCH, Instant.EPOCH.plusSeconds(1), "focus fixture",
                List.of(DiagnosticEntry.builder("ARRANGEMENT", "MISSING_HEADER", DiagnosticEntry.Severity.INFO)
                        .student(FIRST).build()));
        return new ResultStore(root.resolve("focus-results")).save(run, null, diagnostics);
    }

    private static void previousPromptCompatibility() throws Exception {
        try (Fixture fixture = new Fixture(2, 2)) {
            AtomicInteger calls = new AtomicInteger();
            AiReviewService service = new AiReviewService(SETTINGS, request -> {
                calls.incrementAndGet();
                return response(request);
            });
            AiRequest current = service.preview(fixture.saved, AiTask.CLASS_REVIEW, "", "");
            Map<String, String> originalGrades = hashes(fixture.saved);
            for (String version : List.of("grading-assistant-v2", "grading-assistant-v3", "grading-assistant-v4")) {
                AiRequest previous = requestForVersion(current, version);
                check(current.payload().equals(previous.payload()), "prompt revision does not change the supplied task evidence");
                check(!current.inputHash().equals(previous.inputHash())
                                && !service.previewHash(current).equals(service.previewHash(previous)),
                        version + " approval cannot authorize the revised instructions for identical evidence");
                rejects(() -> service.generate(previous), version + " preview cannot generate with current instructions");
                check(calls.get() == 0, version + " preview is rejected before any provider call");

                // Recreate historical reports whose text already included calculated facts.
                AiReport oldReport = AiReport.parse(response(previous), previous, "qwen/qwen3.8-27b", "Groq");
                check(oldReport.promptVersion().equals(version)
                                && oldReport.observedFacts().equals(AiFacts.summary(previous))
                                && !oldReport.observedFacts().isBlank(),
                        version + " report retains its original version and calculated facts");
                check(oldReport.summary().equals("Fixture summary")
                                && oldReport.findings().get(0).explanation().equals("The referenced test supports further review.")
                                && oldReport.text().contains("AI interpretation and suggested next steps"),
                        version + " report preserves the historical AI prose and headings");
                String oldText = oldReport.text();
                Path oldFile = AiReportStore.save(fixture.saved, previous, oldReport);
                check(Files.readString(oldFile).equals(oldText)
                                && AiReviewService.loadReport(oldFile).equals(oldText),
                        version + " report saves and reopens with exactly its original text");
                check(AiReviewService.loadReportData(oldFile).equals(oldReport),
                        version + " structured loading preserves original interpretations and calculated facts");
            }
            rejects(() -> requestForVersion(current, "grading-assistant-v999"), "unknown prompt version is rejected");
            check(service.generate(current).promptVersion().equals(AiRequest.PROMPT_VERSION)
                            && calls.get() == 1, "fresh preview still generates once with the current instructions");
            check(hashes(fixture.saved).equals(originalGrades), "prompt migration leaves every saved grading file unchanged");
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
                for (AiTask task : AiTask.available()) {
                    AiRequest request = service.preview(fixture.saved, task,
                            task == AiTask.STUDENT_FEEDBACK ? "student" : "", task == AiTask.STUDENT_FEEDBACK ? "Q1" : "", context);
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
                    check(service.preview(fixture.saved, task, request.student(), request.question(), context).equals(request),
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
            check(calls.get() == 4, "each requested report invokes only its fake provider once");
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
                String prefix = "{\"findings\":[{\"evidence_ids\":[\"" + firstId(request) + "\"],\"next_step\":\"";
                String escapedResponse = prefix + '\\' + "u" + hex + "\"}]}";
                String literalResponse = prefix + loneSurrogate + "\"}]}";
                for (String invalidResponse : List.of(escapedResponse, literalResponse)) {
                    AiReviewService invalidProvider = new AiReviewService(SETTINGS, ignored -> invalidResponse);
                    rejects(() -> invalidProvider.generate(request), "lone surrogate provider text is rejected before persistence");
                }
                rejects(() -> Json.write(loneSurrogate), "JSON writer rejects a lone surrogate rather than replacing it");
            }
            String emoji = new String(Character.toChars(0x1f600));
            AiReviewService emojiProvider = new AiReviewService(SETTINGS,
                    value -> response(firstId(value), "A valid Unicode check " + emoji));
            AiReport report = emojiProvider.generate(request);
            check(report.findings().get(0).nextStep().equals("A valid Unicode check " + emoji),
                    "valid surrogate pair survives response parsing");
            Path saved = emojiProvider.save(fixture.saved, request, report);
            String reopened = AiReviewService.loadReport(saved);
            check(reopened.equals(report.text()) && reopened.contains(emoji), "emoji report saves and reopens with exact text");
            Map<String, Object> response = Json.object(Json.read(Files.readString(saved.getParent().resolve("response.json"))));
            check(Json.object(Json.array(response.get("findings")).get(0)).get("next_step").equals(report.findings().get(0).nextStep()),
                    "saved structured response preserves the emoji");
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
            AiRequest request = service.preview(fixture.saved, AiTask.STUDENT_FEEDBACK, FIRST, "Q1", "");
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

    private static String response(AiRequest request) {
        return AiReport.usesJavaObservations(request.promptVersion())
                ? withUnassessedRatings(request, response(firstId(request), "Review the supplied test case."))
                : legacyResponse(firstId(request));
    }

    private static String withUnassessedRatings(AiRequest request, String response) {
        if (!AiReport.usesRatings(request.promptVersion()) || request.task() != AiTask.STUDENT_FEEDBACK) {
            return response;
        }
        Map<String, Object> data = Json.object(Json.read(response));
        Map<String, Object> unassessed = Map.of("score", 0, "reason", "No student code was supplied.", "evidence_ids", List.of());
        data.put("ratings", Map.of("code_quality", unassessed, "problem_solving", unassessed, "java_usage", unassessed));
        return Json.write(data);
    }
    private static String firstId(AiRequest request) {
        // Fake useful advice must cite a problem, rather than the totals record.
        return AiFacts.reviewEvidenceIds(request).stream().sorted().findFirst()
                .orElseGet(() -> request.evidenceIds().stream().sorted().findFirst().orElseThrow());
    }
    private static String response(String evidence, String nextStep) {
        return Json.write(Map.of("findings", List.of(Map.of("next_step", nextStep, "evidence_ids", List.of(evidence)))));
    }
    private static String legacyResponse(String evidence) {
        return Json.write(Map.of("summary", "Fixture summary", "findings", List.of(Map.of(
                "title", "Check a boundary", "explanation", "The referenced test supports further review.",
                "next_step", "Try an empty input.", "priority", "medium", "evidence_ids", List.of(evidence))),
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

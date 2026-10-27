package marking;

import java.util.*;
import csv.CsvCodec;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.concurrent.*;
import report.diagnostics.*;
import report.scoresheet.*;

/** AI-assisted with Codex: diagnostics must publish with the right grades or remain outside completed history. */
public final class ResultStoreDiagnosticsTest {
    private static final String RUN_ID = "20261014-120000";
    private static final Instant START = Instant.parse("2026-10-14T04:00:00Z");
    private static int checks;

    private ResultStoreDiagnosticsTest() { }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("result-store-diagnostics-");
        try {
            List<String> artifacts = roundTrip(root.resolve("round-trip"));
            failingWrites(root.resolve("failures"), artifacts);
            incompleteBundles(root.resolve("incomplete"), artifacts);
            referenceValidation(root.resolve("references"));
            legacyAbsence(root.resolve("legacy"));
            concurrentAllocation(root.resolve("threads"));
            postPublicationWarnings(root.resolve("post-publication"));
            System.out.println("ResultStoreDiagnosticsTest: " + checks + " checks passed.");
        } finally { delete(root); }
    }

    /** The committed directory is authoritative even when resource release or its warning callback fails. */
    private static void postPublicationWarnings(Path root) throws Exception {
        IOException warning = new IOException("fixture publication lock release failure");
        ResultStore writer = warningStore(root.resolve("observed"), warning);
        List<IOException> delivered = new ArrayList<>();
        GradingRun original = run("fixture");
        RunDiagnostics originalDiagnostics = diagnostics("fixture");
        Path saved = writer.save(original, null, originalDiagnostics, delivered::add);
        check(delivered.equals(List.of(warning)), "actual post-publication failure delivered exactly once");
        check(writer.listRuns().equals(List.of(saved)), "warning does not hide a committed run");
        check(writer.load(saved).equals(original), "committed grades remain unchanged after warning");
        check(writer.loadDiagnostics(saved).equals(originalDiagnostics), "frozen published diagnostics are not rewritten");
        try (var files = Files.list(writer.root())) {
            check(files.noneMatch(p -> p.getFileName().toString().startsWith(".pending-")), "committed warning leaves no pending stage");
        }

        PrintStream previousError = System.err;
        ByteArrayOutputStream errorText = new ByteArrayOutputStream();
        try (PrintStream capture = new PrintStream(errorText, true, StandardCharsets.UTF_8)) {
            System.setErr(capture);
            ResultStore legacy = warningStore(root.resolve("legacy"), new IOException("legacy release fixture"));
            Path legacySaved = legacy.save(original);
            check(legacy.load(legacySaved).equals(original), "legacy overload also returns committed grades");
            check(errorText.toString(StandardCharsets.UTF_8).contains("legacy release fixture"), "legacy caller receives a visible warning");
            for (Throwable callbackFailure : List.of(new IllegalStateException("sink runtime fixture"), new AssertionError("sink error fixture"))) {
                errorText.reset();
                IOException releaseFailure = new IOException("original resource failure");
                ResultStore brokenSink = warningStore(root.resolve(callbackFailure instanceof Error ? "error-sink" : "runtime-sink"), releaseFailure);
                Path retained = brokenSink.save(original, null, originalDiagnostics, value -> {
                    if (callbackFailure instanceof Error error) { throw error; }
                    throw (RuntimeException) callbackFailure;
                });
                check(brokenSink.load(retained).equals(original), "warning callback failure cannot turn committed grades into failure");
                check(Arrays.asList(releaseFailure.getSuppressed()).contains(callbackFailure), "warning callback failure remains attached to original warning");
                String printed = errorText.toString(StandardCharsets.UTF_8);
                check(printed.contains("original resource failure") && printed.contains(callbackFailure.getMessage()),
                        "stderr fallback reports both failures");
            }
        } finally { System.setErr(previousError); }

        IOException primary = new IOException("before-commit fixture");
        ResultStore failed = new ResultStore(root.resolve("before-commit"), file -> { throw primary; });
        List<IOException> falseWarnings = new ArrayList<>();
        try {
            failed.save(original, null, originalDiagnostics, falseWarnings::add);
            throw new AssertionError("pre-publication failure returned success");
        } catch (IOException actual) { check(actual == primary, "pre-publication primary failure still propagates"); }
        check(falseWarnings.isEmpty() && failed.listRuns().isEmpty(), "pre-publication failure is not downgraded to a warning");
    }

    private static ResultStore warningStore(Path root, IOException warning) {
        return new ResultStore(root, new ResultStore.SaveObserver() {
            @Override public void fileWritten(Path file) { }
            @Override public void afterPublication(Path folder) throws IOException { throw warning; }
        });
    }

    private static GradingRun run(String username) {
        PartResult part = new PartResult("Q1a", "Q1", "Q1aTester", 20, 17.123456, GradeStatus.PARTIAL,
                List.of(new TestCaseResult(1, "fixture", "yes", "no", TestOutcome.FAILED, "detail")),
                List.of("remark"), "original combined output\n");
        StudentResult student = new StudentResult(username, "G1", List.of(new QuestionResult("Q1", 1, List.of(part))),
                0.0031, List.of("fixture penalty"), List.of("fixture review"));
        return new GradingRun(RUN_ID, LocalDateTime.of(2026, 10, 14, 12, 0), "fixture-source", List.of(student));
    }

    private static RunDiagnostics diagnostics(String username) {
        return report(List.of(
                DiagnosticEntry.message("PREPARING", "INPUT_WARNING", DiagnosticEntry.Severity.WARNING,
                        "Batch warning with comma, quote \" and newline\nsecond line"),
                DiagnosticEntry.builder("ARRANGING", "EXTRA_QUESTION", DiagnosticEntry.Severity.WARNING)
                        .student(username).question("Q-extra").source("archive.zip").autoFixed(false)
                        .detail("Structural subjects need not belong to the marking scheme").build(),
                DiagnosticEntry.builder("COMPILATION", "COMPILED", DiagnosticEntry.Severity.INFO)
                        .student(username).question("Q1").part("Q1a").tester("Q1aTester")
                        .exitCode(0).durationMillis(15).evidence("compiler", "compiler warning\n").build(),
                DiagnosticEntry.builder("EXECUTION", "TIMEOUT", DiagnosticEntry.Severity.ERROR)
                        .student(username).question("Q1").part("Q1a").tester("Q1aTester")
                        .executionStatus("TIMEOUT").exitCode(-1).durationMillis(1000).outputTruncated(true)
                        .evidence("stdout", "=formula-looking text\nTest 1: fixture\nPassed\n")
                        .evidence("stderr", "partial stderr\n").build(),
                DiagnosticEntry.builder("GRADING", "REVIEW", DiagnosticEntry.Severity.WARNING)
                        .student(username).detail("Existing scoring decision preserved").build()));
    }

    private static RunDiagnostics report(List<DiagnosticEntry> entries) {
        return new RunDiagnostics("attempt-fixture", RUN_ID, RunDiagnostics.Outcome.COMPLETED,
                RunDiagnostics.Coverage.COMPLETE, START, START.plusSeconds(3), "fixture-source", entries);
    }

    // AI-assisted with Codex: observer checkpoints expose staging, including after diagnostic completion metadata.
    private static List<String> roundTrip(Path root) throws Exception {
        Files.createDirectories(root);
        ResultStore reader = new ResultStore(root);
        List<String> artifacts = new ArrayList<>();
        List<String> writes = new ArrayList<>();
        ResultStore store = new ResultStore(root, file -> {
            Path stage = stageOf(file);
            String relative = relative(stage, file);
            writes.add(relative);
            if (isDiagnosticArtifact(relative)) {
                artifacts.add(relative);
                check(reader.listRuns().isEmpty() && reader.latestRun().isEmpty(), "diagnostic writes remain private");
                rejects(() -> reader.loadDiagnostics(stage), "unpublished");
            }
        });
        Path arrangement = Files.writeString(root.resolve("input-report.csv"), "student,type,detail,auto_fixed\n", StandardCharsets.UTF_8);
        byte[] sourceBytes = Files.readAllBytes(arrangement);
        GradingRun original = run("fixture");
        RunDiagnostics originalReport = diagnostics("fixture");
        Path saved = store.save(original, arrangement, originalReport);
        check(reader.load(saved).equals(original), "grade model, marks and raw output unchanged");
        check(reader.loadDiagnostics(saved).equals(originalReport), "all diagnostics and separate evidence round trip");
        check(reader.resolveRun(RUN_ID).equals(saved), "diagnostic run resolves by saved id");
        check(Arrays.equals(sourceBytes, Files.readAllBytes(arrangement)), "original arrangement report preserved");
        check(Arrays.equals(sourceBytes, Files.readAllBytes(saved.resolve("arrangement-report.csv"))), "arrangement copied into bundle");
        Properties meta = metadata(saved);
        check(meta.getProperty("storage.version").equals("7"), "diagnostic runs declare the metadata-based format");
        check(meta.getProperty("diagnostics.schema").equals(DiagnosticsIO.SCHEMA_VERSION), "diagnostic schema declared");
        check(artifacts.containsAll(List.of(DiagnosticsIO.TEXT_FILE, DiagnosticsIO.METADATA_FILE))
                && artifacts.size() > 2, "all diagnostic files and evidence observed");
        check(!Files.exists(saved.resolve(DiagnosticsIO.CSV_FILE)), "new diagnostic runs do not generate diagnostics.csv");
        check(writes.get(writes.size() - 1).equals("run.properties"), "saved-run completion metadata written last");
        check(reader.listRuns().equals(List.of(saved)), "published bundle becomes visible exactly once");

        Path collision = reader.save(original, null, originalReport);
        String actualId = collision.getFileName().toString();
        check(actualId.equals(RUN_ID + "-2"), "same-id collision allocates a new name");
        check(reader.load(collision).runId().equals(actualId), "grades use allocated id");
        check(reader.loadDiagnostics(collision).equals(originalReport.withRunId(actualId)), "diagnostic files use allocated id");
        check(Files.readString(collision.resolve(DiagnosticsIO.TEXT_FILE)).contains(actualId), "human report names actual saved run");
        check(originalReport.runId().equals(RUN_ID), "caller report is not mutated");
        check(reader.loadDiagnostics(saved).equals(originalReport), "collision never changes the previous report");
        ResultStoreIntegrityTest.makeLegacyRun(collision);
        check(reader.load(collision).students().equals(original.students())
                        && reader.loadDiagnostics(collision).equals(originalReport.withRunId(actualId)),
                "older v3 runs retain their marks and diagnostic evidence");

        Path template = root.resolve("course-template.csv");
        String csv = CsvCodec.row(ScoresheetTemplate.HEADER) + "\r\n"
                + CsvCodec.row(List.of("#001", "#fixture", "Example", "Student", "student@example.invalid", "", "20", "#")) + "\r\n";
        Files.writeString(template, csv, StandardCharsets.UTF_8);
        ScoresheetExporter exporter = new ScoresheetExporter();
        var before = exporter.preview(original, ScoresheetTemplate.load(template));
        var after = exporter.preview(reader.load(saved), ScoresheetTemplate.load(template));
        Path firstExport = root.resolve("before.csv");
        Path secondExport = root.resolve("after.csv");
        exporter.write(before, firstExport, List.of(saved), false);
        exporter.write(after, secondExport, List.of(saved), false);
        check(Arrays.equals(Files.readAllBytes(firstExport), Files.readAllBytes(secondExport)), "course export unaffected by diagnostics");
        return List.copyOf(artifacts);
    }

    // AI-assisted with Codex: every new write boundary can fail without creating a discoverable grading candidate.
    private static void failingWrites(Path root, List<String> artifacts) throws IOException {
        for (int i = 0; i < artifacts.size(); i++) {
            String boundary = artifacts.get(i);
            Path target = root.resolve("case-" + i);
            ResultStore reader = new ResultStore(target);
            Path previous = reader.save(run("previous"), null, diagnostics("previous"));
            RunDiagnostics preserved = reader.loadDiagnostics(previous);
            IOException injected = new IOException("injected " + boundary);
            ResultStore writer = new ResultStore(target, file -> {
                if (relative(stageOf(file), file).equals(boundary)) { throw injected; }
            });
            try {
                writer.save(run("next"), null, diagnostics("next"));
                throw new AssertionError("Expected write failure at " + boundary);
            } catch (IOException expected) { check(expected == injected, "primary failure retained at " + boundary); }
            check(reader.listRuns().equals(List.of(previous)), "failed diagnostics do not enter history at " + boundary);
            check(reader.latestRun().orElseThrow().equals(previous), "failed diagnostics cannot become latest at " + boundary);
            check(reader.loadDiagnostics(previous).equals(preserved), "earlier report preserved at " + boundary);
            try (var paths = Files.list(target)) {
                check(paths.noneMatch(p -> p.getFileName().toString().startsWith(".pending-")), "failed stage cleaned at " + boundary);
            }
        }
    }

    private static void incompleteBundles(Path root, List<String> artifacts) throws IOException {
        ResultStore store = new ResultStore(root);
        Path legacy = store.save(run("legacy"));
        List<String> required = new ArrayList<>(artifacts);
        required.add("run.properties");
        for (String file : required) {
            Path saved = store.save(run("fixture"), null, diagnostics("fixture"));
            Files.delete(saved.resolve(file));
            rejects(() -> store.loadDiagnostics(saved), "");
            rejects(() -> store.load(saved), "");
            rejects(() -> store.resolveRun(saved.toString()), "No saved run");
            check(store.listRuns().equals(List.of(legacy)), "missing new artifact does not fall back to legacy: " + file);
        }
        for (String file : List.of(DiagnosticsIO.TEXT_FILE, DiagnosticsIO.METADATA_FILE,
                artifacts.stream().filter(p -> !Set.of(DiagnosticsIO.TEXT_FILE,
                        DiagnosticsIO.METADATA_FILE).contains(p)).findFirst().orElseThrow())) {
            Path saved = store.save(run("fixture"), null, diagnostics("fixture"));
            Files.writeString(saved.resolve(file), "corrupted fixture\n", StandardCharsets.UTF_8);
            rejects(() -> store.loadDiagnostics(saved), "");
            check(store.listRuns().equals(List.of(legacy)), "corrupt diagnostics cannot poison other history: " + file);
        }
        for (String key : List.of("diagnostics.schema", "diagnostics.text", "diagnostics.metadata", "storage.version")) {
            Path saved = store.save(run("fixture"), null, diagnostics("fixture"));
            editMetadata(saved, meta -> meta.setProperty(key, "unsupported"));
            rejects(() -> store.loadDiagnostics(saved), "");
            check(store.listRuns().equals(List.of(legacy)), "unsupported manifest excluded: " + key);
        }
        Path lostVersion = store.save(run("fixture"), null, diagnostics("fixture"));
        editMetadata(lostVersion, meta -> meta.remove("storage.version"));
        rejects(() -> store.loadDiagnostics(lostVersion), "storage metadata");

        // AI-assisted with Codex: each reserved artifact still identifies v3 intent after both manifests are lost.
        for (String remaining : List.of(DiagnosticsIO.TEXT_FILE, DiagnosticsIO.EVIDENCE_DIRECTORY)) {
            Path saved = store.save(run("fixture"), null, diagnostics("fixture"));
            Files.delete(saved.resolve("run.properties"));
            Files.delete(saved.resolve(DiagnosticsIO.METADATA_FILE));
            if (!remaining.equals(DiagnosticsIO.TEXT_FILE)) { Files.delete(saved.resolve(DiagnosticsIO.TEXT_FILE)); }
            if (!remaining.equals(DiagnosticsIO.EVIDENCE_DIRECTORY)) { delete(saved.resolve(DiagnosticsIO.EVIDENCE_DIRECTORY)); }
            rejects(() -> store.loadDiagnostics(saved), "storage metadata");
            rejects(() -> store.load(saved), "storage metadata");
            rejects(() -> store.resolveRun(saved.toString()), "No saved run");
            check(store.listRuns().equals(List.of(legacy)), "remaining " + remaining + " prevents false legacy fallback");
            check(store.latestRun().orElseThrow().equals(legacy), "damaged metadata cannot replace latest legacy run");
        }

        Path pending = root.resolve(".pending-abandoned");
        Path complete = store.save(run("fixture"), null, diagnostics("fixture"));
        Files.move(complete, pending);
        rejects(() -> store.loadDiagnostics(pending), "unpublished");
        rejects(() -> store.resolveRun(pending.toString()), "No saved run");
        check(store.latestRun().orElseThrow().equals(legacy), "latest skips incomplete and pending bundles");
    }

    // AI-assisted with Codex: valid standalone reports can still be invalid references for this particular grade bundle.
    private static void referenceValidation(Path root) throws Exception {
        GradingRun run = run("fixture");
        ResultStore store = new ResultStore(root);
        DiagnosticEntry base = DiagnosticEntry.builder("EXECUTION", "FIXTURE", DiagnosticEntry.Severity.ERROR)
                .student("fixture").question("Q1").part("Q1a").tester("Q1aTester").detail("detail").build();
        List<RunDiagnostics> invalid = List.of(
                report(List.of(base)).withRunId("20261014-130000"),
                report(List.of(base)).withOutcome(RunDiagnostics.Outcome.FAILED, START.plusSeconds(3)),
                report(List.of(base)).withOutcome(RunDiagnostics.Outcome.CANCELLED, START.plusSeconds(3)),
                report(List.of(base.toBuilder().student("absent").build())),
                report(List.of(base.toBuilder().question("Q2").build())),
                report(List.of(base.toBuilder().part("Q1b").build())),
                report(List.of(base.toBuilder().tester("Q1bTester").build())));
        for (RunDiagnostics report : invalid) { rejects(() -> store.save(run, null, report), ""); }
        rejects(() -> store.save(run, null, null), "requires a run report");
        check(!Files.exists(root), "invalid report references fail before writing");

        for (RunDiagnostics bad : invalid) {
            Path saved = store.save(run, null, diagnostics("fixture"));
            RunDiagnostics replacement = bad.runId().equals(RUN_ID)
                    ? bad.withRunId(saved.getFileName().toString()) : bad;
            replaceDiagnostics(saved, replacement);
            rejects(() -> store.loadDiagnostics(saved), "");
            rejects(() -> store.load(saved), "");
            check(store.listRuns().isEmpty(), "cross-model diagnostics cannot masquerade as a complete saved run");
        }
        Path partial = store.save(run, null, diagnostics("fixture").withCoverage(RunDiagnostics.Coverage.PARTIAL));
        check(store.loadDiagnostics(partial).coverage() == RunDiagnostics.Coverage.PARTIAL, "explicit partial coverage remains honest");
    }

    private static void legacyAbsence(Path root) throws IOException {
        ResultStore store = new ResultStore(root);
        Path saved = store.save(run("legacy"));
        ResultStoreIntegrityTest.makeLegacyRun(saved);
        // Older bundles stored scopes in scores.csv, including when metadata was absent.
        List<List<String>> legacyRows = Csv.read(saved.resolve("scores.csv"));
        List<String> legacyLines = new ArrayList<>();
        for (int i = 0; i < legacyRows.size(); i++) {
            List<String> row = new ArrayList<>(legacyRows.get(i));
            row.add(i == 0 ? "section" : run("legacy").students().get(i - 1).section());
            legacyLines.add(Csv.row(row));
        }
        Files.write(saved.resolve("scores.csv"), legacyLines, StandardCharsets.UTF_8);
        editMetadata(saved, meta -> meta.keySet().removeIf(key -> key.toString().startsWith("student.section.")));
        check(metadata(saved).getProperty("storage.version").equals("2"), "legacy fixture retains the v2 format");
        check(Files.isRegularFile(saved.resolve("raw/legacy/Q1a.txt")), "legacy raw output is present without implying v3 diagnostics");
        for (int mode = 0; mode < 3; mode++) {
            if (mode == 1) {
                editMetadata(saved, meta -> { meta.remove("storage.version"); meta.remove("storage.state"); });
            } else if (mode == 2) { Files.delete(saved.resolve("run.properties")); }
            RunDiagnostics unavailable = store.loadDiagnostics(saved);
            check(unavailable.coverage() == RunDiagnostics.Coverage.UNAVAILABLE && unavailable.entries().isEmpty(),
                    "legacy diagnostic absence is explicitly unavailable");
            check(unavailable.attemptId().isEmpty() && unavailable.startedAt() == null && unavailable.finishedAt() == null,
                    "legacy loading never invents an attempt or exact timestamps");
            check(store.load(saved).students().equals(run("legacy").students()), "legacy grades remain readable");
            check(store.listRuns().equals(List.of(saved)), "legacy run remains discoverable");
        }
    }

    private static void concurrentAllocation(Path root) throws Exception {
        int count = 4;
        CountDownLatch ready = new CountDownLatch(count);
        var pool = Executors.newFixedThreadPool(count);
        try {
            List<Future<Path>> saves = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                String username = "thread-" + i;
                saves.add(pool.submit(() -> new ResultStore(root, file -> {
                    if (file.getFileName().toString().equals("scores.csv")) {
                        ready.countDown();
                        try {
                            if (!ready.await(20, TimeUnit.SECONDS)) { throw new IOException("Staging barrier timed out"); }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt(); throw new IOException("Staging barrier interrupted", e);
                        }
                    }
                }).save(run(username), null, diagnostics(username))));
            }
            Set<Path> paths = new HashSet<>();
            ResultStore store = new ResultStore(root);
            for (int i = 0; i < count; i++) {
                Path saved = saves.get(i).get(30, TimeUnit.SECONDS);
                check(paths.add(saved), "simultaneous v3 saves allocate different directories");
                check(store.loadDiagnostics(saved).equals(diagnostics("thread-" + i).withRunId(saved.getFileName().toString())),
                        "simultaneous report uses its allocated id and own evidence");
                check(store.load(saved).students().equals(run("thread-" + i).students()), "concurrent diagnostic/grade association preserved");
            }
            check(store.listRuns().size() == count, "all concurrent v3 runs discoverable");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    private static void replaceDiagnostics(Path saved, RunDiagnostics report) throws IOException {
        for (String file : List.of(DiagnosticsIO.TEXT_FILE, DiagnosticsIO.METADATA_FILE)) {
            Files.delete(saved.resolve(file));
        }
        Path evidence = saved.resolve(DiagnosticsIO.EVIDENCE_DIRECTORY);
        if (Files.exists(evidence)) { delete(evidence); }
        DiagnosticsIO.write(report, saved);
        check(DiagnosticsIO.read(saved).equals(report), "replacement is a valid standalone diagnostic report");
    }

    private static Path stageOf(Path file) {
        Path candidate = file.getParent();
        while (candidate != null && !candidate.getFileName().toString().startsWith(".pending-")) {
            candidate = candidate.getParent();
        }
        if (candidate == null) { throw new AssertionError("Write outside a private stage: " + file); }
        return candidate;
    }

    private static String relative(Path directory, Path file) { return directory.relativize(file).toString().replace('\\', '/'); }

    private static boolean isDiagnosticArtifact(String path) {
        return !Set.of("scores.csv", "run.properties", "arrangement-report.csv").contains(path)
                && !path.startsWith("raw/");
    }

    private static Properties metadata(Path dir) throws IOException {
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(dir.resolve("run.properties"), StandardCharsets.UTF_8)) { properties.load(reader); }
        return properties;
    }

    private static void editMetadata(Path dir, java.util.function.Consumer<Properties> change) throws IOException {
        Properties properties = metadata(dir);
        change.accept(properties);
        try (var writer = Files.newBufferedWriter(dir.resolve("run.properties"), StandardCharsets.UTF_8)) { properties.store(writer, "fixture"); }
    }

    private static void rejects(IoAction action, String message) throws IOException {
        try { action.run(); throw new AssertionError("Expected IOException: " + message); }
        catch (IOException expected) { check(expected.getMessage() != null && expected.getMessage().contains(message), "useful rejection: " + message); }
    }

    private static void check(boolean condition, String description) {
        if (!condition) { throw new AssertionError(description); }
        checks++;
    }

    private static void delete(Path dir) throws IOException {
        try (var files = Files.walk(dir)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) { Files.delete(file); }
        }
    }

    @FunctionalInterface
    private interface IoAction { void run() throws IOException; }
}

package marking;

import java.util.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** AI-assisted with Codex: publication, concurrency and legacy compatibility regressions. */
public final class ResultStorePublicationTest {
    private static final String RUN_ID = "20261013-120000";
    private static final AtomicInteger CHECKS = new AtomicInteger();

    private ResultStorePublicationTest() { }

    public static void main(String[] args) throws Exception {
        if (args.length == 3 && args[0].equals("--child")) {
            childSave(Path.of(args[1]), args[2]);
            return;
        }
        Path root = Files.createTempDirectory("result-store-publication-");
        try {
            completePublication(root.resolve("complete"));
            failedWrites(root.resolve("failures"));
            concurrentThreads(root.resolve("threads"));
            concurrentProcesses(root.resolve("processes"));
            legacyAndIncompleteRuns(root.resolve("legacy"));
            unsafeStorageNames(root.resolve("names"));
            resultsWithoutRawFiles(root.resolve("no-raw"));
            System.out.println("ResultStorePublicationTest: " + CHECKS.get() + " checks passed.");
        } finally {
            delete(root);
        }
    }

    private static GradingRun run(String username) {
        return new GradingRun(RUN_ID, LocalDateTime.of(2026, 10, 13, 12, 0), "fixture-" + username,
                List.of(student(username, "Q1a")));
    }

    private static StudentResult student(String username, String partName) {
        PartResult part = new PartResult(partName, "Q1", "Q1aTester", 20, 17.123456,
                GradeStatus.PARTIAL, List.of(new TestCaseResult(1, "fixture", "yes", "no",
                TestOutcome.FAILED, "details")), List.of("remark"), "raw output for " + username);
        return new StudentResult(username, "G1", List.of(new QuestionResult("Q1", 1, List.of(part))),
                0.0031, List.of("fixture penalty"), List.of("review fixture"));
    }

    // AI-assisted with Codex: all artifacts, including metadata and optional report, precede visibility.
    private static void completePublication(Path root) throws IOException {
        Files.createDirectories(root);
        Path report = root.resolve("input-report.csv");
        byte[] reportBytes = "username,issue\r\nfixture,\"line one\nline two\"\r\n".getBytes(StandardCharsets.UTF_8);
        Files.write(report, reportBytes);
        List<String> writes = new ArrayList<>();
        ResultStore reader = new ResultStore(root);
        ResultStore writer = new ResultStore(root, file -> {
            writes.add(file.getFileName().toString());
            check(reader.listRuns().isEmpty(), "no file-written boundary exposes an unfinished run");
            check(reader.latestRun().isEmpty(), "latest excludes unfinished run");
            if (file.getFileName().toString().equals("run.properties")) {
                Path stage = file.getParent();
                rejects(() -> reader.load(stage), "unpublished");
                rejects(() -> reader.resolveRun(stage.toString()), "No saved run");
            }
        });
        GradingRun original = run("fixture");
        Path saved = writer.save(original, report);
        check(saved.getFileName().toString().equals(RUN_ID), "first save retains requested run id");
        check(reader.listRuns().equals(List.of(saved)), "complete run becomes discoverable");
        check(reader.latestRun().orElseThrow().equals(saved), "latest finds complete run");
        check(reader.resolveRun(RUN_ID).equals(saved), "resolve by id finds complete run");
        check(reader.resolveRun(saved.toString()).equals(saved), "resolve by path finds complete run");
        check(reader.load(saved).equals(original), "complete saved model and raw outputs round trip exactly");
        check(Arrays.equals(reportBytes, Files.readAllBytes(saved.resolve("arrangement-report.csv"))),
                "arrangement report included without rewriting");
        check(Arrays.equals(reportBytes, Files.readAllBytes(report)), "source report preserved");
        check(writes.equals(List.of("scores.csv", "Q1a.txt",
                "arrangement-report.csv", "run.properties")), "completion metadata follows all outputs");
        check(noStages(root), "successful publication leaves no stage");

        Path second = reader.save(run("second"));
        check(second.getFileName().toString().equals(RUN_ID + "-2"), "collision selects new directory");
        check(reader.load(second).runId().equals(second.getFileName().toString()), "persisted id matches unique directory");
        check(!Files.exists(second.resolve("arrangement-report.csv")), "old save overload permits absent report");
        check(reader.load(saved).equals(original), "later save does not replace first run");
        rejects(() -> reader.save(run("missing-report"), root.resolve("absent.csv")), "Arrangement report");
        check(reader.listRuns().size() == 2, "missing report cannot create a saved candidate");
    }

    // AI-assisted with Codex: deterministic I/O failures cover early, late and completion-metadata boundaries.
    private static void failedWrites(Path root) throws IOException {
        for (String boundary : List.of("scores.csv", "Q1a.txt",
                "arrangement-report.csv", "run.properties")) {
            Path caseRoot = root.resolve(boundary);
            ResultStore reader = new ResultStore(caseRoot);
            Path existing = reader.save(run("previous"));
            byte[] originalScores = Files.readAllBytes(existing.resolve("scores.csv"));
            Path report = caseRoot.resolve("source-report.csv");
            Files.writeString(report, "fixture report", StandardCharsets.UTF_8);
            IOException injected = new IOException("injected failure after " + boundary);
            ResultStore writer = new ResultStore(caseRoot, file -> {
                if (file.getFileName().toString().equals(boundary)) { throw injected; }
            });
            try {
                writer.save(run("next"), report);
                throw new AssertionError("Expected injected failure at " + boundary);
            } catch (IOException actual) {
                check(actual == injected, "save retains primary failure object at " + boundary);
            }
            check(reader.listRuns().equals(List.of(existing)), "failed save is not discoverable at " + boundary);
            check(reader.latestRun().orElseThrow().equals(existing), "failed save cannot become latest at " + boundary);
            check(Arrays.equals(originalScores, Files.readAllBytes(existing.resolve("scores.csv"))),
                    "failed save preserves earlier output at " + boundary);
            check(noStages(caseRoot), "failed stage cleaned at " + boundary);
        }

        Path runtimeRoot = root.resolve("runtime");
        IllegalStateException injected = new IllegalStateException("observer fixture");
        ResultStore runtimeStore = new ResultStore(runtimeRoot, file -> { throw injected; });
        try {
            runtimeStore.save(run("runtime"));
            throw new AssertionError("Expected unchecked write observer failure");
        } catch (IllegalStateException actual) {
            check(actual == injected, "unchecked failure retains original cause");
        }
        check(runtimeStore.listRuns().isEmpty() && noStages(runtimeRoot), "unchecked failure also cleans private stage");
    }

    // AI-assisted with Codex: latches overlap staging without depending on scheduler timing.
    private static void concurrentThreads(Path root) throws Exception {
        int count = 6;
        CountDownLatch staged = new CountDownLatch(count);
        ExecutorService pool = Executors.newFixedThreadPool(count);
        try {
            List<Future<Path>> saves = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                String username = "thread-" + i;
                saves.add(pool.submit(() -> new ResultStore(root, file -> {
                    if (file.getFileName().toString().equals("scores.csv")) {
                        staged.countDown();
                        try {
                            if (!staged.await(20, TimeUnit.SECONDS)) { throw new IOException("Staging barrier timed out"); }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new IOException("Staging barrier interrupted", e);
                        }
                    }
                }).save(run(username))));
            }
            ResultStore reader = new ResultStore(root);
            Set<Path> paths = new HashSet<>();
            for (int i = 0; i < count; i++) {
                Path saved = saves.get(i).get(30, TimeUnit.SECONDS);
                check(paths.add(saved), "simultaneous saves receive distinct paths");
                GradingRun loaded = reader.load(saved);
                check(loaded.students().equals(run("thread-" + i).students()), "thread save retains its own model and raw output");
                check(loaded.runId().equals(saved.getFileName().toString()), "thread metadata stores final unique id");
            }
            check(reader.listRuns().size() == count, "all simultaneous thread saves discoverable");
            check(noStages(root), "concurrent thread saves leave no stages");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    // AI-assisted with Codex: separate JVMs verify the filesystem lock, beyond an in-process monitor.
    private static void concurrentProcesses(Path root) throws Exception {
        Files.createDirectories(root);
        Path java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java");
        List<Process> processes = new ArrayList<>();
        try {
            for (int i = 0; i < 3; i++) {
                String tag = "process-" + i;
                processes.add(new ProcessBuilder(java.toString(), "-cp", System.getProperty("java.class.path"),
                        ResultStorePublicationTest.class.getName(), "--child", root.toString(), tag)
                        .redirectErrorStream(true).redirectOutput(root.resolve(tag + ".log").toFile()).start());
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (!allChildrenReady(root, 3) && System.nanoTime() < deadline) { Thread.sleep(10); }
            check(allChildrenReady(root, 3), "separate JVMs reached the staging barrier");
            Files.writeString(root.resolve("release"), "release", StandardCharsets.UTF_8);
            for (Process process : processes) {
                check(process.waitFor(30, TimeUnit.SECONDS), "child save completes");
                check(process.exitValue() == 0, "child save succeeds");
            }
            ResultStore reader = new ResultStore(root.resolve("runs"));
            List<Path> saved = reader.listRuns();
            check(saved.size() == 3, "all separate-process saves discoverable");
            Set<String> usernames = new HashSet<>();
            for (Path directory : saved) {
                GradingRun loaded = reader.load(directory);
                String username = loaded.students().get(0).username();
                check(loaded.students().equals(run(username).students()), "process save retains full model and raw output");
                check(loaded.runId().equals(directory.getFileName().toString()), "process metadata stores allocated id");
                usernames.add(username);
            }
            check(usernames.equals(Set.of("process-0", "process-1", "process-2")), "no process overwrote another's output");
            check(noStages(reader.root()), "separate-process saves leave no stages");
        } finally {
            for (Process process : processes) {
                if (process.isAlive()) {
                    process.destroyForcibly();
                    process.waitFor(10, TimeUnit.SECONDS);
                }
            }
        }
    }

    private static boolean allChildrenReady(Path root, int count) {
        for (int i = 0; i < count; i++) {
            if (!Files.isRegularFile(root.resolve("process-" + i + ".ready"))) { return false; }
        }
        return true;
    }

    private static void childSave(Path root, String tag) throws IOException {
        ResultStore store = new ResultStore(root.resolve("runs"), file -> {
            if (file.getFileName().toString().equals("scores.csv")) {
                Files.writeString(root.resolve(tag + ".ready"), "ready", StandardCharsets.UTF_8);
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
                while (!Files.isRegularFile(root.resolve("release"))) {
                    if (System.nanoTime() >= deadline) { throw new IOException("Parent release timed out"); }
                    try { Thread.sleep(10); }
                    catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Child interrupted", e);
                    }
                }
            }
        });
        store.save(run(tag));
    }

    // AI-assisted with Codex: legacy CSV folders remain readable; new incomplete formats cannot masquerade as history.
    private static void legacyAndIncompleteRuns(Path root) throws IOException {
        ResultStore store = new ResultStore(root);
        Path legacy = store.save(run("legacy"));
        check(ui.javelit.SavedRunCatalog.isRun(legacy), "current metadata-based run appears in frontend history");
        ResultStoreIntegrityTest.makeLegacyRun(legacy);
        check(ui.javelit.SavedRunCatalog.isRun(legacy), "older CSV-based run remains discoverable by the frontend");
        editMetadata(legacy, meta -> {
            meta.remove("storage.version");
            meta.remove("storage.state");
        });
        Files.delete(legacy.resolve("tests.csv"));
        check(store.load(legacy).students().get(0).total() == run("legacy").students().get(0).total(),
                "legacy run without new marker and optional tests retains marks");
        check(store.resolveRun(RUN_ID).equals(legacy), "legacy id still resolves");
        Files.delete(legacy.resolve("run.properties"));
        check(store.load(legacy).students().size() == 1, "legacy run without metadata still loads");

        Path missingTests = store.save(run("missing-tests"));
        ResultStoreIntegrityTest.setMetadata(missingTests, "tests.count", null);
        Files.copy(legacy.resolve("parts.csv"), missingTests.resolve("parts.csv"));
        check(!ui.javelit.SavedRunCatalog.isRun(missingTests),
                "stray legacy CSV cannot hide missing embedded tests in a current run");
        rejects(() -> store.load(missingTests), "incomplete");
        rejects(() -> store.resolveRun(missingTests.toString()), "No saved run");

        Path incomplete = store.save(run("incomplete"));
        editMetadata(incomplete, meta -> meta.setProperty("storage.state", "writing"));
        rejects(() -> store.load(incomplete), "incomplete");
        rejects(() -> store.resolveRun(incomplete.getFileName().toString()), "No saved run");

        Path unknownVersion = store.save(run("future"));
        editMetadata(unknownVersion, meta -> meta.setProperty("storage.version", "999"));
        rejects(() -> store.load(unknownVersion), "unsupported");

        Path missingReport = store.save(run("missing-report"));
        editMetadata(missingReport, meta -> meta.setProperty("arrangement.report", "arrangement-report.csv"));
        rejects(() -> store.load(missingReport), "incomplete");

        Path pending = root.resolve(".pending-abandoned");
        Files.createDirectory(pending);
        Files.copy(legacy.resolve("scores.csv"), pending.resolve("scores.csv"));
        Files.copy(legacy.resolve("parts.csv"), pending.resolve("parts.csv"));
        rejects(() -> store.load(pending), "unpublished");
        rejects(() -> store.resolveRun(pending.toString()), "No saved run");
        check(store.listRuns().equals(List.of(legacy)), "discovery excludes all new incomplete and abandoned runs");
        check(store.latestRun().orElseThrow().equals(legacy), "latest falls back to complete legacy run");
    }

    private static void unsafeStorageNames(Path root) throws IOException {
        ResultStore store = new ResultStore(root);
        GradingRun fixture = run("fixture");
        GradingRun traversal = new GradingRun("../escape", fixture.createdAt(), fixture.source(), fixture.students());
        rejects(() -> store.save(traversal), "Invalid saved run identifier");
        for (List<StudentResult> students : List.of(List.of(student("a/b", "Q1a"), student("a?b", "Q1a")),
                List.of(student("Case", "Q1a"), student("case", "Q1a")))) {
            GradingRun collision = new GradingRun(RUN_ID, fixture.createdAt(), "collision", students);
            rejects(() -> store.save(collision), "collide");
        }
        StudentResult base = student("fixture", "Q/1");
        QuestionResult question = new QuestionResult("Q1", 1,
                List.of(base.parts().get(0), student("fixture", "Q?1").parts().get(0)));
        GradingRun duplicateParts = new GradingRun(RUN_ID, fixture.createdAt(), "collision",
                List.of(new StudentResult("fixture", "G1", List.of(question), 0, List.of(), List.of())));
        rejects(() -> store.save(duplicateParts), "Part names collide");
        rejects(() -> store.save(run("fixture.")), "Invalid raw-output name");
        check(!Files.exists(root), "unsafe paths and collisions rejected before any output");
    }

    // AI-assisted with Codex: unsupported submissions must remain reportable when no raw filename is needed.
    private static void resultsWithoutRawFiles(Path root) throws IOException {
        PartResult missing = new PartResult("Q1a", "Q1", "Q1aTester", 20, 0, GradeStatus.MISSING,
                List.of(), List.of("unsupported archive"), "");
        List<StudentResult> students = new ArrayList<>();
        for (String name : List.of("a+b.txt", "a_b.txt", "trailing.")) {
            students.add(new StudentResult(name, "G1", List.of(new QuestionResult("Q1", 1, List.of(missing))),
                    0, List.of(), List.of("unsupported archive")));
        }
        GradingRun run = new GradingRun(RUN_ID, LocalDateTime.of(2026, 10, 13, 12, 0), "unsupported fixture", students);
        ResultStore store = new ResultStore(root);
        Path saved = store.save(run);
        check(!Files.exists(saved.resolve("raw")), "empty raw outputs do not create raw directories");
        check(store.load(saved).equals(run), "unsupported identities remain reportable without raw-file collisions");
        GradingRun duplicate = new GradingRun(RUN_ID, run.createdAt(), run.source(), List.of(students.get(0), students.get(0)));
        rejects(() -> store.save(duplicate), "Student identities collide");
        StudentResult repeatedPart = new StudentResult("repeat", "G1",
                List.of(new QuestionResult("Q1", 1, List.of(missing, missing))), 0, List.of(), List.of());
        rejects(() -> store.save(new GradingRun(RUN_ID, run.createdAt(), run.source(), List.of(repeatedPart))),
                "Part names collide");
        GradingRun mixedRaw = new GradingRun(RUN_ID, run.createdAt(), run.source(),
                List.of(students.get(0), student("a_b.txt", "Q1a")));
        rejects(() -> store.save(mixedRaw), "Student names collide");
        check(store.listRuns().size() == 1, "true identity duplicates remain rejected even without raw output");
    }

    private static void editMetadata(Path directory, java.util.function.Consumer<Properties> edit) throws IOException {
        Path file = directory.resolve("run.properties");
        Properties meta = new Properties();
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) { meta.load(reader); }
        edit.accept(meta);
        try (var writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) { meta.store(writer, "fixture"); }
    }

    private static boolean noStages(Path root) throws IOException {
        try (var paths = Files.list(root)) {
            return paths.noneMatch(path -> path.getFileName().toString().startsWith(".pending-"));
        }
    }

    private static void rejects(IoAction action, String expected) throws IOException {
        try {
            action.run();
            throw new AssertionError("Expected IOException containing: " + expected);
        } catch (IOException e) {
            check(e.getMessage().contains(expected), "useful rejection contains: " + expected + "; got " + e.getMessage());
        }
    }

    private static void check(boolean condition, String description) {
        if (!condition) { throw new AssertionError(description); }
        CHECKS.incrementAndGet();
    }

    private static void delete(Path root) throws IOException {
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) { Files.delete(path); }
        }
    }

    @FunctionalInterface
    private interface IoAction { void run() throws IOException; }
}

package grading;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.function.Consumer;

import report.diagnostics.DiagnosticsIO;
import report.diagnostics.RunDiagnostics;

/**
 * Saves graded runs to disk and loads them back, so results can be reviewed,
 * compared and exported without re-running every tester.
 *
 * <pre>
 * &lt;results.dir&gt;/&lt;runId&gt;/
 *     run.properties   run id, time, source
 *     scores.csv       one row per student: sub-question and question marks, total, flags (the marks sheet)
 *     parts.csv        one row per student per sub-question: status, marks, remarks
 *     tests.csv        one row per test case: outcome, expected, actual
 *     arrangement-report.csv  submission anomalies, when supplied by the controller
 *     diagnostics.csv / diagnostics.txt / diagnostics.properties  complete run diagnostics, when supplied
 *     raw/&lt;user&gt;/&lt;part&gt;.txt   tester output kept for review
 * </pre>
 */
public final class ResultStore {

    private static final Pattern RUN_DIR = Pattern.compile("\\d{8}-\\d{6}(-\\d+)?");
    private static final Pattern UNSAFE = Pattern.compile("[^\\w.-]");
    private static final String PENDING_PREFIX = ".pending-";
    private static final String STORAGE_VERSION = "2";
    private static final String DIAGNOSTICS_STORAGE_VERSION = "3";
    private static final Object PUBLICATION_LOCK = new Object();

    private final Path root;
    private final SaveObserver observer;

    public ResultStore(Path root) {
        this(root, file -> { });
    }

    // AI-assisted with Codex: a narrow file-written hook permits deterministic persistence failure tests.
    @FunctionalInterface
    interface SaveObserver {
        void fileWritten(Path file) throws IOException;
        /** Test seam for failures at the committed-publication boundary, such as releasing resources. */
        default void afterPublication(Path directory) throws IOException { }
    }

    ResultStore(Path root, SaveObserver observer) {
        this.root = root;
        this.observer = observer;
    }

    public Path root() {
        return root;
    }

    /** Writes the run into a new folder under the results root and returns that folder. */
    public Path save(GradingRun run) throws IOException {
        return save(run, null);
    }

    /** Publishes the complete run and, if supplied, its arrangement report as one saved folder. */
    // AI-assisted with Codex: keep unfinished output private and remove failed stages without masking the cause.
    public Path save(GradingRun run, Path arrangementReport) throws IOException {
        return saveBundle(run, arrangementReport, null, ResultStore::printPublicationWarning);
    }

    /** Publishes grades and their diagnostics together; callers using earlier overloads retain the v2 format. */
    // AI-assisted with Codex: the diagnostic report is part of the same atomic publication as its grades.
    public Path save(GradingRun run, Path arrangementReport, RunDiagnostics diagnostics) throws IOException {
        return save(run, arrangementReport, diagnostics, ResultStore::printPublicationWarning);
    }

    /** Post-publication warnings cannot undo saved grades; callers may retain them in a linked attempt report. */
    // AI-assisted with Codex: expose late resource failures without changing the successful save result.
    public Path save(GradingRun run, Path arrangementReport, RunDiagnostics diagnostics,
            Consumer<IOException> postCommitWarning) throws IOException {
        Objects.requireNonNull(postCommitWarning, "postCommitWarning");
        if (diagnostics == null) { throw new IOException("A diagnostic bundle requires a run report"); }
        validateDiagnostics(run, diagnostics);
        return saveBundle(run, arrangementReport, diagnostics, postCommitWarning);
    }

    private Path saveBundle(GradingRun run, Path arrangementReport, RunDiagnostics diagnostics,
            Consumer<IOException> postCommitWarning) throws IOException {
        validateNumbers(run);
        validateStorageNames(run);
        if (arrangementReport != null && !Files.isRegularFile(arrangementReport)) {
            throw new IOException("Arrangement report is not a readable file: " + arrangementReport);
        }
        Files.createDirectories(root);
        Path stage = Files.createTempDirectory(root, PENDING_PREFIX);
        try {
            writeScores(run, stage.resolve("scores.csv"));
            observer.fileWritten(stage.resolve("scores.csv"));
            writeParts(run, stage.resolve("parts.csv"));
            observer.fileWritten(stage.resolve("parts.csv"));
            writeTests(run, stage.resolve("tests.csv"));
            observer.fileWritten(stage.resolve("tests.csv"));

            for (StudentResult student : run.students()) {
                for (PartResult part : student.parts()) {
                    if (!part.rawOutput().isEmpty()) {
                        Path file = stage.resolve("raw").resolve(safe(student.username())).resolve(safe(part.part()) + ".txt");
                        Files.createDirectories(file.getParent());
                        Files.writeString(file, part.rawOutput(), StandardCharsets.UTF_8);
                        observer.fileWritten(file);
                    }
                }
            }
            if (arrangementReport != null) {
                Path report = stage.resolve("arrangement-report.csv");
                Files.copy(arrangementReport, report);
                observer.fileWritten(report);
            }
            return publish(run, stage, arrangementReport != null, diagnostics, postCommitWarning);
        } catch (IOException | RuntimeException | Error failure) {
            try {
                deleteStage(stage);
            } catch (IOException | RuntimeException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    // AI-assisted with Codex: a JVM lock avoids overlapping FileLocks; the OS lock coordinates separate processes.
    private Path publish(GradingRun run, Path stage, boolean hasReport, RunDiagnostics diagnostics,
            Consumer<IOException> postCommitWarning) throws IOException {
        synchronized (PUBLICATION_LOCK) {
            Path published = null;
            // Keep the lock file: deleting it lets another process lock a different inode at the same path.
            try (FileChannel channel = FileChannel.open(root.resolve(".publication.lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                    FileLock lock = channel.lock()) {
                Path destination = root.resolve(run.runId());
                for (int n = 2; Files.exists(destination, LinkOption.NOFOLLOW_LINKS); n++) {
                    destination = root.resolve(run.runId() + "-" + n);
                }
                Properties meta = new Properties();
                meta.setProperty("run.id", destination.getFileName().toString());
                meta.setProperty("created", run.createdAt().toString());
                meta.setProperty("source", run.source() == null ? "" : run.source());
                meta.setProperty("students", String.valueOf(run.students().size()));
                meta.setProperty("storage.version", diagnostics == null ? STORAGE_VERSION : DIAGNOSTICS_STORAGE_VERSION);
                meta.setProperty("storage.state", "complete");
                if (hasReport) { meta.setProperty("arrangement.report", "arrangement-report.csv"); }
                if (diagnostics != null) {
                    RunDiagnostics allocated = diagnostics.withRunId(destination.getFileName().toString());
                    DiagnosticsIO.write(allocated, stage, observer::fileWritten);
                    meta.setProperty("diagnostics.schema", DiagnosticsIO.SCHEMA_VERSION);
                    meta.setProperty("diagnostics.csv", DiagnosticsIO.CSV_FILE);
                    meta.setProperty("diagnostics.text", DiagnosticsIO.TEXT_FILE);
                    meta.setProperty("diagnostics.metadata", DiagnosticsIO.METADATA_FILE);
                    readDiagnostics(stage, meta);
                }
                Path metadata = stage.resolve("run.properties");
                try (Writer out = Files.newBufferedWriter(metadata, StandardCharsets.UTF_8)) {
                    meta.store(out, "Grading run");
                }
                observer.fileWritten(metadata);
                try {
                    Files.move(stage, destination, StandardCopyOption.ATOMIC_MOVE);
                    published = destination;
                } catch (AtomicMoveNotSupportedException e) {
                    throw new IOException("Results storage does not support atomic run publication: " + root, e);
                }
                observer.afterPublication(published);
            } catch (IOException releaseFailure) {
                // Atomic rename is the commit point; releasing a lock cannot undo an already published run.
                if (published == null) { throw releaseFailure; }
                deliverPublicationWarning(postCommitWarning, releaseFailure);
            }
            return published;
        }
    }

    private static void deliverPublicationWarning(Consumer<IOException> callback, IOException warning) {
        try { callback.accept(warning); }
        catch (RuntimeException | Error callbackFailure) {
            warning.addSuppressed(callbackFailure);
            printPublicationWarning(warning);
            System.err.println("Warning: publication warning callback failed: " + callbackFailure);
        }
    }

    private static void printPublicationWarning(IOException warning) {
        System.err.println("Warning: grading results were published, but publication cleanup failed: " + warning);
    }

    /**
     * Writes the marks sheet: one row per student with each part, each question,
     * penalty, total, maximum, percentage and review status.
     */
    public void writeScores(GradingRun run, Path file) throws IOException {
        validateNumbers(run);
        List<String> parts = run.parts();
        List<String> questions = run.questions();

        List<String> header = new ArrayList<>(List.of("username", "section"));
        header.addAll(parts);
        questions.forEach(q -> header.add(q + " total"));
        header.addAll(List.of("penalty", "total", "max", "percent", "status", "flags", "penalty_reasons"));

        List<String> lines = new ArrayList<>();
        lines.add(Csv.row(header));
        for (StudentResult s : run.students()) {
            List<String> row = new ArrayList<>(List.of(s.username(), s.section()));
            parts.forEach(p -> row.add(s.part(p).map(r -> MarkMath.format(r.awarded())).orElse("")));
            questions.forEach(q -> row.add(s.question(q).map(r -> MarkMath.format(r.awarded())).orElse("")));
            row.add(Double.toString(s.penalty()));
            row.add(MarkMath.format(s.total()));
            row.add(MarkMath.format(s.maxTotal()));
            row.add(String.format("%.1f", s.percent()));
            row.add(s.needsReview() ? "REVIEW" : "OK");
            row.add(String.join("\n", s.flags()));
            row.add(String.join("\n", s.penaltyReasons()));
            lines.add(Csv.row(row));
        }
        write(file, lines);
    }

    private void writeParts(GradingRun run, Path file) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add(Csv.row("username", "question", "weight", "part", "tester", "max", "awarded", "status",
                "passed", "tests", "remarks"));
        for (StudentResult s : run.students()) {
            for (QuestionResult q : s.questions()) {
                for (PartResult p : q.parts()) {
                    lines.add(Csv.row(s.username(), q.question(), Double.toString(q.weight()), p.part(),
                            p.testerName(), Double.toString(p.maxMarks()), Double.toString(p.awarded()),
                            p.status().name(), p.passedTests(), p.totalTests(), String.join("\n", p.remarks())));
                }
            }
        }
        write(file, lines);
    }

    private void writeTests(GradingRun run, Path file) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add(Csv.row("username", "part", "test", "outcome", "description", "expected", "actual", "detail"));
        for (StudentResult s : run.students()) {
            for (PartResult p : s.parts()) {
                for (TestCaseResult t : p.testCases()) {
                    lines.add(Csv.row(s.username(), p.part(), t.number(), t.outcome().name(), t.description(),
                            t.expected(), t.actual(), t.detail()));
                }
            }
        }
        write(file, lines);
    }

    /** Loads a run folder written by {@link #save}. */
    public GradingRun load(Path dir) throws IOException {
        Properties meta = publishedMetadata(dir).metadata();
        Path metaFile = dir.resolve("run.properties");

        Map<String, List<TestCaseResult>> testsByPart = new HashMap<>();
        Path testsFile = dir.resolve("tests.csv");
        if (Files.isRegularFile(testsFile)) {
            for (Map<String, String> r : records(testsFile)) {
                testsByPart.computeIfAbsent(r.get("username") + "\u0000" + r.get("part"), k -> new ArrayList<>())
                        .add(new TestCaseResult(requiredInt(r, "test", testsFile), r.get("description"), r.get("expected"),
                                r.get("actual"), TestOutcome.valueOf(r.get("outcome")), r.get("detail")));
            }
        }

        // username -> question -> parts, keeping file order
        Map<String, Map<String, List<PartResult>>> parts = new LinkedHashMap<>();
        Map<String, Double> weights = new HashMap<>(); // username + question -> weight
        Path partsFile = dir.resolve("parts.csv");
        for (Map<String, String> r : records(partsFile)) {
            String user = r.get("username");
            String part = r.get("part");
            String raw = readRaw(dir, user, part);
            List<String> remarks = splitLines(r.get("remarks"));
            PartResult result = new PartResult(part, r.get("question"), r.get("tester"),
                    requiredNumber(r, "max", partsFile), requiredNumber(r, "awarded", partsFile),
                    GradeStatus.valueOf(r.get("status")),
                    testsByPart.getOrDefault(user + "\u0000" + part, List.of()), remarks, raw);
            parts.computeIfAbsent(user, u -> new LinkedHashMap<>())
                    .computeIfAbsent(r.get("question"), q -> new ArrayList<>()).add(result);
            String weightKey = user + "\u0000" + r.get("question");
            double weight = requiredNumber(r, "weight", partsFile);
            Double previousWeight = weights.putIfAbsent(weightKey, weight);
            if (previousWeight != null && previousWeight.doubleValue() != weight) {
                throw new IOException("Conflicting weight in " + partsFile + " for student '" + user
                        + "', question '" + r.get("question") + "'");
            }
        }

        List<StudentResult> students = new ArrayList<>();
        Set<String> scoredUsers = new HashSet<>();
        Path scoresFile = dir.resolve("scores.csv");
        for (Map<String, String> r : records(scoresFile)) {
            String user = r.get("username");
            // AI-assisted with Codex: duplicate rows must not become duplicate student results.
            if (!scoredUsers.add(user)) {
                throw new IOException("Duplicate student '" + user + "' in " + scoresFile
                        + "; the saved run may have been edited. Regrade from the original inputs.");
            }
            List<QuestionResult> questions = parts.getOrDefault(user, Map.of()).entrySet().stream()
                    .map(e -> new QuestionResult(e.getKey(),
                            weights.get(user + "\u0000" + e.getKey()), e.getValue()))
                    .collect(Collectors.toList());
            StudentResult student = new StudentResult(user, r.getOrDefault("section", Roster.UNASSIGNED), questions,
                    r.containsKey("penalty") ? requiredNumber(r, "penalty", scoresFile) : 0,
                    splitLines(r.get("penalty_reasons")), splitLines(r.get("flags")));
            validateNumbers(student);
            verifyStoredMark(r, "total", student.total(), scoresFile);
            verifyStoredMark(r, "max", student.maxTotal(), scoresFile);
            students.add(student);
        }

        // AI-assisted with Codex: detect lost student rows before a partial run can be exported.
        Set<String> orphaned = new LinkedHashSet<>(parts.keySet());
        orphaned.removeAll(scoredUsers);
        if (!orphaned.isEmpty()) {
            throw new IOException("Students " + orphaned + " have records in " + partsFile
                    + " but no row in " + scoresFile
                    + "; the saved run is incomplete. Regrade from the original inputs.");
        }
        verifyStudentCount(meta, students.size(), metaFile);

        String runId = meta.getProperty("run.id", dir.getFileName().toString());
        LocalDateTime created = meta.containsKey("created")
                ? LocalDateTime.parse(meta.getProperty("created"))
                : LocalDateTime.now().withNano(0);
        return new GradingRun(runId, created, meta.getProperty("source", dir.toString()), students);
    }

    /** Loads the run's report without regrading; older bundles explicitly lack complete diagnostic capture. */
    // AI-assisted with Codex: legacy absence is different from missing required artifacts in a new bundle.
    public RunDiagnostics loadDiagnostics(Path dir) throws IOException {
        PublishedRun published = publishedMetadata(dir);
        if (published.diagnostics() != null) { return published.diagnostics(); }
        Properties meta = published.metadata();
        return RunDiagnostics.unavailable(meta.getProperty("run.id", dir.getFileName().toString()),
                meta.getProperty("source", dir.toString()));
    }

    /** Saved run folders, newest first. */
    public List<Path> listRuns() throws IOException {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> dirs = Files.list(root)) {
            return dirs.filter(Files::isDirectory)
                    .filter(d -> RUN_DIR.matcher(d.getFileName().toString()).matches())
                    .filter(ResultStore::isPublished)
                    .sorted(Comparator.comparing((Path d) -> d.getFileName().toString()).reversed())
                    .collect(Collectors.toList());
        }
    }

    public Optional<Path> latestRun() throws IOException {
        return listRuns().stream().findFirst();
    }

    /** Resolves a run id (or a path to a run folder) to its folder. */
    public Path resolveRun(String idOrPath) throws IOException {
        Path asPath = Path.of(idOrPath);
        if (isPublished(asPath)) {
            return asPath;
        }
        Path inRoot = root.resolve(idOrPath);
        if (isPublished(inRoot)) {
            return inRoot;
        }
        throw new IOException("No saved run '" + idOrPath + "' in " + root.toAbsolutePath());
    }

    // AI-assisted with Codex: discovery and direct loads reject private stages; legacy complete CSV pairs still load.
    private static PublishedRun publishedMetadata(Path dir) throws IOException {
        if (!Files.isDirectory(dir) || dir.getFileName() == null
                || dir.getFileName().toString().startsWith(PENDING_PREFIX)
                || (dir.toRealPath().getFileName() != null
                    && dir.toRealPath().getFileName().toString().startsWith(PENDING_PREFIX))) {
            throw new IOException("Not a saved grading run (missing or unpublished folder): " + dir.toAbsolutePath());
        }
        if (!Files.isRegularFile(dir.resolve("scores.csv")) || !Files.isRegularFile(dir.resolve("parts.csv"))) {
            throw new IOException("Not a saved grading run (scores.csv/parts.csv missing): " + dir.toAbsolutePath());
        }
        Properties meta = new Properties();
        Path metadata = dir.resolve("run.properties");
        if (Files.isRegularFile(metadata)) {
            try (Reader in = Files.newBufferedReader(metadata, StandardCharsets.UTF_8)) {
                meta.load(in);
            } catch (IllegalArgumentException e) {
                throw new IOException("Invalid saved-run metadata: " + metadata, e);
            }
        }
        String version = meta.getProperty("storage.version");
        // AI-assisted with Codex: lost manifests must not disguise remaining v3 artifacts as a legacy run.
        boolean declaresDiagnostics = meta.stringPropertyNames().stream().anyMatch(key -> key.startsWith("diagnostics."))
                || List.of(DiagnosticsIO.METADATA_FILE, DiagnosticsIO.CSV_FILE, DiagnosticsIO.TEXT_FILE,
                        DiagnosticsIO.EVIDENCE_DIRECTORY).stream()
                        .anyMatch(name -> Files.exists(dir.resolve(name), LinkOption.NOFOLLOW_LINKS));
        if (declaresDiagnostics && !DIAGNOSTICS_STORAGE_VERSION.equals(version)) {
            throw new IOException("Diagnostic bundle is missing supported storage metadata: " + metadata);
        }
        if (version != null && ((!STORAGE_VERSION.equals(version) && !DIAGNOSTICS_STORAGE_VERSION.equals(version))
                || !"complete".equals(meta.getProperty("storage.state"))
                || !Files.isRegularFile(dir.resolve("tests.csv"))
                || (meta.containsKey("arrangement.report")
                    && (!"arrangement-report.csv".equals(meta.getProperty("arrangement.report"))
                        || !Files.isRegularFile(dir.resolve("arrangement-report.csv")))))) {
            throw new IOException("Saved grading run is incomplete or has unsupported storage metadata: " + dir.toAbsolutePath());
        }
        RunDiagnostics diagnostics = DIAGNOSTICS_STORAGE_VERSION.equals(version) ? readDiagnostics(dir, meta) : null;
        return new PublishedRun(meta, diagnostics);
    }

    private record PublishedRun(Properties metadata, RunDiagnostics diagnostics) { }

    // AI-assisted with Codex: the manifest is authoritative for new bundles, with no legacy fallback on corruption.
    private static RunDiagnostics readDiagnostics(Path dir, Properties metadata) throws IOException {
        if (!DiagnosticsIO.SCHEMA_VERSION.equals(metadata.getProperty("diagnostics.schema"))
                || !DiagnosticsIO.CSV_FILE.equals(metadata.getProperty("diagnostics.csv"))
                || !DiagnosticsIO.TEXT_FILE.equals(metadata.getProperty("diagnostics.text"))
                || !DiagnosticsIO.METADATA_FILE.equals(metadata.getProperty("diagnostics.metadata"))) {
            throw new IOException("Missing or unsupported diagnostic manifest in " + dir.resolve("run.properties"));
        }
        RunDiagnostics diagnostics = DiagnosticsIO.read(dir);
        String id = metadata.getProperty("run.id");
        if (id == null || id.isBlank() || !id.equals(diagnostics.runId())) {
            throw new IOException("Diagnostic run id does not match saved run metadata in " + dir);
        }
        requireCompleted(diagnostics);
        Map<String, List<DiagnosticSubject>> subjects = new HashMap<>();
        Path scores = dir.resolve("scores.csv");
        for (Map<String, String> row : records(scores)) {
            String student = requiredText(row, "username", scores);
            if (subjects.putIfAbsent(student, new ArrayList<>()) != null) {
                throw new IOException("Duplicate diagnostic student reference in " + scores + ": " + student);
            }
        }
        verifyStudentCount(metadata, subjects.size(), dir.resolve("run.properties"));
        Path parts = dir.resolve("parts.csv");
        for (Map<String, String> row : records(parts)) {
            String student = requiredText(row, "username", parts);
            List<DiagnosticSubject> targets = subjects.get(student);
            if (targets == null) { throw new IOException("Unknown diagnostic student reference in " + parts + ": " + student); }
            targets.add(new DiagnosticSubject(requiredText(row, "question", parts), requiredText(row, "part", parts),
                    row.getOrDefault("tester", "")));
        }
        validateReferences(diagnostics, subjects);
        return diagnostics;
    }

    private record DiagnosticSubject(String question, String part, String tester) { }

    // AI-assisted with Codex: reject reports attached to a different model before creating any output.
    private static void validateDiagnostics(GradingRun run, RunDiagnostics diagnostics) throws IOException {
        requireCompleted(diagnostics);
        if (!diagnostics.runId().isBlank() && !run.runId().equals(diagnostics.runId())) {
            throw new IOException("Diagnostic run id does not match the grading run: " + diagnostics.runId());
        }
        Map<String, List<DiagnosticSubject>> subjects = new HashMap<>();
        for (StudentResult student : run.students()) {
            List<DiagnosticSubject> targets = new ArrayList<>();
            for (QuestionResult question : student.questions()) {
                for (PartResult part : question.parts()) {
                    targets.add(new DiagnosticSubject(question.question(), part.part(), part.testerName()));
                }
            }
            subjects.put(student.username(), targets);
        }
        validateReferences(diagnostics, subjects);
    }

    private static void requireCompleted(RunDiagnostics diagnostics) throws IOException {
        if (diagnostics.outcome() != RunDiagnostics.Outcome.COMPLETED) {
            throw new IOException("Only completed diagnostics belong to a saved grading run: " + diagnostics.outcome());
        }
    }

    private static void validateReferences(RunDiagnostics diagnostics, Map<String, List<DiagnosticSubject>> subjects)
            throws IOException {
        List<DiagnosticSubject> all = subjects.values().stream().flatMap(List::stream).toList();
        for (var entry : diagnostics.entries()) {
            List<DiagnosticSubject> candidates = entry.student().isBlank() ? all : subjects.get(entry.student());
            if (candidates == null) {
                throw new IOException("Diagnostic references an unknown student: " + entry.student());
            }
            // Structural findings may name extra/missing questions outside the marking scheme.
            if (entry.stage().equals("ARRANGING")) { continue; }
            if ((!entry.question().isBlank() || !entry.part().isBlank() || !entry.tester().isBlank())
                    && candidates.stream().noneMatch(target ->
                        (entry.question().isBlank() || entry.question().equals(target.question()))
                        && (entry.part().isBlank() || entry.part().equals(target.part()))
                        && (entry.tester().isBlank() || entry.tester().equals(target.tester())))) {
                throw new IOException("Diagnostic references an unknown question/part/tester for '" + entry.student()
                        + "': " + entry.question() + "/" + entry.part() + "/" + entry.tester());
            }
        }
    }

    private static String requiredText(Map<String, String> row, String field, Path file) throws IOException {
        String value = row.get(field);
        if (value == null || value.isBlank()) {
            throw new IOException("Missing diagnostic reference field '" + field + "' in " + file);
        }
        return value;
    }

    private static boolean isPublished(Path dir) {
        try {
            publishedMetadata(dir);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    // AI-assisted with Codex: reject names that escape or collide after raw-output filename conversion.
    private static void validateStorageNames(GradingRun run) throws IOException {
        if (run.runId() == null || !run.runId().matches("[A-Za-z0-9][A-Za-z0-9._-]*")) {
            throw new IOException("Invalid saved run identifier: " + run.runId());
        }
        Set<String> students = new HashSet<>();
        Map<String, String> rawPathOwners = new HashMap<>();
        Set<String> nonemptyRawPaths = new HashSet<>();
        for (StudentResult student : run.students()) {
            if (student.username() == null || student.username().isBlank()) {
                throw new IOException("Invalid saved student identity: " + student.username());
            }
            if (!students.add(student.username().toLowerCase(Locale.ROOT))) {
                throw new IOException("Student identities collide in saved results: " + student.username());
            }
            Set<String> parts = new HashSet<>();
            for (PartResult part : student.parts()) {
                if (part.part() == null || part.part().isBlank()) {
                    throw new IOException("Invalid saved part identity for " + student.username() + ": " + part.part());
                }
                if (!parts.add(part.part().toLowerCase(Locale.ROOT))) {
                    throw new IOException("Part names collide in saved results for " + student.username() + ": " + part.part());
                }
                boolean hasRaw = !part.rawOutput().isEmpty();
                if (hasRaw) {
                    storageName(student.username());
                    storageName(part.part());
                }
                // Empty raw outputs need no filename, but must not inherit another result's file on reload.
                String rawPath = safe(student.username()).replaceFirst("[.]+$", "").toLowerCase(Locale.ROOT)
                        + "/" + safe(part.part()).toLowerCase(Locale.ROOT) + ".txt";
                String previous = rawPathOwners.putIfAbsent(rawPath, student.username());
                if (previous != null && (hasRaw || nonemptyRawPaths.contains(rawPath))) {
                    throw new IOException((previous.equals(student.username()) ? "Part names" : "Student names")
                            + " collide in saved raw output for " + student.username() + ": " + part.part());
                }
                if (hasRaw) { nonemptyRawPaths.add(rawPath); }
            }
        }
    }

    private static String storageName(String name) throws IOException {
        String converted = name == null ? "" : safe(name);
        if (converted.isEmpty() || converted.endsWith(".")) {
            throw new IOException("Invalid raw-output name: " + name);
        }
        return converted.toLowerCase(Locale.ROOT);
    }

    private static void deleteStage(Path stage) throws IOException {
        if (!Files.exists(stage, LinkOption.NOFOLLOW_LINKS)) { return; }
        try (Stream<Path> paths = Files.walk(stage)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) { Files.delete(path); }
        }
    }

    private static List<Map<String, String>> records(Path file) throws IOException {
        List<List<String>> rows = Csv.read(file);
        if (rows.isEmpty()) {
            return List.of();
        }
        List<String> header = rows.get(0);
        List<Map<String, String>> records = new ArrayList<>();
        for (List<String> row : rows.subList(1, rows.size())) {
            Map<String, String> record = new HashMap<>();
            for (int i = 0; i < header.size(); i++) {
                record.put(header.get(i), i < row.size() ? row.get(i) : "");
            }
            records.add(record);
        }
        return records;
    }

    private static String readRaw(Path dir, String user, String part) throws IOException {
        Path file = dir.resolve("raw").resolve(safe(user)).resolve(safe(part) + ".txt");
        return Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
    }

    private static List<String> splitLines(String text) {
        return text == null || text.isEmpty() ? List.of() : Arrays.asList(text.split("\n"));
    }

    // AI-assisted (OpenAI Codex): reject invalid model inputs before rounding can hide NaN or overflow.
    private static void validateNumbers(GradingRun run) throws IOException {
        for (StudentResult student : run.students()) {
            validateNumbers(student);
        }
    }

    private static void validateNumbers(StudentResult student) throws IOException {
        String context = "student '" + student.username() + "'";
        finiteNonNegative(student.penalty(), "penalty", context);
        double total = 0;
        double maximum = 0;
        for (QuestionResult question : student.questions()) {
            String questionContext = context + ", question '" + question.question() + "'";
            finiteNonNegative(question.weight(), "weight", questionContext);
            double awarded = 0;
            double max = 0;
            for (PartResult part : question.parts()) {
                String partContext = context + ", part '" + part.part() + "'";
                finiteNonNegative(part.maxMarks(), "max", partContext);
                finiteNonNegative(part.awarded(), "awarded", partContext);
                awarded += part.awarded();
                max += part.maxMarks();
            }
            finiteNonNegative(awarded * question.weight(), "weighted awarded", questionContext);
            finiteNonNegative(max * question.weight(), "weighted max", questionContext);
            total += question.awarded();
            maximum += question.maxMarks();
        }
        finiteNonNegative(total, "question total", context);
        finiteNonNegative(maximum, "question maximum", context);
    }

    private static void finiteNonNegative(double value, String field, String context) throws IOException {
        if (!Double.isFinite(value) || value < 0) {
            throw new IOException("Invalid " + field + " for " + context + ": " + value
                    + " (expected a finite, non-negative number)");
        }
    }

    // AI-assisted (OpenAI Codex): numeric fields used to reconstruct saved marks must never default to zero.
    private static double requiredNumber(Map<String, String> row, String field, Path file) throws IOException {
        String value = row.get(field);
        try {
            double parsed = Double.parseDouble(value == null ? "" : value.trim());
            if (Double.isFinite(parsed)) {
                return parsed;
            }
        } catch (NumberFormatException ignored) {
            // Report the file, student and field below, including absent and blank fields.
        }
        throw invalidNumber(row, field, value, file, "a finite number");
    }

    private static int requiredInt(Map<String, String> row, String field, Path file) throws IOException {
        String value = row.get(field);
        try {
            return Integer.parseInt(value == null ? "" : value.trim());
        } catch (NumberFormatException e) {
            throw invalidNumber(row, field, value, file, "a whole number");
        }
    }

    private static IOException invalidNumber(Map<String, String> row, String field, String value,
            Path file, String expected) {
        return new IOException("Invalid '" + field + "' in " + file + " for student '" + row.get("username")
                + (row.containsKey("part") ? "', part '" + row.get("part") : "")
                + "': " + (value == null ? "<missing>" : "'" + value + "'") + " (expected " + expected + ")");
    }

    // AI-assisted (OpenAI Codex): detect old rounded inputs or damaged files instead of silently changing marks.
    private static void verifyStoredMark(Map<String, String> row, String field, double reconstructed,
            Path file) throws IOException {
        double stored = requiredNumber(row, field, file);
        if (Math.abs(stored - reconstructed) > MarkMath.EPSILON) {
            throw new IOException("Saved '" + field + "' in " + file + " for student '" + row.get("username")
                    + "' is " + stored + " but reconstructs to " + reconstructed
                    + ". Saved model inputs may have lost precision or been edited; regrade from the original inputs.");
        }
    }

    // AI-assisted with Codex: use saved counts to detect students missing from both CSV files.
    private static void verifyStudentCount(Properties meta, int actual, Path metaFile) throws IOException {
        String value = meta.getProperty("students");
        if (value == null) {
            return; // Older saved runs need not have student-count metadata.
        }
        int expected;
        try {
            expected = Integer.parseInt(value.trim());
            if (expected < 0) {
                throw new NumberFormatException();
            }
        } catch (NumberFormatException e) {
            throw new IOException("Invalid saved student count '" + value + "' in " + metaFile
                    + "; expected a non-negative whole number. Regrade from the original inputs.");
        }
        if (expected != actual) {
            throw new IOException("Saved student count in " + metaFile + " is " + expected
                    + " but scores.csv contains " + actual
                    + "; the saved run is incomplete or edited. Regrade from the original inputs.");
        }
    }

    private static String safe(String name) {
        return UNSAFE.matcher(name).replaceAll("_");
    }

    private static void write(Path file, List<String> lines) throws IOException {
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        Files.write(file, lines, StandardCharsets.UTF_8);
    }
}

package marking;

import marking.TestCaseResult.Outcome;

import java.util.*;
import java.io.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import filesystem.FileTree;
import report.ArrangementReport;
import report.diagnostics.*;

/*
 * Saves graded runs to disk and loads them back, so results can be reviewed,
 * compared and exported without re-running every tester.
 *
 *
 * <results.dir>/<runId>/
 *     run.properties   run id, time, source and per-part results
 *     scores.csv       student details, final grade, sub-question and question marks, flags
 *     issues-report.csv       submission anomalies, when supplied by the controller
 *     diagnostics.properties / evidence/  structured run diagnostics, when supplied
 *     raw/<user>/<part>.txt   tester output kept for review
 *
 */
public final class ResultStore {

    private static final Pattern RUN_DIR = Pattern.compile("\\d{8}-\\d{6}(-\\d+)?");
    private static final Pattern UNSAFE = Pattern.compile("[^\\w.-]");
    private static final String PENDING_PREFIX = ".pending-";
    private static final String STORAGE_VERSION = "6";
    private static final String DIAGNOSTICS_STORAGE_VERSION = "7";
    private static final List<String> PART_FIELDS = List.of("username", "question", "weight", "part", "tester",
            "max", "awarded", "status", "remarks");
    private static final List<String> TEST_FIELDS = List.of("username", "part", "test", "outcome", "description",
            "expected", "actual", "detail");
    private static final Object PUBLICATION_LOCK = new Object();
    private static final Consumer<IOException> PUBLICATION_WARNING = new Consumer<IOException>() {
        @Override
        public void accept(IOException warning) {
            printPublicationWarning(warning);
        }
    };

    private final Path root;
    private final SaveObserver observer;

    public ResultStore(Path root) {
        this(root, ResultStore::ignoreFileWrite);
    }

    private static void ignoreFileWrite(Path file) {
    }

    // Allows persistence failures to be reproduced at each publication boundary.
    @FunctionalInterface
    interface SaveObserver {
        void fileWritten(Path file) throws IOException;

        default void afterPublication(Path directory) throws IOException {
        }
    }

    ResultStore(Path root, SaveObserver observer) {
        this.root = root;
        this.observer = observer;
    }

    public Path root() {
        return root;
    }

    /*
     * Writes the run into a new folder under the results root and returns that
     * folder.
     */
    public Path save(GradingRun run) throws IOException {
        return save(run, null);
    }

    /*
     * Publishes the complete run and, if supplied, its arrangement report as one
     * saved folder.
     */
    // Keep unfinished output private and preserve the original error if cleanup
    // also fails.
    public Path save(GradingRun run, Path arrangementReport) throws IOException {
        return saveBundle(run, arrangementReport, null, PUBLICATION_WARNING);
    }

    /*
     * Publishes grades and their diagnostics together; callers using earlier
     * overloads omit the diagnostic bundle.
     */
    // Publish the diagnostic report and grades together.
    public Path save(GradingRun run, Path arrangementReport, RunDiagnostics diagnostics) throws IOException {
        return save(run, arrangementReport, diagnostics, PUBLICATION_WARNING);
    }

    /*
     * Post-publication warnings cannot undo saved grades; callers may retain them
     * in a linked attempt report.
     */
    // Report cleanup failures that happen after the run has been published.
    public Path save(GradingRun run, Path arrangementReport, RunDiagnostics diagnostics,
            Consumer<IOException> postCommitWarning) throws IOException {
        Objects.requireNonNull(postCommitWarning, "postCommitWarning");
        if (diagnostics == null) {
            throw new IOException("A diagnostic bundle requires a run report");
        }
        validateDiagnostics(run, diagnostics);
        return saveBundle(run, arrangementReport, diagnostics, postCommitWarning);
    }

    private Path saveBundle(GradingRun run, Path arrangementReport, RunDiagnostics diagnostics,
            Consumer<IOException> postCommitWarning) throws IOException {
        validateNumbers(run);
        validateStorageNames(run);
        if (arrangementReport != null && !Files.isRegularFile(arrangementReport)) {
            throw new IOException("Issues report is not a readable file: " + arrangementReport);
        }
        Files.createDirectories(root);
        Path stage = Files.createTempDirectory(root, PENDING_PREFIX);
        try {
            Path scores = stage.resolve("scores.csv");
            writeScoresFile(run, scores);
            observer.fileWritten(scores);
            writeRawOutputs(run, stage);
            if (arrangementReport != null) {
                Path report = stage.resolve(ArrangementReport.FILE_NAME);
                Files.copy(arrangementReport, report);
                observer.fileWritten(report);
            }
            return publish(run, stage, arrangementReport != null, diagnostics, postCommitWarning);
        } catch (IOException | RuntimeException | Error failure) {
            try {
                FileTree.deleteRecursively(stage);
            } catch (IOException | RuntimeException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private void writeRawOutputs(GradingRun run, Path stage) throws IOException {
        for (StudentResult student : run.students()) {
            writeStudentRawOutputs(student, stage);
        }
    }

    private void writeStudentRawOutputs(StudentResult student, Path stage) throws IOException {
        for (PartResult part : student.parts()) {
            if (part.rawOutput().isEmpty()) {
                continue;
            }
            Path output = stage.resolve("raw").resolve(safe(student.username()))
                    .resolve(safe(part.part()) + ".txt");
            Files.createDirectories(output.getParent());
            Files.writeString(output, part.rawOutput(), StandardCharsets.UTF_8);
            observer.fileWritten(output);
        }
    }

    // The JVM lock avoids overlapping file locks; the OS lock coordinates separate
    // processes.
    private Path publish(GradingRun run, Path stage, boolean hasReport, RunDiagnostics diagnostics,
            Consumer<IOException> postCommitWarning) throws IOException {
        synchronized (PUBLICATION_LOCK) {
            Path published = null;
            // Keep the lock file: deleting it lets another process lock a different inode
            // at the same path.
            try (FileChannel channel = FileChannel.open(root.resolve(".publication.lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                    FileLock lock = channel.lock()) {
                Path destination = root.resolve(run.runId());
                for (int n = 2; Files.exists(destination, LinkOption.NOFOLLOW_LINKS); n++) {
                    destination = root.resolve(run.runId() + "-" + n);
                }
                writeRunMetadata(run, stage, destination.getFileName().toString(), hasReport, diagnostics);
                try {
                    Files.move(stage, destination, StandardCopyOption.ATOMIC_MOVE);
                    published = destination;
                } catch (AtomicMoveNotSupportedException e) {
                    throw new IOException("Results storage does not support atomic run publication: " + root, e);
                }
                observer.afterPublication(published);
            } catch (IOException releaseFailure) {
                // Atomic rename is the commit point; releasing a lock cannot undo an already
                // published run.
                if (published == null) {
                    throw releaseFailure;
                }
                deliverPublicationWarning(postCommitWarning, releaseFailure);
            }
            return published;
        }
    }


    /** Store the run identity, each part and test, and any supporting diagnostics. */
    private void writeRunMetadata(GradingRun run, Path stage, String runId, boolean hasReport,
            RunDiagnostics diagnostics) throws IOException {
        Properties metadata = new Properties();
        metadata.setProperty("run.id", runId);
        metadata.setProperty("created", run.createdAt().toString());
        metadata.setProperty("source", run.source() == null ? "" : run.source());
        metadata.setProperty("students", String.valueOf(run.students().size()));
        int partCount = 0;
        int testCount = 0;
        for (StudentResult student : run.students()) {
            partCount = writeStudentParts(metadata, student, partCount);
            testCount = writeStudentTests(metadata, student, testCount);
            writeStudentSection(metadata, student);
        }
        metadata.setProperty("parts.count", Integer.toString(partCount));
        metadata.setProperty("tests.count", Integer.toString(testCount));
        metadata.setProperty("storage.version",
                diagnostics == null ? STORAGE_VERSION : DIAGNOSTICS_STORAGE_VERSION);
        metadata.setProperty("storage.state", "complete");
        if (hasReport) {
            metadata.setProperty("arrangement.report", ArrangementReport.FILE_NAME);
        }
        writeDiagnostics(stage, metadata, diagnostics);

        Path file = stage.resolve("run.properties");
        try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            metadata.store(writer, "Grading run");
        }
        observer.fileWritten(file);
    }

    private static int writeStudentParts(Properties metadata, StudentResult student, int index) {
        for (QuestionResult question : student.questions()) {
            index = writeQuestionParts(metadata, student.username(), question, index);
        }
        return index;
    }

    private static int writeQuestionParts(Properties metadata, String username, QuestionResult question, int index) {
        for (PartResult part : question.parts()) {
            List<String> values = List.of(username, question.question(),
                    Double.toString(question.weight()), part.part(), part.testerName(),
                    Double.toString(part.maxMarks()), Double.toString(part.awarded()),
                    part.status().name(), String.join("\n", part.remarks()));
            writeRecord(metadata, "part", index++, PART_FIELDS, values);
        }
        return index;
    }

    private static int writeStudentTests(Properties metadata, StudentResult student, int index) {
        for (PartResult part : student.parts()) {
            index = writePartTests(metadata, student.username(), part, index);
        }
        return index;
    }

    private static int writePartTests(Properties metadata, String username, PartResult part, int index) {
        for (TestCaseResult test : part.testCases()) {
            List<String> values = List.of(username, part.part(), Integer.toString(test.number()),
                    test.outcome().name(), test.description(), test.expected(), test.actual(), test.detail());
            writeRecord(metadata, "test", index++, TEST_FIELDS, values);
        }
        return index;
    }

    private static void writeRecord(Properties metadata, String kind, int index,
            List<String> fields, List<String> values) {
        for (int field = 0; field < fields.size(); field++) {
            metadata.setProperty(kind + "." + index + "." + fields.get(field), values.get(field));
        }
    }

    /** Retain explicit section values from older runs without adding them to course scoresheets. */
    private static void writeStudentSection(Properties metadata, StudentResult student) {
        String section = student.section();
        if (section == null || section.isBlank() || StudentResult.UNASSIGNED_SECTION.equals(section)) {
            return;
        }
        metadata.setProperty("student.section." + student.username(), section);
    }

    private void writeDiagnostics(Path stage, Properties metadata, RunDiagnostics diagnostics) throws IOException {
        if (diagnostics == null) {
            return;
        }
        RunDiagnostics allocated = diagnostics.withRunId(metadata.getProperty("run.id"));
        DiagnosticsIO.write(allocated, stage, observer::fileWritten);
        metadata.setProperty("diagnostics.schema", DiagnosticsIO.SCHEMA_VERSION);
        metadata.setProperty("diagnostics.metadata", DiagnosticsIO.METADATA_FILE);
        readDiagnostics(stage, metadata);
    }

    private static void deliverPublicationWarning(Consumer<IOException> callback, IOException warning) {
        try {
            callback.accept(warning);
        } catch (RuntimeException | Error callbackFailure) {
            warning.addSuppressed(callbackFailure);
            printPublicationWarning(warning);
            System.err.println("Warning: publication warning callback failed: " + callbackFailure);
        }
    }

    private static void printPublicationWarning(IOException warning) {
        System.err.println("Warning: grading results were published, but publication cleanup failed: " + warning);
    }

    /*
     * Writes student details and final grades alongside question marks,
     * penalties and review status.
     */
    public void writeScores(GradingRun run, Path file) throws IOException {
        validateNumbers(run);
        writeScoresFile(run, file);
    }

    private void writeScoresFile(GradingRun run, Path file) throws IOException {
        List<String> parts = run.parts();
        List<String> questions = run.questions();

        List<String> header = new ArrayList<>(List.of("OrgDefinedId", "Username", "Last Name", "First Name",
                "Email", "Calculated Final Grade Numerator", "Calculated Final Grade Denominator"));
        header.addAll(parts);
        for (String question : questions) {
            header.add(question + " total");
        }
        header.addAll(List.of("penalty", "status", "flags", "penalty_reasons"));

        List<String> lines = new ArrayList<>();
        lines.add(Csv.row(header));
        for (StudentResult s : run.students()) {
            StudentDetails details = s.details();
            List<String> row = new ArrayList<>(List.of(details.orgDefinedId(), "#" + s.username(), details.lastName(),
                    details.firstName(), details.email(), MarkMath.format(s.total()), MarkMath.format(s.maxTotal())));
            for (String part : parts) {
                Optional<PartResult> result = s.part(part);
                row.add(result.isPresent() ? MarkMath.format(result.get().awarded()) : "");
            }
            for (String question : questions) {
                Optional<QuestionResult> result = s.question(question);
                row.add(result.isPresent() ? MarkMath.format(result.get().awarded()) : "");
            }
            row.add(Double.toString(s.penalty()));
            row.add(s.needsReview() ? "REVIEW" : "OK");
            row.add(String.join("\n", s.flags()));
            row.add(String.join("\n", s.penaltyReasons()));
            lines.add(Csv.row(row));
        }
        write(file, lines);
    }

    /* Loads a run folder written by save. */
    public GradingRun load(Path dir) throws IOException {
        Properties meta = publishedMetadata(dir).metadata();
        Path metaFile = dir.resolve("run.properties");

        Map<String, List<TestCaseResult>> testsByPart = loadTests(dir, meta);

        // Group parts by student and question while preserving file order.
        Map<String, Map<String, List<PartResult>>> parts = new LinkedHashMap<>();
        Map<String, Double> weights = new HashMap<>(); // Keyed by student and question.
        Path partsFile = dir.resolve(meta.containsKey("parts.count") ? "run.properties" : "parts.csv");
        for (Map<String, String> r : storedRecords(dir, meta, "part", PART_FIELDS)) {
            String user = r.get("username");
            String part = r.get("part");
            String raw = readRaw(dir, user, part);
            List<String> remarks = splitLines(r.get("remarks"));
            PartResult result = new PartResult(part, r.get("question"), r.get("tester"),
                    requiredNumber(r, "max", partsFile), requiredNumber(r, "awarded", partsFile),
                    GradeStatus.valueOf(r.get("status")),
                    testsByPart.getOrDefault(user + "\u0000" + part, List.of()), remarks, raw);
            Map<String, List<PartResult>> studentParts = parts.computeIfAbsent(user, ignored -> new LinkedHashMap<>());
            String question = r.get("question");
            List<PartResult> questionParts = studentParts.computeIfAbsent(question, ignored -> new ArrayList<>());
            questionParts.add(result);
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
            // Reject duplicate rows instead of silently returning duplicate students.
            if (!scoredUsers.add(user)) {
                throw new IOException("Duplicate student '" + user + "' in " + scoresFile
                        + "; the saved run may have been edited. Regrade from the original inputs.");
            }
            List<QuestionResult> questions = new ArrayList<>();
            for (Map.Entry<String, List<PartResult>> entry : parts.getOrDefault(user, Map.of()).entrySet()) {
                double weight = weights.get(user + "\u0000" + entry.getKey());
                questions.add(new QuestionResult(entry.getKey(), weight, entry.getValue()));
            }
            String section = r.getOrDefault("section",
                    meta.getProperty("student.section." + user, StudentResult.UNASSIGNED_SECTION));
            StudentResult student = new StudentResult(user, section, questions,
                    r.containsKey("penalty") ? requiredNumber(r, "penalty", scoresFile) : 0,
                    splitLines(r.get("penalty_reasons")), splitLines(r.get("flags")),
                    new StudentDetails(r.getOrDefault("OrgDefinedId", ""), r.getOrDefault("Last Name", ""),
                            r.getOrDefault("First Name", ""), r.getOrDefault("Email", "")));
            validateNumbers(student);
            verifyStoredMark(r, "total", student.total(), scoresFile);
            verifyStoredMark(r, "max", student.maxTotal(), scoresFile);
            students.add(student);
        }

        // Catch student records left behind by an edited or incomplete scores file.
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


    private static Map<String, List<TestCaseResult>> loadTests(Path directory, Properties metadata) throws IOException {
        Map<String, List<TestCaseResult>> testsByPart = new HashMap<>();
        Path file = directory.resolve(metadata.containsKey("tests.count") ? "run.properties" : "tests.csv");
        if (!metadata.containsKey("tests.count") && !Files.isRegularFile(file)) {
            return testsByPart;
        }
        for (Map<String, String> row : storedRecords(directory, metadata, "test", TEST_FIELDS)) {
            String key = row.get("username") + "\u0000" + row.get("part");
            List<TestCaseResult> cases = testsByPart.computeIfAbsent(key, ignored -> new ArrayList<>());
            cases.add(new TestCaseResult(requiredInt(row, "test", file), row.get("description"),
                    row.get("expected"), row.get("actual"), Outcome.valueOf(row.get("outcome")), row.get("detail")));
        }
        return testsByPart;
    }

    /*
     * Loads the run's report without regrading; older bundles explicitly lack
     * complete diagnostic capture.
     */
    // Older runs have no diagnostics; newer runs must include the full diagnostic
    // bundle.
    public RunDiagnostics loadDiagnostics(Path dir) throws IOException {
        PublishedRun published = publishedMetadata(dir);
        if (published.diagnostics() != null) {
            return published.diagnostics();
        }
        Properties meta = published.metadata();
        return RunDiagnostics.unavailable(meta.getProperty("run.id", dir.getFileName().toString()),
                meta.getProperty("source", dir.toString()));
    }

    /* Saved run folders, newest first. */
    public List<Path> listRuns() throws IOException {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        List<Path> runs = FileTree.list(root);

        List<Path> publishedRuns = new ArrayList<>();
        for (Path path : runs) {
            if (Files.isDirectory(path)
                    && RUN_DIR.matcher(path.getFileName().toString()).matches()
                    && isPublished(path)) {
                publishedRuns.add(path);
            }
        }
        publishedRuns.sort(new Comparator<Path>() {
            @Override
            public int compare(Path first, Path second) {
                return second.getFileName().compareTo(first.getFileName());
            }
        });
        return publishedRuns;
    }

    public Optional<Path> latestRun() throws IOException {
        List<Path> runs = listRuns();
        return runs.isEmpty() ? Optional.empty() : Optional.of(runs.get(0));
    }

    /* Resolves a run id (or a path to a run folder) to its folder. */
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

    // Reject private staging folders while continuing to accept complete legacy CSV
    // pairs.
    private static PublishedRun publishedMetadata(Path dir) throws IOException {
        if (!Files.isDirectory(dir) || dir.getFileName() == null) {
            throw new IOException("Not a saved grading run (missing or unpublished folder): " + dir.toAbsolutePath());
        }
        Path realName = dir.toRealPath().getFileName();
        if (dir.getFileName().toString().startsWith(PENDING_PREFIX)
                || (realName != null && realName.toString().startsWith(PENDING_PREFIX))) {
            throw new IOException("Not a saved grading run (missing or unpublished folder): " + dir.toAbsolutePath());
        }
        if (!Files.isRegularFile(dir.resolve("scores.csv"))) {
            throw new IOException("Not a saved grading run (scores.csv missing): " + dir.toAbsolutePath());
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
        boolean embeddedTests = STORAGE_VERSION.equals(version) || DIAGNOSTICS_STORAGE_VERSION.equals(version);
        boolean embeddedParts = "4".equals(version) || "5".equals(version) || embeddedTests;
        boolean hasDiagnostics = "3".equals(version) || "5".equals(version) || DIAGNOSTICS_STORAGE_VERSION.equals(version);
        // Diagnostic files without their manifest indicate a damaged bundle, not a
        // legacy run.
        boolean declaresDiagnostics = false;
        for (String key : meta.stringPropertyNames()) {
            if (key.startsWith("diagnostics.")) {
                declaresDiagnostics = true;
                break;
            }
        }
        if (!declaresDiagnostics) {
            List<String> diagnosticFiles = List.of(DiagnosticsIO.METADATA_FILE, DiagnosticsIO.CSV_FILE,
                    DiagnosticsIO.TEXT_FILE, DiagnosticsIO.EVIDENCE_DIRECTORY);
            for (String name : diagnosticFiles) {
                if (Files.exists(dir.resolve(name), LinkOption.NOFOLLOW_LINKS)) {
                    declaresDiagnostics = true;
                    break;
                }
            }
        }
        if (declaresDiagnostics && !hasDiagnostics) {
            throw new IOException("Diagnostic bundle is missing supported storage metadata: " + metadata);
        }
        if ((embeddedParts && !meta.containsKey("parts.count"))
                || (!embeddedParts && !meta.containsKey("parts.count")
                        && !Files.isRegularFile(dir.resolve("parts.csv")))) {
            throw new IOException("Saved grading run is incomplete (part records missing): " + dir.toAbsolutePath());
        }
        if (version != null && ((!Set.of("2", "3", "4", "5", STORAGE_VERSION, DIAGNOSTICS_STORAGE_VERSION).contains(version))
                || !"complete".equals(meta.getProperty("storage.state"))
                || (embeddedTests ? !meta.containsKey("tests.count") : !Files.isRegularFile(dir.resolve("tests.csv")))
                || !hasValidIssuesReport(dir, meta))) {
            throw new IOException(
                    "Saved grading run is incomplete or has unsupported storage metadata: " + dir.toAbsolutePath());
        }
        if (embeddedParts) {
            storedRecords(dir, meta, "part", PART_FIELDS);
        }
        if (embeddedTests) {
            storedRecords(dir, meta, "test", TEST_FIELDS);
        }
        RunDiagnostics diagnostics = hasDiagnostics ? readDiagnostics(dir, meta) : null;
        return new PublishedRun(meta, diagnostics);
    }

    private record PublishedRun(Properties metadata, RunDiagnostics diagnostics) {
    }

    private static boolean hasValidIssuesReport(Path directory, Properties metadata) {
        String filename = metadata.getProperty("arrangement.report");
        if (filename == null) {
            return true;
        }
        if (!Set.of(ArrangementReport.FILE_NAME, ArrangementReport.LEGACY_FILE_NAME).contains(filename)) {
            return false;
        }
        return Files.isRegularFile(directory.resolve(filename));
    }

    // Treat the manifest as authoritative; corruption must not fall back to legacy
    // handling.
    private static RunDiagnostics readDiagnostics(Path dir, Properties metadata) throws IOException {
        String schema = metadata.getProperty("diagnostics.schema", "");
        boolean legacyText = schema.equals("1") || schema.equals("2");
        if (!Set.of("1", "2", DiagnosticsIO.SCHEMA_VERSION).contains(schema)
                || (schema.equals("1") && !DiagnosticsIO.CSV_FILE.equals(metadata.getProperty("diagnostics.csv")))
                || (legacyText && !DiagnosticsIO.TEXT_FILE.equals(metadata.getProperty("diagnostics.text")))
                || (!legacyText && metadata.containsKey("diagnostics.text"))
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
        Path parts = dir.resolve(metadata.containsKey("parts.count") ? "run.properties" : "parts.csv");
        for (Map<String, String> row : storedRecords(dir, metadata, "part", PART_FIELDS)) {
            String student = requiredText(row, "username", parts);
            List<DiagnosticSubject> targets = subjects.get(student);
            if (targets == null) {
                throw new IOException("Unknown diagnostic student reference in " + parts + ": " + student);
            }
            targets.add(new DiagnosticSubject(requiredText(row, "question", parts), requiredText(row, "part", parts),
                    row.getOrDefault("tester", "")));
        }
        validateReferences(diagnostics, subjects);
        return diagnostics;
    }

    private record DiagnosticSubject(String question, String part, String tester) {
    }

    // Ensure the report describes this run before writing any files.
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
        List<DiagnosticSubject> all = new ArrayList<>();
        for (List<DiagnosticSubject> group : subjects.values()) {
            all.addAll(group);
        }
        for (var entry : diagnostics.entries()) {
            List<DiagnosticSubject> candidates = entry.student().isBlank() ? all : subjects.get(entry.student());
            if (candidates == null) {
                throw new IOException("Diagnostic references an unknown student: " + entry.student());
            }
            // Structural findings may name extra/missing questions outside the marking
            // scheme.
            if (entry.stage().equals("ARRANGING")) {
                continue;
            }
            if (hasSubjectReference(entry) && !hasMatchingSubject(entry, candidates)) {
                throw new IOException("Diagnostic references an unknown question/part/tester for '" + entry.student()
                        + "': " + entry.question() + "/" + entry.part() + "/" + entry.tester());
            }
        }
    }

    private static boolean hasSubjectReference(report.diagnostics.DiagnosticEntry entry) {
        return !entry.question().isBlank() || !entry.part().isBlank() || !entry.tester().isBlank();
    }

    private static boolean hasMatchingSubject(report.diagnostics.DiagnosticEntry entry,
            List<DiagnosticSubject> candidates) {
        for (DiagnosticSubject candidate : candidates) {
            boolean questionMatches = entry.question().isBlank()
                    || entry.question().equals(candidate.question());
            boolean partMatches = entry.part().isBlank() || entry.part().equals(candidate.part());
            boolean testerMatches = entry.tester().isBlank() || entry.tester().equals(candidate.tester());
            if (questionMatches && partMatches && testerMatches) {
                return true;
            }
        }
        return false;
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

    // Ensure sanitized raw-output paths stay unique and inside the run folder.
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
                    throw new IOException(
                            "Part names collide in saved results for " + student.username() + ": " + part.part());
                }
                boolean hasRaw = !part.rawOutput().isEmpty();
                if (hasRaw) {
                    storageName(student.username());
                    storageName(part.part());
                }
                // Empty raw outputs need no filename, but must not inherit another result's
                // file on reload.
                String rawPath = safe(student.username()).replaceFirst("[.]+$", "").toLowerCase(Locale.ROOT)
                        + "/" + safe(part.part()).toLowerCase(Locale.ROOT) + ".txt";
                String previous = rawPathOwners.putIfAbsent(rawPath, student.username());
                if (previous != null && (hasRaw || nonemptyRawPaths.contains(rawPath))) {
                    throw new IOException((previous.equals(student.username()) ? "Part names" : "Student names")
                            + " collide in saved raw output for " + student.username() + ": " + part.part());
                }
                if (hasRaw) {
                    nonemptyRawPaths.add(rawPath);
                }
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

    // New runs store part and test results in metadata; older runs keep their original CSVs.
    private static List<Map<String, String>> storedRecords(Path directory, Properties metadata, String kind,
            List<String> fields) throws IOException {
        String countValue = metadata.getProperty(kind + "s.count");
        if (countValue == null) {
            return records(directory.resolve(kind + "s.csv"));
        }
        int count;
        try {
            count = Integer.parseInt(countValue);
            if (count < 0) {
                throw new NumberFormatException();
            }
        } catch (NumberFormatException e) {
            throw new IOException("Invalid saved " + kind + " count in " + directory.resolve("run.properties"), e);
        }
        List<Map<String, String>> savedRecords = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            Map<String, String> record = new HashMap<>();
            for (String field : fields) {
                String value = metadata.getProperty(kind + "." + index + "." + field);
                if (value != null) {
                    record.put(field, value);
                }
            }
            if (record.isEmpty()) {
                throw new IOException("Missing saved " + kind + " record " + index + " in " + directory.resolve("run.properties"));
            }
            savedRecords.add(record);
        }
        return savedRecords;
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
                String column = switch (header.get(i)) {
                    case "Username" -> "username";
                    case "Calculated Final Grade Numerator" -> "total";
                    case "Calculated Final Grade Denominator" -> "max";
                    default -> header.get(i);
                };
                String value = i < row.size() ? row.get(i) : "";
                if (header.get(i).equals("Username") && value.startsWith("#")) {
                    value = value.substring(1);
                }
                record.put(column, value);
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

    // Validate source values before rounding can hide invalid numbers or overflow.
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
            validateQuestionNumbers(question, context);
            total += question.awarded();
            maximum += question.maxMarks();
        }
        finiteNonNegative(total, "question total", context);
        finiteNonNegative(maximum, "question maximum", context);
    }

    private static void validateQuestionNumbers(QuestionResult question, String studentContext) throws IOException {
        String questionContext = studentContext + ", question '" + question.question() + "'";
        finiteNonNegative(question.weight(), "weight", questionContext);
        double awarded = 0;
        double maximum = 0;
        for (PartResult part : question.parts()) {
            String partContext = studentContext + ", part '" + part.part() + "'";
            finiteNonNegative(part.maxMarks(), "max", partContext);
            finiteNonNegative(part.awarded(), "awarded", partContext);
            awarded += part.awarded();
            maximum += part.maxMarks();
        }
        finiteNonNegative(awarded * question.weight(), "weighted awarded", questionContext);
        finiteNonNegative(maximum * question.weight(), "weighted max", questionContext);
    }

    private static void finiteNonNegative(double value, String field, String context) throws IOException {
        if (!Double.isFinite(value) || value < 0) {
            throw new IOException("Invalid " + field + " for " + context + ": " + value
                    + " (expected a finite, non-negative number)");
        }
    }

    // Missing or malformed saved values must not silently become zero.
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

    // Detect edited or rounded inputs instead of silently changing saved marks.
    private static void verifyStoredMark(Map<String, String> row, String field, double reconstructed,
            Path file) throws IOException {
        double stored = requiredNumber(row, field, file);
        if (Math.abs(stored - reconstructed) > MarkMath.EPSILON) {
            throw new IOException("Saved '" + field + "' in " + file + " for student '" + row.get("username")
                    + "' is " + stored + " but reconstructs to " + reconstructed
                    + ". Saved model inputs may have lost precision or been edited; regrade from the original inputs.");
        }
    }

    // Use metadata to detect students missing from the score and part records.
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

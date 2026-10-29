
//DEPS io.javelit:javelit:0.86.0

import io.javelit.components.media.FileUploaderComponent.MultipleFiles;
import io.javelit.core.Jt;
import csv.CsvCodec;
import ui.javelit.BackendRunner;
import ui.javelit.ReportDownloads;
import ui.javelit.ReportFiles;
import ui.javelit.ReportFiles.Report;
import io.javelit.core.JtContainer;
import io.javelit.core.JtUploadedFile;
import io.javelit.datastructure.TypedMap;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.UUID;

public final class App {

    private static final Path ROOT = Path.of("").toAbsolutePath();
    private static final Path CLASSES = ROOT.resolve(System.getProperty("autograder.classes", "app/backend/classes"));
    private static final Path CONFIG = ROOT.resolve("app/backend/config/app.properties");
    private static final Path OUTPUT = ROOT.resolve("output/ui-runs");

    private static final String TESTER_FOLDER = "Tester-Files";
    private static final int MAX_TEXT_BYTES = 2 * 1024 * 1024;
    private static final BackendRunner BACKEND = new BackendRunner(ROOT, CLASSES, CONFIG);
    private static final ReportDownloads DOWNLOADS = new ReportDownloads();

    private App() {
    }

    public static void main(String[] args) {

        Jt.title("Java Auto-Grader").use();
        Jt.text("Upload submissions and tester files, then run batch grading to generate CSV reports "
                + "with marks, test results, and anomalies.").use();

        var columns = Jt.columns(2).use();

        Jt.header("Student Submissions").use(columns.col(0));
        List<JtUploadedFile> submissions = remember(
                "submissions",
                Jt.fileUploader("Student Submissions")
                        .acceptMultipleFiles(MultipleFiles.DIRECTORY)
                        .use(columns.col(0)));

        Jt.header("Tester Files").use(columns.col(1));
        List<JtUploadedFile> testers = remember(
                "testers",
                Jt.fileUploader("Tester Files")
                        .acceptMultipleFiles(MultipleFiles.DIRECTORY)
                        .use(columns.col(1)));

        Jt.header("Grading Results").use();

        boolean checkPlagiarism = Jt.toggle("Check for plagiarism").value(true)
                .help("After grading, compare students' code for each question. Similarity needs instructor review.")
                .use();
        if (Jt.button("Run Batch Grading").use()) {
            JtContainer progress = Jt.empty().use();
            try {
                grade(submissions, testers, checkPlagiarism, progress);
            } finally {
                Jt.html("").use(progress);
            }
        }
        String gradingError = Jt.sessionState().getString("grading-error", "");
        if (!gradingError.isEmpty()) {
            Jt.error(gradingError).use();
        }
        showSavedRuns();
    }

    // AI-assisted with Codex: use the widget's current value so removing a template removes its export.
    private static JtUploadedFile scoresheetTemplateUpload(JtContainer container) {
        TypedMap state = Jt.sessionState();
        Jt.text("Upload the course CSV, such as IS442-ScoreSheet.csv. After grading, its student rows are "
                + "filled automatically from the saved marks and a completed copy is available to download. "
                + "For an existing run, use the fill button below. The original is preserved. "
                + "Course templates must be no larger than 2 MiB.").use(container);
        List<JtUploadedFile> uploads = Jt.fileUploader("Course scoresheet template")
                .type(List.of(".csv")).acceptMultipleFiles(MultipleFiles.FALSE)
                .help("One CSV file, up to 2 MiB. Use the supplied course format and matching student identifiers.")
                .key("course-template-" + state.getString("course-template-version", "initial")).use(container);
        boolean hasUpload = uploads != null && !uploads.isEmpty();
        if (Jt.button("Clear scoresheet template").disabled(!hasUpload).use(container)) {
            state.put("course-template-version", UUID.randomUUID().toString());
            state.remove("scoresheet-export-active");
            clearScoresheetState(state);
            state.remove("scoresheet-selection");
            Jt.rerun();
            return null;
        }
        // Javelit rebuilds expanders on each rerun. Keep this optional section open while it has an upload.
        if (state.getBoolean("scoresheet-export-active", false) != hasUpload) {
            state.put("scoresheet-export-active", hasUpload);
            Jt.rerun();
            return null;
        }
        if (!hasUpload) {
            clearScoresheetState(state);
            state.remove("scoresheet-selection");
            return null;
        }
        try {
            if (uploads.size() != 1) {
                throw new IOException("Choose exactly one course scoresheet CSV.");
            }
            JtUploadedFile template = uploads.get(0);
            validateScoresheetTemplate(template.filename(), template.content());
            return template;
        } catch (IOException e) {
            clearScoresheetState(state);
            state.remove("scoresheet-selection");
            Jt.error("Course scoresheet template cannot be used: " + e.getMessage()
                    + " Grading remains available.").use(container);
            return null;
        }
    }

    private static List<JtUploadedFile> remember(
            String key, List<JtUploadedFile> uploaded) {

        // AI-assisted with Codex: uploads and review state belong to this browser session.
        TypedMap cache = Jt.sessionState();

        if (uploaded != null && !uploaded.isEmpty()) {
            cache.put(key, List.copyOf(uploaded));
        }

        Object cached = cache.get(key);

        if (cached instanceof List<?> files) {
            List<JtUploadedFile> result = new ArrayList<>();

            for (Object file : files) {
                if (file instanceof JtUploadedFile uploadedFile) {
                    result.add(uploadedFile);
                }
            }

            return result;
        }

        return List.of();
    }

    private static void grade(
            List<JtUploadedFile> submissions,
            List<JtUploadedFile> testers, boolean checkPlagiarism, JtContainer progress) {

        clearScoresheetState(Jt.sessionState());
        Jt.sessionState().remove("scoresheet-auto-run");
        try {
            if (submissions.isEmpty() || testers.isEmpty()) {
                throw new IOException("Choose both submission files and tester files before grading.");
            }
            if (!containsTesterSource(testers, configuredTesterSuffix())) {
                throw new IOException("No tester source files were found. Choose the folder containing your tester Java files.");
            }
            showBusy(progress, "Preparing the uploaded files...");
            Path run = Files.createTempDirectory(
                    Files.createDirectories(OUTPUT),
                    "run-");

            Path submissionDir = Files.createDirectories(run.resolve("submissions"));
            Path testerDir = Files.createDirectories(
                    run.resolve("testers").resolve(TESTER_FOLDER));

            saveFiles(submissions, submissionDir);
            saveFiles(testers, testerDir);

            showBusy(progress, "Grading the uploaded submissions...");
            Path resultsDir = run.resolve("results");
            String log = runBackend(submissionDir, testerDir, resultsDir, run);

            Path scores = findScores(resultsDir);
            TypedMap state = Jt.sessionState();
            state.put("latest-run", scores.getParent().toAbsolutePath().normalize().toString());
            state.put("backend-log", log);
            state.remove("grading-error");
            // The optional uploader is rendered below the generated reports, so resolve it afterward.
            state.put("scoresheet-auto-run", scores.getParent().toAbsolutePath().normalize().toString());
            if (checkPlagiarism) {
                showBusy(progress, "Checking code similarity...");
                checkPlagiarism(run, scores.getParent());
            }

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Jt.sessionState().put("grading-error", "Grading interrupted. Previously saved results remain available.");

        } catch (IOException e) {
            Jt.sessionState().put("grading-error", "Grading failed: " + e.getMessage());
        }
    }

    private static void showBusy(JtContainer progress, String message) {
        Jt.html("<p role='status'><strong>" + escapeHtml(message) + "</strong></p>").use(progress);
    }

    private static String configuredTesterSuffix() throws IOException {
        Properties settings = new Properties();
        try (var reader = Files.newBufferedReader(CONFIG, StandardCharsets.UTF_8)) {
            settings.load(reader);
        }
        return settings.getProperty("tester.suffix", "Tester.java").trim();
    }

    static boolean containsTesterSource(List<JtUploadedFile> testers, String suffix) {
        return !suffix.isBlank() && testers.stream().anyMatch(tester ->
                tester.filename() != null && tester.filename().endsWith(suffix));
    }

    // AI-assisted with Codex: completed results survive every Javelit widget rerun.
    private static void showSavedRuns() {
        try {
            TypedMap state = Jt.sessionState();
            String latest = state.getString("latest-run", "");
            List<String> runs = savedRuns(ROOT, CONFIG, latest);
            if (runs.isEmpty()) {
                Jt.info("Run batch grading to generate your CSV reports. Existing completed runs also appear here.")
                        .use();
                showOptionalScoresheet(null);
                return;
            }
            String runKey = "saved-run-" + latest;
            String selected = statefulSelectbox("Saved grading run", runs, runKey)
                    .formatFunction(value -> Path.of(value).startsWith(ROOT)
                            ? ROOT.relativize(Path.of(value)).toString() : value)
                    .key(runKey).use();
            if (selected == null) {
                return;
            }
            Path folder = Path.of(selected);
            List<Report> reports = generatedCsvReports(folder);
            showGeneratedCsvReports(reports);
            Report scores = reports.get(0);
            if (scores.previewAvailable()) {
                Jt.subheader("Marks overview").use();
                Jt.html(scoresTable(scores.content())).width("stretch").use();
            }
            if (scores.available() && !scores.previewAvailable()) {
                Jt.info(scores.previewNotice()).use();
            }
            if (selected.equals(latest) && !state.getString("backend-log", "").isEmpty()) {
                var details = Jt.expander("Backend output").use();
                Jt.code(state.getString("backend-log")).language("text").wrapLines(true).use(details);
            }
            showOptionalScoresheet(folder);
            showSavedPlagiarism(folder);
            if (scores.previewAvailable()) {
                showAiReview(folder, scores.content());
            }
        } catch (IOException | IllegalArgumentException e) {
            Jt.error("Could not open saved results: " + e.getMessage()).use();
        }
    }

    private static void showGeneratedCsvReports(List<Report> reports) {
        Jt.subheader("CSV reports").use();
        Jt.text("Download the reports saved automatically for the selected grading run.")
                .use();
        var columns = Jt.columns(2).key("csv-report-columns").use();
        for (int i = 0; i < reports.size(); i++) {
            Report report = reports.get(i);
            JtContainer column = columns.col(i % 2);
            Jt.text(report.description()).use(column);
            if (!report.available()) {
                Jt.warning(report.filename() + ": " + report.error()).use(column);
                continue;
            }
            try {
                Jt.html(reportDownloadLink(report)).use(column);
            } catch (IOException e) {
                Jt.warning("Could not prepare " + report.filename() + ": " + e.getMessage()).use(column);
            }
        }
    }

    private static void checkPlagiarism(Path uploadRun, Path savedRun) {
        String errorKey = "plagiarism-error-" + savedRun.toAbsolutePath().normalize();
        Jt.sessionState().remove(errorKey);
        try {
            String log = runJavaCommand("plagiarism.PlagiarismJob",
                    List.of(CONFIG.toString(), uploadRun.resolve("arranged").toString()),
                    uploadRun.resolve("plagiarism.log"), 120);
            Path report = reportFolder(log).toAbsolutePath().normalize();
            if (!Files.isRegularFile(report.resolve("pairs.csv")) || !Files.isRegularFile(report.resolve("index.html"))) {
                throw new IOException("The plagiarism job did not save a complete report.");
            }
            Files.writeString(uploadRun.resolve("plagiarism-report.txt"), report.toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            Jt.sessionState().put(errorKey, "The plagiarism check could not be completed. Saved grades are available. "
                    + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Jt.sessionState().put(errorKey, "The plagiarism check was interrupted. Saved grades are available.");
        }
    }

    private static void showSavedPlagiarism(Path savedRun) {
        String error = Jt.sessionState().getString("plagiarism-error-" + savedRun.toAbsolutePath().normalize(), "");
        if (!error.isBlank()) {
            Jt.warning(error).use();
        }
        Path results = savedRun.toAbsolutePath().normalize().getParent();
        Path uploadRun = results == null ? null : results.getParent();
        if (uploadRun == null || !uploadRun.startsWith(OUTPUT) || !results.getFileName().toString().equals("results")) {
            return;
        }
        Path marker = uploadRun.resolve("plagiarism-report.txt");
        if (!Files.isRegularFile(marker)) {
            return;
        }
        Jt.subheader("Plagiarism Check").use();
        try {
            Path report = Path.of(readBounded(marker).trim());
            var flagged = flaggedPairsTable(readBounded(report.resolve("pairs.csv")));
            if (flagged.rowCount() == 0) {
                Jt.info("No pair reached the configured similarity threshold. This does not establish originality.").use();
            } else {
                Jt.warning(flagged.rowCount() + " pair(s) reached the similarity threshold. Compare their code "
                        + "before drawing conclusions; marks have not changed.").use();
                Jt.table(flagged).use();
            }
            Jt.html(reportLink(report)).use();
        } catch (IOException | IllegalArgumentException e) {
            Jt.warning("The saved plagiarism report is unavailable: " + e.getMessage()).use();
        }
    }

    static Path reportFolder(String log) throws IOException {
        String folder = lineValue(log, "Report: ");
        if (folder.isBlank()) {
            throw new IOException("The plagiarism job did not say where it wrote its report.");
        }
        return Path.of(folder.trim());
    }

    static tech.tablesaw.api.Table flaggedPairsTable(String csv) {
        List<List<String>> rows = parseCsv(csv);
        List<String> required = List.of("question", "student_a", "student_b", "similarity", "overlap", "flagged");
        if (rows.isEmpty() || !rows.get(0).containsAll(required)) {
            throw new IllegalArgumentException("The plagiarism report is missing required columns.");
        }
        List<String> header = rows.get(0);
        List<String> labels = List.of("Question", "Student A", "Student B", "Similarity", "Overlap");
        var table = tech.tablesaw.api.Table.create();
        for (String label : labels) {
            table.addColumns(tech.tablesaw.api.StringColumn.create(label));
        }
        for (List<String> row : rows.subList(1, rows.size())) {
            if (row.size() <= header.indexOf("flagged") || !row.get(header.indexOf("flagged")).equals("true")) {
                continue;
            }
            for (int i = 0; i < labels.size(); i++) {
                int column = header.indexOf(required.get(i));
                table.stringColumn(i).append(column < row.size() ? row.get(column) : "");
            }
        }
        return table;
    }

    static List<Report> generatedCsvReports(Path run) {
        return ReportFiles.list(run);
    }

    private static void showOptionalScoresheet(Path run) {
        TypedMap state = Jt.sessionState();
        JtContainer container = Jt.expander("Optional: export using an existing course scoresheet")
                .expanded(state.getBoolean("scoresheet-export-active", false)).key("optional-course-export").use();
        JtUploadedFile template = scoresheetTemplateUpload(container);
        String automaticRun = state.getString("scoresheet-auto-run", "");
        state.remove("scoresheet-auto-run");
        if (run == null) {
            Jt.info("You can upload a template now. Its completed copy becomes available after batch grading.")
                    .use(container);
            return;
        }
        if (template != null && run.toAbsolutePath().normalize().toString().equals(automaticRun)) {
            fillCourseScoresheet(run, template);
        }
        showCourseScoresheet(run, template, container);
    }

    private static void showCourseScoresheet(Path run, JtUploadedFile template, JtContainer container) {
        if (template == null) {
            Jt.info("Upload a template here to place final marks into its existing student rows.").use(container);
            return;
        }
        TypedMap state = Jt.sessionState();
        String selection = scoresheetSelectionKey(run, template.filename(), template.content());
        if (!selection.equals(state.getString("scoresheet-selection", ""))) {
            clearScoresheetState(state);
            state.put("scoresheet-selection", selection);
        }
        Jt.text("Uses the entire selected run. Unmatched roster rows retain their existing marks; review any "
                + "warnings before importing the completed CSV.").use(container);
        if (Jt.button("Fill course scoresheet for selected run").key("fill-course-scoresheet").use(container)) {
            fillCourseScoresheet(run, template);
        }
        String error = state.getString("scoresheet-error", "");
        if (!error.isEmpty()) {
            Jt.error("Course scoresheet export failed. Saved grading results remain available. "
                    + "Correct the template or choose another run, then retry.").use(container);
            Jt.code(error).language("text").wrapLines(true).height(320).use(container);
        }
        String csv = state.getString("scoresheet-csv", "");
        if (!csv.isEmpty()) {
            Jt.success("Course scoresheet prepared for the selected run. Review the export details before importing it.")
                    .use(container);
            Jt.code(state.getString("scoresheet-log", "")).language("text").wrapLines(true).height(320).use(container);
            try {
                Jt.html(sessionDownloadLink(csv, "course-scoresheet.csv", "text/csv")).use(container);
            } catch (IOException e) {
                Jt.error("Could not prepare course scoresheet download: " + e.getMessage()).use(container);
            }
        }
    }

    // AI-assisted with Codex: export failure is independent of grading and must never leave an old download visible.
    private static void fillCourseScoresheet(Path run, JtUploadedFile template) {
        TypedMap state = Jt.sessionState();
        clearScoresheetState(state);
        state.put("scoresheet-selection", scoresheetSelectionKey(run, template.filename(), template.content()));
        try {
            CourseScoresheet exported = exportCourseScoresheet(run, template.filename(), template.content());
            state.put("scoresheet-csv", exported.csv());
            state.put("scoresheet-log", exported.log());
        } catch (IOException e) {
            state.put("scoresheet-error", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            state.put("scoresheet-error", "Course scoresheet export interrupted. Retry from this saved run.");
        }
    }

    private static void clearScoresheetState(TypedMap state) {
        state.remove("scoresheet-csv");
        state.remove("scoresheet-log");
        state.remove("scoresheet-error");
        // The displayed export is cleared; previously issued links expire automatically.
        state.remove("download-course-scoresheet.csv");
    }

    private static void showAiReview(Path folder, String csv) {
        Jt.header("AI Review Assistant").use();
        Jt.text("Draft student feedback, review class patterns, or suggest additional tests. "
                + "AI reports are advisory and do not change marks. Review every suggestion before sharing or using it.").use();
        List<String> reviewTypes = List.of("Class review", "Student feedback", "Test ideas");
        String taskLabel = statefulSelectbox("Review type", reviewTypes, "ai-task").use();
        String mode = switch (taskLabel == null ? "Class review" : taskLabel) {
            case "Student feedback" -> "student";
            case "Test ideas" -> "tests";
            default -> "class";
        };
        String student = "";
        if (mode.equals("student")) {
            List<String> students = studentNames(csv);
            if (students.isEmpty()) {
                Jt.info("This run has no student records to review.").use();
                return;
            }
            String studentKey = "ai-student-" + folder;
            student = statefulSelectbox("Student", students, studentKey).use();
            if (student == null) {
                return;
            }
        }
        String context = Jt.textArea("Assessment context (optional)")
                .help("Describe expected behaviour, learning goals, and edge cases. Do not paste credentials or personal data.")
                .maxChars(6000).key("ai-context").use();
        if (context == null) {
            context = "";
        }
        TypedMap state = Jt.sessionState();
        String selection = selectionKey(folder, mode, student, context);
        if (!selection.equals(state.getString("ai-selection", ""))) {
            state.put("ai-selection", selection);
            state.remove("ai-preview");
            state.remove("ai-hash");
            state.remove("ai-error");
            state.remove("ai-report");
        }
        Jt.text("Preview is local and needs no API key. Generate sends the displayed input to the configured AI provider; "
                + "usage limits and any charges depend on your provider account. "
                + "Credentials are read only from the server environment.").use();
        if (Jt.button("Preview AI input").key("ai-preview-button").use()) {
            state.remove("ai-error");
            state.remove("ai-preview");
            state.remove("ai-hash");
            try {
                String preview = runAi(folder, mode, student, context, null);
                String hash = lineValue(preview, "Preview hash: ");
                if (!hash.matches("[0-9a-f]{64}")) {
                    throw new IOException("The backend did not return a valid preview. Compile the latest backend and retry.");
                }
                state.put("ai-preview", preview);
                state.put("ai-hash", hash);
            } catch (IOException e) {
                state.put("ai-error", e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                state.put("ai-error", "AI preview interrupted.");
            }
        }
        String preview = state.getString("ai-preview", "");
        if (!preview.isEmpty()) {
            Jt.subheader("Input to review before sending").use();
            Jt.code(preview).language("text").wrapLines(true).height(360).use();
        }
        if (Jt.button("Generate AI report").disabled(preview.isEmpty()).key("ai-generate-button").use()) {
            state.remove("ai-error");
            try {
                state.put("ai-report", runAi(folder, mode, student, context, state.getString("ai-hash")));
            } catch (IOException e) {
                state.put("ai-error", e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                state.put("ai-error", "AI generation interrupted. Saved grades remain available.");
            }
        }
        String error = state.getString("ai-error", "");
        if (!error.isEmpty()) {
            Jt.error(error).use();
        }
        String report = state.getString("ai-report", "");
        if (!report.isEmpty()) {
            Jt.subheader("Generated report — instructor review required").use();
            Jt.code(report).language("text").wrapLines(true).use();
            try {
                Jt.html(sessionDownloadLink(report, "ai-review.txt", "text/plain")).use();
            } catch (IOException e) {
                Jt.error("Could not prepare report download: " + e.getMessage()).use();
            }
        }
        showAiHistory(folder);
    }

    private static void showAiHistory(Path run) {
        try {
            List<String> reports = savedAiReports(run);
            if (reports.isEmpty()) {
                return;
            }
            Jt.subheader("Saved AI reports").use();
            String historyKey = "ai-history-" + run;
            String selected = statefulSelectbox("Previously saved report", reports, historyKey)
                    .formatFunction(value -> Path.of(value).getParent().getFileName().toString())
                    .key(historyKey).use();
            if (selected != null) {
                String text = readAiReport(Path.of(selected));
                var details = Jt.expander("Open saved report").use();
                Jt.code(text).language("text").wrapLines(true).use(details);
                Jt.html(sessionDownloadLink(text, "ai-review.txt", "text/plain")).use();
            }
        } catch (IOException e) {
            Jt.error("Could not read AI report history: " + e.getMessage()).use();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Jt.error("Reading AI report history was interrupted.").use();
        }
    }

    static String selectionKey(Path run, String mode, String student, String context) {
        return run.toAbsolutePath().normalize() + "\u0000" + mode + "\u0000" + student + "\u0000" + context;
    }

    // Javelit renders the configured index when rebuilding a selectbox, independently of its saved return value.
    static io.javelit.components.input.SelectBoxComponent.Builder<String> statefulSelectbox(
            String label, List<String> options, String key) {
        int index = Math.max(0, options.indexOf(Jt.componentsState().getString(key, "")));
        // Discard superseded index variants so returning to an earlier option cannot revive its stale value.
        return Jt.selectbox(label, options).index(index).key(key).noPersist();
    }

    static List<String> savedRuns(Path root, Path configuration, String latest) throws IOException {
        Properties settings = new Properties();
        try (var reader = Files.newBufferedReader(configuration, StandardCharsets.UTF_8)) {
            settings.load(reader);
        }
        Path configured = root.resolve(settings.getProperty("results.dir", "output/results")).normalize();
        LinkedHashSet<String> runs = new LinkedHashSet<>();
        if (!latest.isBlank() && isRun(Path.of(latest))) {
            runs.add(Path.of(latest).toAbsolutePath().normalize().toString());
        }
        addRuns(configured, runs);
        Path uiRuns = root.resolve("output/ui-runs");
        if (Files.isDirectory(uiRuns)) {
            try (var paths = Files.list(uiRuns)) {
                for (Path uiRun : paths.filter(Files::isDirectory).sorted(Comparator.reverseOrder()).toList()) {
                    addRuns(uiRun.resolve("results"), runs);
                }
            }
        }
        return List.copyOf(runs);
    }

    private static void addRuns(Path results, LinkedHashSet<String> runs) throws IOException {
        if (Files.isDirectory(results)) {
            try (var paths = Files.list(results)) {
                paths.filter(App::isRun).sorted(Comparator.reverseOrder())
                        .forEach(path -> runs.add(path.toAbsolutePath().normalize().toString()));
            }
        }
    }

    private static boolean isRun(Path path) {
        return !path.getFileName().toString().startsWith(".")
                && Files.isRegularFile(path.resolve("run.properties"))
                && Files.isRegularFile(path.resolve("scores.csv"))
                && Files.isRegularFile(path.resolve("parts.csv"));
    }

    static List<String> savedAiReports(Path run) throws IOException {
        Path base = run.toAbsolutePath().normalize().getParent()
                .resolve(".ai-reviews").resolve(run.getFileName());
        if (!Files.isDirectory(base) || Files.isSymbolicLink(base) || Files.isSymbolicLink(base.getParent())) {
            return List.of();
        }
        try (var paths = Files.list(base)) {
            return paths.filter(path -> Files.isDirectory(path) && !Files.isSymbolicLink(path))
                    .filter(path -> !path.getFileName().toString().startsWith("."))
                    .map(path -> path.resolve("report.txt"))
                    .filter(path -> Files.isRegularFile(path) && !Files.isSymbolicLink(path))
                    .sorted(Comparator.reverseOrder()).map(Path::toString).toList();
        }
    }

    static List<String> studentNames(String csv) {
        List<List<String>> rows = parseCsv(csv);
        if (rows.isEmpty()) {
            return List.of();
        }
        int legacy = rows.get(0).indexOf("username");
        int column = legacy >= 0 ? legacy : rows.get(0).indexOf("Username");
        if (column < 0) {
            return List.of();
        }
        return rows.stream().skip(1).filter(row -> row.size() > column)
                .map(row -> row.get(column))
                .map(value -> legacy < 0 && value.startsWith("#") ? value.substring(1) : value)
                .filter(value -> !value.isBlank()).distinct().sorted().toList();
    }

    static void validateScoresheetTemplate(String filename, byte[] templateBytes) throws IOException {
        if (filename == null || !filename.toLowerCase(Locale.ROOT).endsWith(".csv")) {
            throw new IOException("The template must be a .csv file.");
        }
        if (templateBytes == null || templateBytes.length == 0) {
            throw new IOException("The template is empty.");
        }
        if (templateBytes.length > MAX_TEXT_BYTES) {
            throw new IOException("The template exceeds the 2 MiB upload limit.");
        }
    }

    static String scoresheetSelectionKey(Path run, String filename, byte[] templateBytes) {
        try {
            String digest = Base64.getUrlEncoder().withoutPadding().encodeToString(
                    java.security.MessageDigest.getInstance("SHA-256").digest(templateBytes));
            return run.toAbsolutePath().normalize() + "\u0000" + filename + "\u0000" + digest;
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static List<String> scoresheetArguments(Path run, Path template, Path destination) {
        return List.of("export-scoresheet", destination.toAbsolutePath().normalize().toString(),
                "--run", run.toAbsolutePath().normalize().toString(),
                "--template", template.toAbsolutePath().normalize().toString());
    }

    // AI-assisted with Codex: the existing exporter owns matching, totals, validation and protected-path checks.
    static CourseScoresheet exportCourseScoresheet(Path savedRun, String filename, byte[] templateBytes)
            throws IOException, InterruptedException {
        validateScoresheetTemplate(filename, templateBytes);
        byte[] snapshot = templateBytes.clone();
        Path scratch = Files.createTempDirectory(
                Files.createDirectories(ROOT.resolve("output/ui-scoresheets")), "export-");
        Path template = scratch.resolve("template.csv");
        Path destination = scratch.resolve("course-scoresheet.csv");
        Path logFile = scratch.resolve("export.log");
        Throwable failure = null;
        try {
            Files.write(template, snapshot);
            String log = runBackendCommand(scoresheetArguments(savedRun, template, destination), logFile, 30);
            return new CourseScoresheet(readBounded(destination), log);
        } catch (IOException | InterruptedException | RuntimeException | Error e) {
            failure = e;
            throw e;
        } finally {
            cleanupScoresheetFiles(failure, template, destination, logFile, scratch);
        }
    }

    // AI-assisted with Codex: one locked file must not skip other cleanup or hide the original interruption.
    static void cleanupScoresheetFiles(Throwable primaryFailure, Path... paths) throws IOException {
        IOException cleanupFailure = null;
        for (Path path : paths) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException | RuntimeException e) {
                IOException failure = e instanceof IOException io ? io : new IOException("Could not remove " + path, e);
                if (cleanupFailure == null) {
                    cleanupFailure = failure;
                } else {
                    cleanupFailure.addSuppressed(failure);
                }
            }
        }
        if (cleanupFailure != null) {
            if (primaryFailure != null) {
                primaryFailure.addSuppressed(cleanupFailure);
            } else {
                throw cleanupFailure;
            }
        }
    }

    record CourseScoresheet(String csv, String log) { }

    private static String runAi(Path savedRun, String mode, String student, String context, String hash)
            throws IOException, InterruptedException {
        Path scratch = Files.createDirectories(ROOT.resolve("output/ui-ai"));
        Path contextFile = Files.createTempFile(scratch, "context-", ".txt");
        Path logFile = Files.createTempFile(scratch, "response-", ".txt");
        try {
            Files.writeString(contextFile, context, StandardCharsets.UTF_8);
            List<String> arguments = aiArguments(savedRun, mode, student, contextFile, hash);
            return runBackendCommand(arguments, logFile, 200);
        } finally {
            Files.deleteIfExists(contextFile);
            Files.deleteIfExists(logFile);
        }
    }

    private static String readAiReport(Path report) throws IOException, InterruptedException {
        Path scratch = Files.createDirectories(ROOT.resolve("output/ui-ai"));
        Path logFile = Files.createTempFile(scratch, "history-", ".txt");
        try {
            return runBackendCommand(List.of("ai-report", report.toString()), logFile, 30);
        } finally {
            Files.deleteIfExists(logFile);
        }
    }

    static List<String> aiArguments(Path run, String mode, String student, Path contextFile, String previewHash) {
        List<String> arguments = new ArrayList<>(List.of("ai-review", "--run", run.toString(),
                "--mode", mode, "--context-file", contextFile.toString()));
        if (mode.equals("student")) {
            arguments.add("--student=" + student);
        }
        if (previewHash != null) {
            arguments.addAll(List.of("--generate", "--preview-hash", previewHash));
        }
        return List.copyOf(arguments);
    }

    static String lineValue(String text, String prefix) {
        return text.lines().filter(line -> line.startsWith(prefix)).reduce((first, last) -> last)
                .map(line -> line.substring(prefix.length()).trim()).orElse("");
    }

    static String readBounded(Path file) throws IOException {
        return ReportFiles.readBounded(file);
    }

    private static void saveFiles(List<JtUploadedFile> uploads, Path directory)
            throws IOException {
        Path target = directory.toAbsolutePath().normalize();

        for (JtUploadedFile upload : uploads) {
            String name = upload.filename();
            if (name == null || name.isBlank()) {
                throw new IOException("An uploaded file has no filename.");
            }

            Path output = target.resolve(name.replace('\\', '/')).normalize();
            if (!output.startsWith(target) || output.equals(target)) {
                throw new IOException("Invalid upload path: " + name);
            }
            if (Files.exists(output)) {
                throw new IOException("Duplicate upload: " + name);
            }

            Files.createDirectories(output.getParent());
            Files.write(output, upload.content());
        }
    }

    private static String runBackend(Path submissions, Path testers, Path results, Path run)
            throws IOException, InterruptedException {
        return BACKEND.grade(submissions, testers, results, run.resolve("backend.log"));
    }

    private static String runBackendCommand(List<String> arguments, Path logFile, long timeoutSeconds)
            throws IOException, InterruptedException {
        List<String> options = new ArrayList<>(List.of("--config", CONFIG.toString()));
        options.addAll(arguments);
        return runJavaCommand("Main", options, logFile, timeoutSeconds);
    }

    private static String runJavaCommand(String mainClass, List<String> arguments, Path logFile, long timeoutSeconds)
            throws IOException, InterruptedException {
        return BACKEND.command(mainClass, arguments, logFile, timeoutSeconds);
    }

    static void stopBackendAfterInterruption(Process process, InterruptedException interruption) {
        BackendRunner.stopAfterInterruption(process, interruption);
    }

    private static Path findScores(Path results) throws IOException {
        if (!Files.isDirectory(results)) {
            throw new IOException("Results directory was not created.");
        }
        try (var paths = Files.walk(results)) {
            List<Path> files = paths
                    .filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().equals("scores.csv"))
                    .toList();

            if (files.size() != 1) {
                throw new IOException("Expected exactly one completed scores.csv file; found " + files.size() + ".");
            }

            return files.get(0);
        }
    }

    static String scoresTable(String csv) {
        List<List<String>> rows = parseCsv(csv);
        if (rows.isEmpty()) {
            return "<p>No results available.</p>";
        }

        List<String> header = rows.get(0);
        List<Integer> columns = new ArrayList<>();
        columns.add(columnIndex(header, "username", "Username"));
        for (String identity : List.of("Last Name", "First Name", "Email")) {
            if (header.contains(identity)) {
                columns.add(header.indexOf(identity));
            }
        }

        for (int i = 0; i < header.size(); i++) {
            if (header.get(i).endsWith(" total")) {
                columns.add(i);
            }
        }

        columns.add(columnIndex(header, "total", "Calculated Final Grade Numerator"));
        columns.add(columnIndex(header, "max", "Calculated Final Grade Denominator"));
        if (header.contains("percent")) {
            columns.add(header.indexOf("percent"));
        }
        int flagsColumn = header.indexOf("flags");
        columns.add(flagsColumn);
        int statusColumn = header.indexOf("status");
        if (statusColumn < 0 || columns.stream().anyMatch(index -> index < 0)) {
            return "<p>Scores file is missing a required column.</p>";
        }

        StringBuilder html = new StringBuilder(
                "<div style='overflow:auto;max-height:320px'><table "
                        + "style='border-collapse:collapse;width:100%'>");

        for (int i = 0; i < rows.size(); i++) {
            String tag = i == 0 ? "th" : "td";
            html.append("<tr>");

            List<String> cells = rows.get(i);
            boolean needsReview = i > 0 && statusColumn < cells.size()
                    && cells.get(statusColumn).equals("REVIEW");
            for (int column : columns) {
                String cell = column < cells.size() ? cells.get(column) : "";
                String style = "padding:8px;border:1px solid #ccc"
                        + (needsReview && column == flagsColumn
                                ? ";background-color:#fecaca;color:#991b1b"
                                : "");
                if (column == flagsColumn) {
                    cell = escapeHtml(cell).replace("\r\n", "<br>")
                            .replace("\n", "<br>").replace("\r", "<br>");
                } else {
                    cell = escapeHtml(cell);
                }
                html.append("<").append(tag)
                        .append(" style='").append(style).append("'>")
                        .append(cell)
                        .append("</").append(tag).append(">");
            }

            html.append("</tr>");
        }

        return html.append("</table></div>").toString();
    }

    private static int columnIndex(List<String> header, String current, String alternative) {
        int index = header.indexOf(current);
        return index >= 0 ? index : header.indexOf(alternative);
    }

    private static List<List<String>> parseCsv(String csv) {
        // Reverse spreadsheet guards only when displaying or selecting identities.
        return CsvCodec.parse(csv).stream()
                .map(row -> row.stream().map(App::unescapeFormula).toList()).toList();
    }

    private static String unescapeFormula(String value) {
        return value.length() > 1 && value.charAt(0) == '\''
                && ("=+-@".indexOf(value.charAt(1)) >= 0 || value.charAt(1) == '\'')
                ? value.substring(1) : value;
    }

    private static String escapeHtml(String value) {
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    private static String sessionDownloadLink(String content, String filename, String contentType) throws IOException {
        return DOWNLOADS.textLink(content, filename, contentType);
    }

    static String downloadLink(String content, String filename, String contentType) throws IOException {
        return DOWNLOADS.textLink(content, filename, contentType);
    }

    static String reportDownloadLink(Report report) throws IOException {
        return DOWNLOADS.fileLink(report);
    }

    static String reportLink(Path folder) throws IOException {
        return DOWNLOADS.reportLink(folder);
    }

    static void stopDownloads() {
        DOWNLOADS.close();
    }
}

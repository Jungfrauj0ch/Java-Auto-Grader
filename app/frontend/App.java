//DEPS io.javelit:javelit:0.86.0

import analytics.ClassAnalytics;
import analytics.ItemAnalytics;
import analytics.Statistics;
import analytics.TestCaseStat;
import io.javelit.components.media.FileUploaderComponent.MultipleFiles;
import io.javelit.core.*;
import io.javelit.datastructure.TypedMap;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import marking.GradeStatus;
import marking.StudentDetails;
import ui.javelit.*;
import ui.javelit.CourseScoresheetExporter.CourseScoresheet;
import ui.javelit.ReportFiles.Report;

import static ui.javelit.CourseScoresheetExporter.*;
import static ui.javelit.SavedRunCatalog.*;
import static ui.javelit.ScoreTable.*;

/** Javelit pages and session state; filesystem, CSV and export work lives in ui.javelit services. */
public final class App {

    private static final Path ROOT = Path.of("").toAbsolutePath();
    private static final Path CLASSES = ROOT.resolve(System.getProperty("autograder.classes", "app/backend/classes"));
    private static final Path CONFIG = ROOT.resolve(
            System.getProperty("autograder.config", "app/backend/config/app.properties"));
    private static final FrontendSettings SETTINGS = FrontendSettings.load(ROOT, CONFIG);
    private static final Path OUTPUT = SETTINGS.runsDirectory();
    private static final BackendRunner BACKEND = new BackendRunner(ROOT, CLASSES, CONFIG);
    private static final CourseScoresheetExporter SCORESHEETS = new CourseScoresheetExporter(
            BACKEND, SETTINGS.scoresheetDirectory(), SETTINGS.commandTimeoutSeconds());
    private static final ReportDownloads DOWNLOADS = new ReportDownloads();

    // Dashboard chart colours, checked for colour-blind separation: blue for results, red only
    // for marks below the pass mark or sub-questions that could not be graded normally.
    private static final String CHART_BLUE = "#2a78d6";
    private static final String CHART_RED = "#d03b3b";
    private static final String CHART_TEXT = "#52514e";
    private static final String CHART_MUTED = "#898781";
    private static final String CHART_GRID = "#e1e0d9";
    private static final String CHART_AXIS = "#c3c2b7";
    private static final com.fasterxml.jackson.databind.ObjectMapper CHART_JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();
    private static final java.time.format.DateTimeFormatter RUN_ID =
            java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final java.time.format.DateTimeFormatter RUN_LABEL =
            java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm:ss", Locale.ENGLISH);

    private App() {
    }

    public static void main(String[] args) {
        // Apply changes before navigation establishes the page context and renders its widgets.
        TypedMap state = Jt.sessionState();
        TypedMap history = inputHistory(state);
        if (Boolean.TRUE.equals(state.remove("restore-grading-inputs"))) {
            TypedMap current = currentInputs(history);
            Jt.setComponentState("submission-files", selectedUploads(current, "submissions"));
            Jt.setComponentState("tester-files", selectedUploads(current, "testers"));
            Jt.setComponentState("include-similarity", current.getBoolean("similarity"));
        }
        if (Boolean.TRUE.equals(state.remove("cancel-scoresheet"))) {
            Jt.setComponentState("course-template-initial", List.of());
            clearScoresheetState(state);
            clearState(state, "scoresheet-selection", "scoresheet-auto-run");
            state.put("scoresheet-export-active", false);
        }
        GradingTask task = (GradingTask) state.get("grading-task");
        collectGradingResult(state, task);
        Jt.header("Java Auto-Grader").use(Jt.SIDEBAR);
        Jt.text("Grade a new batch, see how the class did, or revisit past gradings.").use(Jt.SIDEBAR);
        if (task != null && !task.done()) {
            Jt.info(task.message() + " Open Run grading to check progress or cancel.").use(Jt.SIDEBAR);
        }
        Jt.navigation(
                Jt.page("/new-grading", App::showNewGrading).title("Run grading").home(),
                Jt.page("/dashboard", App::showDashboard).title("Dashboard"),
                Jt.page("/saved-results", App::showSavedRuns).title("Past gradings"))
                .use().run();
    }

    private static void showNewGrading() {
        TypedMap state = Jt.sessionState();
        GradingTask task = (GradingTask) state.get("grading-task");
        boolean busy = task != null && !task.done();
        // Completion can occur between main's collection and this page render.
        if (!busy) collectGradingResult(state, task);
        TypedMap history = inputHistory(state);
        TypedMap current = currentInputs(history);
        Jt.title("Run grading").use();
        Jt.text("Choose both folders, then run to see score output").use();
        var columns = Jt.columns(2).use();

        Jt.subheader("Upload student submissions").width("stretch").use(columns.col(0));
        List<JtUploadedFile> submissions = busy ? selectedUploads(current, "submissions") : Jt.fileUploader("Student Submissions")
                .key("submission-files")
                .acceptMultipleFiles(MultipleFiles.DIRECTORY)
                .use(columns.col(0));
        showUploadTotal(submissions, "submission", columns.col(0));

        Jt.subheader("Upload grading tests").width("stretch").use(columns.col(1));
        List<JtUploadedFile> testers = busy ? selectedUploads(current, "testers") : Jt.fileUploader("Tester Files")
                .key("tester-files")
                .acceptMultipleFiles(MultipleFiles.DIRECTORY)
                .use(columns.col(1));
        showUploadTotal(testers, "tester", columns.col(1));

        Jt.subheader("Step 3: Run grading").width("stretch").use();
        boolean checkPlagiarism = busy ? current.getBoolean("similarity") : Jt.toggle("Check plagiarism").value(SETTINGS.checkPlagiarism())
                .key("include-similarity")
                .help("After grading, compare students' code for each question. Similarity needs instructor review.")
                .use();
        Map<String, Object> selection = inputSnapshot(submissions, testers, checkPlagiarism);
        Deque<Map<String, Object>> undo = inputUndo(history);
        if (!selection.equals(history.get("current"))) {
            undo.push(Map.copyOf(current));
            if (undo.size() > 10) undo.removeLast();
            history.put("current", selection);
        }
        boolean hasFolders = !submissions.isEmpty() && !testers.isEmpty();
        boolean validTesters = testers.isEmpty() || containsTesterSource(testers, SETTINGS.testerSuffix());
        boolean ready = hasFolders && validTesters;
        if (!hasFolders) {
            Jt.info(submissions.isEmpty() && testers.isEmpty()
                    ? "Choose the student submissions folder and the grading tests folder above."
                    : submissions.isEmpty() ? "Choose the student submissions folder above to continue."
                    : "Choose the tester files folder under Upload grading tests to continue.").use();
        }
        if (!validTesters) {
            showError("No tester Java files were found.", "Choose the folder containing files ending in "
                    + SETTINGS.testerSuffix() + " under Upload grading tests.", null, JtContainer.MAIN);
        }

        // Keep the primary action first; selection history never changes saved marks.
        if (Jt.button("Run Batch Grading").type("primary").disabled(!ready || busy).key("run-grading").use()) {
            startGrading(submissions, testers, checkPlagiarism);
            Jt.rerun();
        }
        if (!busy) {
            if (Jt.button("Cancel grading").key("undo-grading-inputs").disabled(undo.isEmpty()).use()) {
                history.put("current", undo.pop());
                state.put("restore-grading-inputs", true);
                Jt.rerun();
            }
        }
        if (busy) {
            showBusy(task.message());
            if (Jt.button("Cancel grading").key("cancel-grading").disabled(task.cancellationRequested()).use()) {
                task.cancel();
                Jt.rerun();
            }
            new GradingStatusUpdate.Builder().key("grading-status-update").noPersist().use();
        }
        String gradingError = state.getString("grading-error", "");
        if (!gradingError.isEmpty()) {
            showError("Grading could not be completed.",
                    gradingRecovery(gradingError) + " Your previous saved marks are available in Past gradings.",
                    gradingError, JtContainer.MAIN);
            if (Jt.button("Retry grading with selected files").key("retry-grading").disabled(!ready || busy).use()) {
                startGrading(submissions, testers, checkPlagiarism);
                Jt.rerun();
            }
        }
        String notice = state.getString("grading-notice", "");
        if (!notice.isBlank()) {
            Jt.info(notice).use();
        }
        String latest = state.getString("latest-run", "");
        if (!latest.isBlank() && isRun(Path.of(latest))) {
            Jt.divider().use();
            boolean previous = busy || !gradingError.isEmpty() || (task != null && task.cancellationRequested() && task.result() == null);
            Jt.header(previous ? "Previously saved batch" : "Completed batch").use();
            if (previous) {
                Jt.info("These marks were saved before the current attempt. The current batch status is shown above.").use();
            } else {
                Jt.success("Grading is complete. These are the results of your most recent batch in this session.").use();
                Jt.pageLink("/dashboard").label("See how the class did on the Dashboard").use();
            }
            showRunResults(Path.of(latest));
        } else {
            Jt.info("No batch has been graded in this session. Previous marks are available under Past gradings.")
                    .use();
            showOptionalScoresheet(null, JtContainer.MAIN);
        }
    }

    private static void showUploadTotal(List<JtUploadedFile> files, String kind, JtContainer parent) {
        Jt.html("<span style=\"display:inline-block;padding:0.25rem 0.5rem;border-radius:4px;"
                + "background:#f1f5f9;color:#334155\">Total "
                + escapeHtml(kind) + " files selected: <strong>"
                + files.size() + "</strong></span>").width("content").use(parent);
    }

    private static Map<String, Object> inputSnapshot(List<JtUploadedFile> submissions, List<JtUploadedFile> testers,
            boolean similarity) {
        return Map.of("submissions", List.copyOf(submissions), "testers", List.copyOf(testers), "similarity", similarity);
    }

    @SuppressWarnings("unchecked")
    private static List<JtUploadedFile> selectedUploads(TypedMap values, String key) {
        return (List<JtUploadedFile>) values.getOrDefault(key, List.of());
    }

    @SuppressWarnings("unchecked")
    private static TypedMap currentInputs(TypedMap history) {
        return new TypedMap((Map<String, Object>) history.get("current"));
    }

    @SuppressWarnings("unchecked")
    private static Deque<Map<String, Object>> inputUndo(TypedMap history) {
        return (Deque<Map<String, Object>>) history.get("undo");
    }

    @SuppressWarnings("unchecked")
    private static TypedMap inputHistory(TypedMap state) {
        Object saved = state.get("grading-history");
        if (!(saved instanceof Map<?, ?> map) || !Integer.valueOf(1).equals(map.get("version"))) {
            // Recover old session objects after hot reload; persist only reload-independent data.
            TypedMap widgets = Jt.componentsState();
            Map<String, Object> data = new HashMap<>();
            data.put("version", 1);
            data.put("current", inputSnapshot(selectedUploads(widgets, "submission-files"),
                    selectedUploads(widgets, "tester-files"), widgets.getBoolean("include-similarity", SETTINGS.checkPlagiarism())));
            data.put("undo", new ArrayDeque<Map<String, Object>>());
            state.put("grading-history", data);
            state.remove("restore-grading-inputs");
            saved = data;
        }
        return new TypedMap((Map<String, Object>) saved);
    }

    /** A hidden Javelit component keeps a running batch up to date without a manual action. */
    static final class GradingStatusUpdate extends JtComponent<Long> {
        static final class Builder extends JtComponentBuilder<Long, GradingStatusUpdate, Builder> {
            @Override
            public GradingStatusUpdate build() { return new GradingStatusUpdate(this); }
        }

        private GradingStatusUpdate(Builder builder) { super(builder, 0L, null); }

        @Override
        protected String register() {
            return """
                    <script type="module">
                    if (!customElements.get('grading-status-update')) {
                        customElements.define('grading-status-update', class extends HTMLElement {
                            static get observedAttributes() { return ['tick']; }
                            connectedCallback() { this.schedule(); }
                            attributeChangedCallback() { if (this.isConnected) this.schedule(); }
                            disconnectedCallback() { clearTimeout(this.timer); }
                            schedule() {
                                clearTimeout(this.timer);
                                this.timer = setTimeout(() => {
                                    if (this.isConnected) {
                                        window.javelit.sendComponentUpdate(this.getAttribute('component-key'), Date.now());
                                    }
                                }, 1000);
                            }
                        });
                    }
                    </script>
                    """;
        }

        @Override
        protected String render() {
            return "<grading-status-update hidden aria-hidden=\"true\" component-key=\""
                    + escapeHtml(getInternalKey()) + "\" tick=\"" + currentValue + "\"></grading-status-update>";
        }

        @Override
        protected com.fasterxml.jackson.core.type.TypeReference<Long> getTypeReference() {
            return new com.fasterxml.jackson.core.type.TypeReference<>() {};
        }
    }

    private static void showError(String title, String solution, String details, JtContainer parent) {
        Jt.html("<div role=\"alert\" style=\"border:1px solid #b91c1c;border-left:4px solid #b91c1c;"
                + "border-radius:6px;padding:0.75rem 1rem;margin:0.5rem 0;background:#fef2f2;color:#991b1b\">"
                + "<strong>Error: " + escapeHtml(title) + "</strong><p style=\"margin:0.5rem 0 0\">"
                + escapeHtml(solution) + "</p></div>").width("stretch").use(parent);
        if (details != null && !details.isBlank()) {
            var diagnostic = Jt.expander("Technical details (for troubleshooting)")
                    .key("error-details-" + UUID.nameUUIDFromBytes((parent.frontendDataContainerField() + title)
                            .getBytes(StandardCharsets.UTF_8))).use(parent);
            Jt.code(details).language("text").wrapLines(true).height(240).use(diagnostic);
        }
    }

    static String gradingRecovery(String details) {
        if (details.contains("Compiled backend is missing")) {
            return "The grading service is not ready. Restart the app using run.bat (Windows) or run.sh, then try again.";
        }
        if (details.contains("Duplicate upload:") || details.contains("Invalid upload path:")
                || details.contains("has no filename")) {
            return "Some uploaded files have duplicate or unusable names. Check the filenames in both upload folders, "
                    + "choose the corrected folders, then retry.";
        }
        if (details.contains("AccessDenied") || details.contains("Access is denied") || details.contains("Permission denied")) {
            return "The app could not read or save a file. Close files open in other programs and check that the app's folder "
                    + "allows saving, then retry.";
        }
        return "The grading process stopped before it could finish. Check the selected folders above, then retry. "
                + "If it stops again, share the technical details below with the administrator.";
    }

    private static JtUploadedFile scoresheetTemplateUpload(JtContainer container) {
        TypedMap state = Jt.sessionState();
        Jt.text("Upload a course scoresheet CSV (max 2 MiB) to fill").use(container);
        var format = Jt.expander("Required course scoresheet format").key("scoresheet-format").use(container);
        Jt.text("Keep these column names in this order. Student usernames and maximum marks must match the selected grading run.")
                .use(format);
        Jt.code(String.join(",", report.scoresheet.ScoresheetTemplate.HEADER)).language("text").wrapLines(true).use(format);
        List<JtUploadedFile> uploads = Jt.fileUploader("Course scoresheet template")
                .type(List.of(".csv")).acceptMultipleFiles(MultipleFiles.FALSE)
                .help("One CSV file, up to 2 MiB. Use the supplied course format and matching student identifiers.")
                .key("course-template-initial").use(container);
        boolean hasUpload = uploads != null && !uploads.isEmpty();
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
            showError("This course scoresheet template cannot be used.",
                    e.getMessage() + " Replace it using Course scoresheet template above. You can still run grading.",
                    null, container);
            return null;
        }
    }

    private static void startGrading(List<JtUploadedFile> submissions, List<JtUploadedFile> testers, boolean similarity) {
        TypedMap state = Jt.sessionState();
        GradingTask previous = (GradingTask) state.get("grading-task");
        if (previous != null && !previous.done()) return;
        clearScoresheetState(state);
        clearState(state, "scoresheet-auto-run", "grading-error", "grading-notice");
        // Freeze the selection before handing work to a thread without a UI context.
        List<JtUploadedFile> selectedSubmissions = List.copyOf(submissions);
        List<JtUploadedFile> selectedTesters = List.copyOf(testers);
        state.put("grading-task", new GradingTask(progress -> grade(selectedSubmissions, selectedTesters, similarity, progress)));
    }

    private static void collectGradingResult(TypedMap state, GradingTask task) {
        if (task == null || !task.done() || state.get("collected-grading-task") == task) return;
        state.put("collected-grading-task", task);
        state.remove("grading-notice");
        GradingTask.Result result = task.result();
        if (result != null && result.run() != null) {
            String run = result.run().toAbsolutePath().normalize().toString();
            state.put("latest-run", run);
            state.put("backend-log", result.log());
            if (!task.cancellationRequested()) state.put("scoresheet-auto-run", run);
            state.remove("grading-error");
            if (!result.similarityError().isBlank()) {
                state.put("plagiarism-error-" + run, result.similarityError());
            }
        }
        if (task.cancellationRequested()) {
            state.put("grading-notice", result != null && result.run() != null
                    ? "The batch stopped after marks were saved. You can review those marks below."
                    : "Grading cancelled. Your selected files are kept so you can try again. Previous saved marks are available in Past gradings.");
        } else if (task.failure() != null) {
            state.put("grading-error", Objects.toString(task.failure().getMessage(), "The grading process stopped unexpectedly."));
        }
    }

    private static GradingTask.Result grade(List<JtUploadedFile> submissions, List<JtUploadedFile> testers,
            boolean checkPlagiarism, java.util.function.Consumer<String> progress) throws IOException, InterruptedException {
        Path resultsDir = null;
        String log = "";
        try {
            if (submissions.isEmpty() || testers.isEmpty()) {
                throw new IOException("Choose both submission files and tester files before grading.");
            }
            if (!containsTesterSource(testers, SETTINGS.testerSuffix())) {
                throw new IOException("No tester source files were found. Choose the folder containing your tester Java files.");
            }
            progress.accept("Preparing the uploaded files...");
            Path run = Files.createTempDirectory(
                    Files.createDirectories(OUTPUT),
                    "run-");

            Path submissionDir = Files.createDirectories(run.resolve("submissions"));
            Path testerDir = Files.createDirectories(
                    run.resolve("testers").resolve(SETTINGS.testerFolder()));

            saveFiles(submissions, submissionDir);
            saveFiles(testers, testerDir);

            progress.accept("Please wait Grading the uploaded submissions..");
            resultsDir = run.resolve("results");
            log = BACKEND.grade(submissionDir, testerDir, resultsDir, run.resolve("backend.log"));

            Path scores = findScores(resultsDir);
            String similarityError = "";
            if (checkPlagiarism) {
                progress.accept("Checking code similarity...");
                similarityError = checkPlagiarism(run);
            }
            return new GradingTask.Result(scores.getParent(), log, similarityError);
        } catch (InterruptedException e) {
            // Cancellation can race with publication. Keep any complete marks discoverable.
            Thread.interrupted();
            if (resultsDir != null) {
                try {
                    Path saved = findScores(resultsDir).getParent();
                    if (isRun(saved)) return new GradingTask.Result(saved, log,
                            "The batch was stopped. A code similarity report may not have been saved.");
                } catch (IOException ignored) {
                    // An interrupted batch is allowed to have no published scores.
                }
            }
            throw e;
        }
    }

    private static void showBusy(String message) {
        Jt.html("""
                <div role="status" aria-live="polite" aria-atomic="true"
                     style="display:flex;align-items:center;gap:0.75rem;padding:0.75rem 0">
                    <style>
                        .grading-spinner { width:1.25rem;height:1.25rem;flex-shrink:0;box-sizing:border-box;
                            border:3px solid #cbd5e1;border-top-color:#2563eb;border-radius:50%;
                            animation:grading-spin 0.8s linear infinite; }
                        @keyframes grading-spin { to { transform:rotate(360deg); } }
                        @media (prefers-reduced-motion:reduce) { .grading-spinner { animation:none; } }
                    </style>
                    <span class="grading-spinner" aria-hidden="true"></span>
                    <strong>""" + escapeHtml(message) + "</strong></div>")
                .width("stretch").use();
    }

    static boolean containsTesterSource(List<JtUploadedFile> testers, String suffix) {
        return !suffix.isBlank() && testers.stream().anyMatch(tester ->
                tester.filename() != null && tester.filename().endsWith(suffix));
    }

    private static void showSavedRuns() {
        Jt.title("Past gradings").use();
        Jt.text("Reopen a completed grading run. These marks were saved earlier; "
                + "your current uploads are not used here.").use();
        Jt.pageLink("/new-grading").label("Back to Run grading").use();
        try {
            TypedMap state = Jt.sessionState();
            String latest = state.getString("latest-run", "");
            List<String> runs = savedRuns(ROOT, CONFIG, latest);
            if (runs.isEmpty()) {
                Jt.info("No completed runs yet. Open Run grading to grade your first batch.").use();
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
            Jt.info("Viewing saved marks from run " + Path.of(selected).getFileName()
                    + ". No new grading has been performed by opening this result.").use();
            showRunResults(Path.of(selected));
        } catch (IOException | IllegalArgumentException e) {
            showError("Saved results could not be opened.",
                    "Try loading the saved results again, or return to Run grading to create a new batch.", e.getMessage(), JtContainer.MAIN);
            if (Jt.button("Reload saved results").key("reload-saved-results").use()) Jt.rerun();
        }
    }

    // Class results for one saved run, built from the analytics module; nothing is graded again.
    private static void showDashboard() {
        Jt.title("Class dashboard").use();
        Jt.text("How the class did in one grading run. Everything here is read from the saved marks; "
                + "nothing is graded again.").use();
        String latest = Jt.sessionState().getString("latest-run", "");
        List<String> runs;
        try {
            runs = newestFirst(savedRuns(ROOT, CONFIG, latest), latest);
        } catch (IOException | IllegalArgumentException e) {
            showError("Saved gradings could not be listed.",
                    "Check that the output folder can be opened, then reload this page.", e.getMessage(), JtContainer.MAIN);
            return;
        }
        if (runs.isEmpty()) {
            Jt.info("No batch has been graded yet. Grade one under Run grading and its class results appear here.").use();
            Jt.pageLink("/new-grading").label("Go to Run grading").use();
            return;
        }
        // The key includes this session's batch so a newly graded batch is selected automatically.
        String runKey = "dashboard-run-" + latest;
        String selected = statefulSelectbox("Grading run", runs, runKey)
                .formatFunction(value -> runLabel(Path.of(value), value.equals(latest)))
                .key(runKey).use();
        if (selected == null) {
            return;
        }
        ClassDashboard dashboard;
        try {
            dashboard = ClassDashboard.load(Path.of(selected), CONFIG);
        } catch (IOException | RuntimeException e) {
            showError("The class results for this run could not be loaded.",
                    "Choose another grading run, or grade the batch again.", e.getMessage(), JtContainer.MAIN);
            return;
        }
        if (dashboard.analytics().size() == 0) {
            Jt.info("This run has no graded students.").use();
            return;
        }
        Jt.html(statTiles(dashboard)).width("stretch").use();
        showDistribution(dashboard, JtContainer.MAIN);
        // Javelit sizes columns by their content, so only the two bar charts share a row; tables get the full width.
        var charts = Jt.columns(2).key("dashboard-charts").use();
        showDifficulty(dashboard.analytics(), charts.col(0));
        showOutcomes(dashboard.analytics(), charts.col(1));
        showHardestTests(dashboard.analytics(), JtContainer.MAIN);
        showQuestionBreakdown(dashboard.analytics());
        showFollowUps(dashboard);
    }

    // Run folders are named by grading time, so sorting by name puts the newest first; this session's batch stays on top.
    static List<String> newestFirst(List<String> runs, String latest) {
        List<String> sorted = new ArrayList<>(runs);
        sorted.sort(Comparator.comparing((String run) -> !run.equals(latest))
                .thenComparing(run -> String.valueOf(Path.of(run).getFileName()), Comparator.reverseOrder()));
        return sorted;
    }

    // "20261029-235327" reads as "29 Oct 2026, 23:53:27"; other folder names are shown unchanged.
    static String runLabel(Path run, boolean latestBatch) {
        String name = String.valueOf(run.getFileName());
        String label = name;
        if (name.matches("\\d{8}-\\d{6}.*")) {
            try {
                label = java.time.LocalDateTime.parse(name.substring(0, 15), RUN_ID).format(RUN_LABEL)
                        + name.substring(15);
            } catch (java.time.format.DateTimeParseException ignored) {
                // Not a timestamp after all; keep the folder name.
            }
        }
        return latestBatch ? label + " (this session's batch)" : label;
    }

    private static String statTiles(ClassDashboard dashboard) {
        ClassAnalytics analytics = dashboard.analytics();
        Statistics totals = analytics.totals();
        String outOf = " / " + mark(analytics.maxTotal());
        StringBuilder html = new StringBuilder("<div style=\"display:grid;gap:0.75rem;margin:0.25rem 0 1rem;"
                + "grid-template-columns:repeat(auto-fit,minmax(13rem,1fr))\">");
        statTile(html, "Students graded", String.valueOf(analytics.size()), "in this run");
        statTile(html, "Class average", mark(totals.mean()) + outOf,
                percent(analytics.percents().mean()) + " of the marks");
        statTile(html, "Median", mark(totals.median()) + outOf, "half the class scored this or more");
        statTile(html, "Pass rate", percent(analytics.passRate() * 100), dashboard.passing() + " of "
                + analytics.size() + " at or above " + percent(analytics.settings().passPercent()));
        statTile(html, "Lowest to highest", mark(totals.min()) + " to " + mark(totals.max()),
                "out of " + mark(analytics.maxTotal()));
        statTile(html, "Needs review", String.valueOf(analytics.needingReview().size()),
                "flagged for a marker to check");
        return html.append("</div>").toString();
    }

    private static void statTile(StringBuilder html, String label, String value, String note) {
        html.append("<div style=\"border:1px solid rgba(11,11,11,0.10);border-radius:8px;padding:0.75rem 1rem;"
                        + "background:#fcfcfb\"><div style=\"font-size:0.85rem;color:#52514e\">")
                .append(escapeHtml(label))
                .append("</div><div style=\"font-size:1.5rem;font-weight:600;color:#0b0b0b;line-height:1.35\">")
                .append(escapeHtml(value))
                .append("</div><div style=\"font-size:0.8rem;color:#52514e\">")
                .append(escapeHtml(note))
                .append("</div></div>");
    }

    private static void showDistribution(ClassDashboard dashboard, JtContainer parent) {
        Jt.subheader("Score distribution").use(parent);
        List<String> bands = new ArrayList<>();
        List<Integer> below = new ArrayList<>();
        List<Integer> passed = new ArrayList<>();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ClassDashboard.Band band : dashboard.distribution()) {
            boolean belowPass = dashboard.belowPassMark(band);
            Integer students = band.students() == 0 ? null : band.students();
            bands.add(band.label());
            below.add(belowPass ? students : null);
            passed.add(belowPass ? null : students);
            rows.add(row("Score band", band.label() + "%", "Students", band.students(),
                    "Below the pass mark", belowPass ? "Yes" : "No"));
        }
        String belowName = "Below the pass mark (" + percent(dashboard.analytics().settings().passPercent()) + ")";
        Map<String, Object> option = barChart(categoryAxis(bands, "Score (% of the marks)", false),
                valueAxis("Students", null, true), false,
                List.of(bars(belowName, below, CHART_RED, false, "{c}"),
                        bars("At or above the pass mark", passed, CHART_BLUE, false, "{c}")),
                "Students scoring {b}%: {c}<br/>{a}");
        Jt.echarts(chartJson(option)).height(340).use(parent);
        var table = Jt.expander("Show as a table").key("dashboard-distribution-table").use(parent);
        Jt.table(rows).use(table);
    }

    private static void showDifficulty(ClassAnalytics analytics, JtContainer parent) {
        Jt.subheader("Sub-question difficulty").use(parent);
        List<String> parts = new ArrayList<>();
        List<Double> averages = new ArrayList<>();
        for (ItemAnalytics part : analytics.parts()) {
            parts.add(part.name());
            averages.add(Double.isNaN(part.facility()) ? null : Math.round(part.facility() * 1000) / 10.0);
        }
        Map<String, Object> option = barChart(categoryAxis(parts, null, true),
                valueAxis("Average % of the marks", 100, false), true,
                List.of(bars("Class average", averages, CHART_BLUE, true, "{c}%")),
                "{b}: {c}% of the marks on average");
        Jt.echarts(chartJson(option)).height(Math.max(340, 120 + 36 * parts.size())).use(parent);
        Jt.text("Shorter bars were harder. Exact figures are in the question breakdown below.").use(parent);
    }

    private static void showOutcomes(ClassAnalytics analytics, JtContainer parent) {
        Jt.subheader("How each sub-question ended").use(parent);
        Map<GradeStatus, Integer> totals = analytics.statusTotals();
        List<String> outcomes = new ArrayList<>();
        List<Integer> normal = new ArrayList<>();
        List<Integer> problems = new ArrayList<>();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (GradeStatus status : GradeStatus.values()) {
            int count = totals.getOrDefault(status, 0);
            if (count == 0) {
                continue;
            }
            outcomes.add(status.label());
            normal.add(status.isProblem() ? null : count);
            problems.add(status.isProblem() ? count : null);
            rows.add(row("Outcome", status.label(), "Sub-questions", count,
                    "Graded normally", status.isProblem() ? "No" : "Yes"));
        }
        Map<String, Object> option = barChart(categoryAxis(outcomes, null, true),
                valueAxis("Sub-questions across all students", null, true), true,
                List.of(bars("Graded normally", normal, CHART_BLUE, true, "{c}"),
                        bars("Could not be graded normally", problems, CHART_RED, true, "{c}")),
                "{b}: {c}<br/>{a}");
        Jt.echarts(chartJson(option)).height(Math.max(340, 120 + 36 * outcomes.size())).use(parent);
        var table = Jt.expander("Show as a table").key("dashboard-outcomes-table").use(parent);
        Jt.table(rows).use(table);
    }

    private static void showHardestTests(ClassAnalytics analytics, JtContainer parent) {
        Jt.subheader("Hardest test cases").use(parent);
        List<TestCaseStat> tests = analytics.hardestTestCases(5);
        if (tests.isEmpty()) {
            Jt.info("No individual test results were recorded for this run.").use(parent);
            return;
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (TestCaseStat test : tests) {
            rows.add(row("Test", test.label().replace(' ', ' '), "Checks", shorten(test.description(), 60),
                    "Passed", test.passed() + " of " + test.attempts(), "Pass rate", percent(test.passRate() * 100)));
        }
        Jt.table(rows).use(parent);
        Jt.text("Lowest pass rates among students whose code reached the test.").use(parent);
    }

    private static void showQuestionBreakdown(ClassAnalytics analytics) {
        Jt.subheader("Question breakdown").use();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ItemAnalytics question : analytics.questions()) {
            rows.add(itemRow(question));
            for (ItemAnalytics part : analytics.parts()) {
                if (part.question().equals(question.name()) && !part.name().equals(question.name())) {
                    rows.add(itemRow(part));
                }
            }
        }
        Jt.table(rows).use();
        Jt.text("Difficulty is the class average as a share of the marks: Easy from 85%, Moderate from 60%, "
                + "Hard from 35%, otherwise Very hard. Discrimination compares the top and bottom 27% of the class: "
                + "0.4 or more is good, and a negative value means weaker students did better on it.").use();
    }

    private static Map<String, Object> itemRow(ItemAnalytics item) {
        String discrimination = Double.isNaN(item.discrimination()) ? "-"
                : String.format(Locale.ROOT, "%.2f (%s)", item.discrimination(), item.discriminationQuality());
        // Few, short columns so the table fits Javelit's centred page without scrolling sideways.
        return row("Question", item.name(), "Max", mark(item.maxMarks()),
                "Average", mark(item.stats().mean()) + " (" + percent(item.facility() * 100) + ")",
                "Difficulty", item.difficulty(), "Discrimination", discrimination,
                "Full marks", percent(item.fullMarksRate() * 100), "Zero", percent(item.zeroRate() * 100));
    }

    private static void showFollowUps(ClassDashboard dashboard) {
        Jt.subheader("Students to follow up").use();
        List<ClassDashboard.FollowUp> followUps = dashboard.followUps();
        if (followUps.isEmpty()) {
            Jt.success("Every student reached the pass mark and none was flagged for review.").use();
            return;
        }
        ClassAnalytics analytics = dashboard.analytics();
        Jt.text(followUps.size() + " of " + analytics.size() + " students are below the pass mark or were "
                + "flagged for review, lowest mark first.").use();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ClassDashboard.FollowUp followUp : followUps) {
            var student = followUp.student();
            List<String> reasons = new ArrayList<>();
            for (String reason : followUp.reasons()) {
                reasons.add(shorten(reason, 140));
            }
            // Non-breaking spaces keep short values on one line beside the long reasons column.
            rows.add(row("Student", StudentDetails.accountName(student.username()),
                    "Mark", mark(student.total()) + " / " + mark(student.maxTotal()),
                    "Percent", percent(student.percent()), "Rank", followUp.rank() + " of " + analytics.size(),
                    "Why", String.join("; ", reasons)));
        }
        Jt.table(rows).use();
    }

    // One look for every dashboard chart: hairline grid, muted axes, a legend under the plot when
    // there is more than one series, and a tooltip on each bar.
    private static Map<String, Object> barChart(Map<String, Object> categories, Map<String, Object> values,
            boolean horizontal, List<Map<String, Object>> series, String tooltip) {
        Map<String, Object> option = new LinkedHashMap<>();
        option.put("textStyle", Map.of("fontFamily", "system-ui, -apple-system, \"Segoe UI\", sans-serif"));
        option.put("tooltip", Map.of("trigger", "item", "formatter", tooltip));
        option.put("grid", Map.of("left", 12, "right", horizontal ? 48 : 16, "top", 24,
                "bottom", series.size() > 1 ? 72 : 40, "containLabel", true));
        if (series.size() > 1) {
            option.put("legend", Map.of("bottom", 0, "icon", "roundRect", "itemWidth", 12, "itemHeight", 12,
                    "textStyle", Map.of("color", CHART_TEXT)));
        }
        option.put(horizontal ? "yAxis" : "xAxis", categories);
        option.put(horizontal ? "xAxis" : "yAxis", values);
        option.put("series", series);
        return option;
    }

    private static Map<String, Object> categoryAxis(List<String> names, String title, boolean topDown) {
        Map<String, Object> axis = new LinkedHashMap<>();
        axis.put("type", "category");
        axis.put("data", names);
        axis.put("inverse", topDown);
        axis.put("axisTick", Map.of("show", false));
        axis.put("axisLine", Map.of("lineStyle", Map.of("color", CHART_AXIS)));
        // Show every category label; ECharts otherwise skips some on narrow charts.
        axis.put("axisLabel", Map.of("color", CHART_TEXT, "interval", 0));
        if (title != null) {
            axis.put("name", title);
            axis.put("nameLocation", "middle");
            axis.put("nameGap", 30);
            axis.put("nameTextStyle", Map.of("color", CHART_TEXT));
        }
        return axis;
    }

    private static Map<String, Object> valueAxis(String title, Integer max, boolean wholeNumbers) {
        Map<String, Object> axis = new LinkedHashMap<>();
        axis.put("type", "value");
        axis.put("min", 0);
        if (max != null) {
            axis.put("max", max);
        }
        if (wholeNumbers) {
            axis.put("minInterval", 1);
        }
        axis.put("splitLine", Map.of("lineStyle", Map.of("color", CHART_GRID)));
        axis.put("axisLabel", Map.of("color", CHART_MUTED));
        axis.put("name", title);
        axis.put("nameLocation", "middle");
        axis.put("nameGap", 30);
        axis.put("nameTextStyle", Map.of("color", CHART_TEXT));
        return axis;
    }

    // Thin bars with a rounded data end; the value sits at the tip in text colour, not the bar colour.
    private static Map<String, Object> bars(String name, List<?> values, String color, boolean horizontal,
            String label) {
        Map<String, Object> series = new LinkedHashMap<>();
        series.put("type", "bar");
        series.put("name", name);
        series.put("data", values);
        series.put("stack", "total");
        series.put("barMaxWidth", 24);
        series.put("itemStyle", Map.of("color", color,
                "borderRadius", horizontal ? List.of(0, 4, 4, 0) : List.of(4, 4, 0, 0)));
        series.put("label", Map.of("show", true, "position", horizontal ? "right" : "top",
                "color", CHART_TEXT, "formatter", label));
        return series;
    }

    private static String chartJson(Map<String, Object> option) {
        try {
            return CHART_JSON.writeValueAsString(option);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("The chart could not be prepared.", e);
        }
    }

    private static Map<String, Object> row(Object... namesAndValues) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            row.put((String) namesAndValues[i], namesAndValues[i + 1]);
        }
        return row;
    }

    // Marks to one decimal place at most: 12.17 -> "12.2", 20.0 -> "20".
    static String mark(double value) {
        if (Double.isNaN(value)) {
            return "-";
        }
        double rounded = Math.round(value * 10) / 10.0;
        return rounded == Math.rint(rounded) ? String.valueOf((long) rounded) : String.valueOf(rounded);
    }

    static String percent(double value) {
        return Double.isNaN(value) ? "-" : Math.round(value) + "%";
    }

    static String shorten(String text, int limit) {
        String line = text.replaceAll("\\s+", " ").trim();
        return line.length() <= limit ? line : line.substring(0, limit - 1) + "…";
    }

    private static void showRunResults(Path folder) {
        Jt.text("Run: " + folder.toAbsolutePath().normalize().getFileName()).use();
        // Javelit inserts layout keys into CSS selectors without escaping Windows path separators.
        String tabsKey = "result-tabs-" + UUID.nameUUIDFromBytes(
                folder.toAbsolutePath().normalize().toString().getBytes(StandardCharsets.UTF_8));
        var tabs = Jt.tabs(List.of("Marks & downloads", "Code similarity", "AI review"))
                .key(tabsKey).use();
        JtContainer marks = tabs.tab(0);
        try {
            Report scores = ReportFiles.scores(folder);
            TypedMap state = Jt.sessionState();
            if (scores.previewAvailable()) {
                Jt.subheader("Marks overview").use(marks);
                String expandedKey = "marks-table-expanded-" + tabsKey;
                boolean expanded = state.getBoolean(expandedKey, false);
                if (Jt.button(expanded ? "Collapse table" : "Expand table").type("tertiary")
                        .key("marks-table-size-" + tabsKey).use(marks)) {
                    state.put(expandedKey, !expanded);
                    Jt.rerun();
                }
                Jt.html(scoresTable(scores.content(), expanded)).width("stretch").use(marks);
            }
            if (scores.available() && !scores.previewAvailable()) {
                Jt.info(scores.previewNotice()).use(marks);
            }
            showScoresDownload(scores, marks);
            showOptionalScoresheet(folder, marks);
            if (folder.toString().equals(state.getString("latest-run", ""))
                    && !state.getString("backend-log", "").isEmpty()) {
                var details = Jt.expander("Backend output").use(marks);
                Jt.code(state.getString("backend-log")).language("text").wrapLines(true).use(details);
            }
            if (scores.previewAvailable()) {
                showAiReview(folder, scores.content(), tabs.tab(2));
            } else {
                Jt.info("AI review needs an available scores preview. "
                        + "Open Marks & downloads to check the scores report.").use(tabs.tab(2));
            }
        } catch (IllegalArgumentException e) {
            showError("These saved marks could not be displayed.",
                    "Choose another Saved grading run, or return to Run grading to grade this batch again.", e.getMessage(), marks);
        }
        showSavedPlagiarism(folder, tabs.tab(1));
    }

    private static void showScoresDownload(Report scores, JtContainer parent) {
        Jt.subheader("CSV reports").use(parent);
        Jt.text("Download the reports saved automatically for the selected grading run.").use(parent);
        if (!scores.available()) {
            showError("The marks report is unavailable.",
                    "Choose another Saved grading run, restore its scores.csv file, or grade the batch again.", scores.error(), parent);
            return;
        }
        try {
            Jt.html(reportDownloadLink(scores)).use(parent);
        } catch (IOException e) {
            showError("The marks download could not be prepared.",
                    "Reopen this run from Past gradings to try again.", e.getMessage(), parent);
        }
    }

    private static String checkPlagiarism(Path uploadRun) throws InterruptedException {
        try {
            String log = BACKEND.command("plagiarism.PlagiarismJob",
                    List.of(CONFIG.toString(), uploadRun.resolve("arranged").toString()),
                    uploadRun.resolve("plagiarism.log"), SETTINGS.similarityTimeoutSeconds());
            Path report = reportFolder(log).toAbsolutePath().normalize();
            if (!Files.isRegularFile(report.resolve("pairs.csv")) || !Files.isRegularFile(report.resolve("index.html"))) {
                throw new IOException("The plagiarism job did not save a complete report.");
            }
            Files.writeString(uploadRun.resolve("plagiarism-report.txt"), report.toString(), StandardCharsets.UTF_8);
            return "";
        } catch (IOException e) {
            return e.getMessage();
        }
    }

    private static void showSavedPlagiarism(Path savedRun, JtContainer parent) {
        String error = Jt.sessionState().getString("plagiarism-error-" + savedRun.toAbsolutePath().normalize(), "");
        if (!error.isBlank()) {
            showError("The code similarity check did not finish.",
                    "Your marks are saved. To try the check again, run a new batch with Check plagiarism enabled.", error, parent);
        }
        Path results = savedRun.toAbsolutePath().normalize().getParent();
        Path uploadRun = results == null ? null : results.getParent();
        Path marker = uploadRun == null ? null : uploadRun.resolve("plagiarism-report.txt");
        if (uploadRun == null || !uploadRun.startsWith(OUTPUT) || !results.getFileName().toString().equals("results")
                || !Files.isRegularFile(marker)) {
            Jt.info("No code similarity report is available for this run. "
                    + "Enable the code similarity check when grading a new batch to generate one.").use(parent);
            return;
        }
        Jt.subheader("Plagiarism Check").use(parent);
        try {
            Path report = Path.of(ReportFiles.readBounded(marker).trim());
            var flagged = flaggedPairsTable(ReportFiles.readBounded(report.resolve("pairs.csv")));
            if (flagged.rowCount() == 0) {
                Jt.info("No pair reached the configured similarity threshold. This does not establish originality.").use(parent);
            } else {
                Jt.warning(flagged.rowCount() + " pair(s) reached the similarity threshold. Compare their code "
                        + "before drawing conclusions; marks have not changed.").use(parent);
                Jt.table(flagged).use(parent);
            }
            Jt.html(reportLink(report)).use(parent);
        } catch (IOException | IllegalArgumentException e) {
            showError("The saved code similarity report could not be opened.",
                    "Choose another saved run, or run this batch again with Check plagiarism enabled.", e.getMessage(), parent);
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

    private static void showOptionalScoresheet(Path run, JtContainer parent) {
        TypedMap state = Jt.sessionState();
        JtContainer container = Jt.expander("Optional: export using an existing course scoresheet")
                .expanded(state.getBoolean("scoresheet-export-active", false)).key("optional-course-export").use(parent);
        JtUploadedFile template = scoresheetTemplateUpload(container);
        if (state.getBoolean("scoresheet-export-active", false)) {
            if (Jt.button("Cancel scoresheet export").key("cancel-scoresheet-export").use(container)) {
                state.put("cancel-scoresheet", true);
                Jt.rerun();
            }
            Jt.text("Cancel removes this template selection and preview. The original CSV and saved marks are kept.").use(container);
        }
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
        Jt.text("Selected run: " + run.getFileName() + " · Template: " + template.filename()).use(container);
        String selection = scoresheetSelectionKey(run, template.filename(), template.content());
        if (!selection.equals(state.getString("scoresheet-selection", ""))) {
            clearScoresheetState(state);
            state.put("scoresheet-selection", selection);
        }
        if (Jt.button(state.getString("scoresheet-error", "").isEmpty()
                ? "Fill course scoresheet for selected run" : "Retry course scoresheet export")
                .key("fill-course-scoresheet").use(container)) {
            fillCourseScoresheet(run, template);
        }
        String error = state.getString("scoresheet-error", "");
        if (!error.isEmpty()) {
            showError("The course scoresheet could not be filled.",
                    "Check that the template uses the course format and matching student identifiers and maximum marks. "
                    + "Upload a corrected CSV above, then retry the export.", error, container);
        }
        String csv = state.getString("scoresheet-csv", "");
        if (!csv.isEmpty()) {
            Jt.success("Course scoresheet prepared for the selected run. Review the export details before importing it.")
                    .use(container);
            Jt.code(state.getString("scoresheet-log", "")).language("text").wrapLines(true).height(320).use(container);
            try {
                Jt.html(downloadLink(csv, "course-scoresheet.csv", "text/csv")).use(container);
            } catch (IOException e) {
                showError("The course scoresheet download could not be prepared.",
                        "Use Fill course scoresheet for selected run to prepare it again.", e.getMessage(), container);
            }
        }
    }

    // Clear the previous download before exporting so a failed attempt cannot show stale marks.
    private static void fillCourseScoresheet(Path run, JtUploadedFile template) {
        TypedMap state = Jt.sessionState();
        clearScoresheetState(state);
        state.put("scoresheet-selection", scoresheetSelectionKey(run, template.filename(), template.content()));
        try {
            CourseScoresheet exported = SCORESHEETS.exportCourseScoresheet(run, template.filename(), template.content());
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
        clearState(state, "scoresheet-csv", "scoresheet-log", "scoresheet-error");
    }

    private static void clearState(TypedMap state, String... keys) {
        for (String key : keys) state.remove(key);
    }

    private static void showAiReview(Path folder, String csv, JtContainer parent) {
        Jt.header("AI Review Assistant").use(parent);
        Jt.text("Draft student feedback, review class patterns, or suggest additional tests. "
                + "AI reports are advisory and do not change marks. Review every suggestion before sharing or using it.").use(parent);
        List<String> reviewTypes = List.of("Class review", "Student feedback", "Test ideas");
        String taskLabel = statefulSelectbox("Review type", reviewTypes, "ai-task").use(parent);
        String mode = switch (taskLabel == null ? "Class review" : taskLabel) {
            case "Student feedback" -> "student";
            case "Test ideas" -> "tests";
            default -> "class";
        };
        String student = "";
        if (mode.equals("student")) {
            List<String> students = studentNames(csv);
            if (students.isEmpty()) {
                Jt.info("This run has no student records to review.").use(parent);
                return;
            }
            String studentKey = "ai-student-" + folder;
            student = statefulSelectbox("Student", students, studentKey).use(parent);
            if (student == null) {
                return;
            }
        }
        String context = Jt.textArea("Assessment context (optional)")
                .help("Describe expected behaviour, learning goals, and edge cases. Do not paste credentials or personal data.")
                .maxChars(6000).key("ai-context").use(parent);
        if (context == null) {
            context = "";
        }
        TypedMap state = Jt.sessionState();
        String selection = selectionKey(folder, mode, student, context);
        if (!selection.equals(state.getString("ai-selection", ""))) {
            state.put("ai-selection", selection);
            clearState(state, "ai-preview", "ai-hash", "ai-error", "ai-report");
        }
        Jt.text("Preview is local and needs no API key. Generate sends the displayed input to the configured AI provider; "
                + "API usage may incur charges. Credentials are read only from the server environment.").use(parent);
        Jt.text("Selected run: " + folder.getFileName() + " · Review: " + taskLabel
                + (student.isEmpty() ? "" : " · Student: " + student)).use(parent);
        if (Jt.button("Preview AI input").key("ai-preview-button").use(parent)) {
            clearState(state, "ai-error", "ai-preview", "ai-hash");
            try {
                String preview = runAi(folder, mode, student, context, null);
                String hash = lineValue(preview, "Input hash: ");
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
            Jt.subheader("Input to review before sending").use(parent);
            Jt.code(preview).language("text").wrapLines(true).height(360).use(parent);
        }
        if (Jt.button("Generate AI report").disabled(preview.isEmpty()).key("ai-generate-button").use(parent)) {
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
        if (!preview.isEmpty() || !state.getString("ai-report", "").isEmpty() || !state.getString("ai-error", "").isEmpty()) {
            if (Jt.button("Cancel AI review").key("cancel-ai-review").use(parent)) {
                clearState(state, "ai-preview", "ai-hash", "ai-report", "ai-error");
                Jt.rerun();
            }
            Jt.text("Cancel closes this review. Reports already saved remain available below.").use(parent);
        }
        String error = state.getString("ai-error", "");
        if (!error.isEmpty()) {
            showError("The AI review could not be completed.",
                    "Check the review type and student above, then use Preview AI input to try again. "
                    + "If generation fails, ask the administrator to check the AI connection. Your marks are saved.", error, parent);
        }
        String report = state.getString("ai-report", "");
        if (!report.isEmpty()) {
            Jt.subheader("Generated report — instructor review required").use(parent);
            Jt.code(report).language("text").wrapLines(true).use(parent);
            try {
                Jt.html(downloadLink(report, "ai-review.txt", "text/plain")).use(parent);
            } catch (IOException e) {
                showError("The AI report download could not be prepared.",
                        "Open the report from Saved AI reports below to try the download again.", e.getMessage(), parent);
            }
        }
        showAiHistory(folder, parent);
    }

    private static void showAiHistory(Path run, JtContainer parent) {
        try {
            List<String> reports = savedAiReports(run);
            if (reports.isEmpty()) {
                return;
            }
            Jt.subheader("Saved AI reports").use(parent);
            String historyKey = "ai-history-" + run;
            String selected = statefulSelectbox("Previously saved report", reports, historyKey)
                    .formatFunction(value -> Path.of(value).getParent().getFileName().toString())
                    .key(historyKey).use(parent);
            if (selected != null) {
                String text = readAiReport(Path.of(selected));
                var details = Jt.expander("Open saved report").use(parent);
                Jt.code(text).language("text").wrapLines(true).use(details);
                Jt.html(downloadLink(text, "ai-review.txt", "text/plain")).use(parent);
            }
        } catch (IOException e) {
            showError("Saved AI reports could not be opened.",
                    "Reopen this run from Past gradings to try again.", e.getMessage(), parent);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            showError("Loading saved AI reports stopped.",
                    "Reopen this run from Past gradings to try again.", null, parent);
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

    private static String runAi(Path savedRun, String mode, String student, String context, String hash)
            throws IOException, InterruptedException {
        Path scratch = Files.createDirectories(SETTINGS.aiDirectory());
        Path contextFile = Files.createTempFile(scratch, "context-", ".txt");
        Path logFile = Files.createTempFile(scratch, "response-", ".txt");
        try {
            Files.writeString(contextFile, context, StandardCharsets.UTF_8);
            List<String> arguments = aiArguments(savedRun, mode, student, contextFile, hash);
            return BACKEND.job("ai.AiReviewJob", arguments, logFile, SETTINGS.aiTimeoutSeconds());
        } finally {
            Files.deleteIfExists(contextFile);
            Files.deleteIfExists(logFile);
        }
    }

    private static String readAiReport(Path report) throws IOException, InterruptedException {
        Path scratch = Files.createDirectories(SETTINGS.aiDirectory());
        Path logFile = Files.createTempFile(scratch, "history-", ".txt");
        try {
            return BACKEND.job("ai.AiReviewJob", List.of("--report", report.toString()), logFile,
                    SETTINGS.commandTimeoutSeconds());
        } finally {
            Files.deleteIfExists(logFile);
        }
    }

    static List<String> aiArguments(Path run, String mode, String student, Path contextFile, String previewHash) {
        List<String> arguments = new ArrayList<>(List.of("--run", run.toString(),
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

    private static void saveFiles(List<JtUploadedFile> uploads, Path directory)
            throws IOException {
        Path target = directory.toAbsolutePath().normalize();

        for (JtUploadedFile upload : uploads) {
            if (Thread.currentThread().isInterrupted()) {
                throw new java.io.InterruptedIOException("File preparation was cancelled.");
            }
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

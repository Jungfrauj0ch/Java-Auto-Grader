//DEPS io.javelit:javelit:0.86.0

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.*;
import java.util.*;

import ai.AiReport;
import ai.AiTask;
import ai.FeedbackEmail;
import analytics.Statistics;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javelit.components.layout.ColumnsComponent;
import io.javelit.components.media.FileUploaderComponent.MultipleFiles;
import io.javelit.core.*;
import io.javelit.datastructure.TypedMap;
import marking.*;
import report.ArrangementReport;
import ui.javelit.*;
import ui.javelit.CourseScoresheetExporter.CourseScoresheet;
import ui.javelit.ReportFiles.Report;
import ui.javelit.ScoreTable.SortOrder;

import static ui.javelit.CourseScoresheetExporter.*;
import static ui.javelit.SavedRunCatalog.*;
import static ui.javelit.ScoreTable.*;

/**
 * Javelit pages and session state; filesystem, CSV and export work lives in
 * ui.javelit services.
 */
public final class App {

    private static final Path ROOT = Path.of("").toAbsolutePath();
    private static final Path CLASSES = ROOT.resolve(System.getProperty("autograder.classes", "app/backend/classes"));
    private static final Path CONFIG = ROOT.resolve(
            System.getProperty("autograder.config", "app/backend/config/app.properties"));
    private static final FrontendSettings SETTINGS = FrontendSettings.load(ROOT, CONFIG);
    private static final Path OUTPUT = SETTINGS.runsDirectory();
    private static final BackendRunner BACKEND = new BackendRunner(ROOT, CLASSES, CONFIG);
    private static final CourseScoresheetExporter SCORESHEETS = new CourseScoresheetExporter(
            BACKEND, SETTINGS.scoresheetDirectory(), SETTINGS.commandTimeoutSeconds(), SETTINGS.reports());
    private static final ReportDownloads DOWNLOADS = new ReportDownloads(SETTINGS.reports());
    /*
     * The run whose results were shown last, in any session. Going Back from the
     * similarity report
     * reloads the page as a new session, so Past gradings reopens this run instead
     * of the newest one.
     */
    private static final java.util.concurrent.atomic.AtomicReference<String> LAST_SHOWN_RUN = new java.util.concurrent.atomic.AtomicReference<>(
            "");
    private static final String AI_SAVED_REPORT_ERROR = "The AI report was saved, but could not be opened.";

    private App() {
    }

    public static void main(String[] args) {
        // Apply changes before navigation establishes the page context and renders its
        // widgets.
        TypedMap state = Jt.sessionState();
        TypedMap inputs = gradingInputs(state);
        if (Boolean.TRUE.equals(state.remove("restore-grading-inputs"))) {
            Jt.setComponentState("submission-files", selectedUploads(inputs, "submissions"));
            Jt.setComponentState("tester-files", selectedUploads(inputs, "testers"));
            Jt.setComponentState("include-similarity", inputs.getBoolean("similarity"));
            state.put("upload-panel-open-submission", true);
            state.put("upload-panel-open-tester", true);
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
        Jt.text("Grade a new batch or revisit past gradings.").use(Jt.SIDEBAR);
        if (task != null && !task.done()) {
            // Javelit's info box never wraps its text, which overflows the narrow sidebar.
            Jt.html("<div style=\"background:#eff6ff;color:#1e3a8a;border-radius:8px;padding:0.6rem 0.75rem;"
                    + "font-size:0.9rem\"><strong>" + escapeHtml(progressText(task.status())) + "</strong><br>"
                    + "Open Run grading to check progress or cancel.</div>").use(Jt.SIDEBAR);
        }
        Jt.navigation(
                Jt.page("/new-grading", App::showNewGrading).title("Run grading").home(),
                Jt.page("/saved-results", App::showSavedRuns).title("Past gradings"))
                .use().run();
    }

    private static void showNewGrading() {
        TypedMap state = Jt.sessionState();
        GradingTask task = (GradingTask) state.get("grading-task");
        boolean busy = task != null && !task.done();
        // Completion can occur between main's collection and this page render.
        if (!busy)
            collectGradingResult(state, task);
        TypedMap inputs = gradingInputs(state);
        new FolderUploadSupport.Builder().key("folder-upload-support").noPersist().use();
        Jt.title("Run grading").use();
        Jt.text("Upload ZIP files or folders for the student submissions and tester files below.").use();
        var columns = Jt.columns(2).use();

        List<JtUploadedFile> submissions = uploadStep("Student submissions", "Student ZIP folders",
                "submission-files", "submission", busy, selectedUploads(inputs, "submissions"), false, columns.col(0));
        List<JtUploadedFile> testers = uploadStep("Tester files",
                "Tester folders", "tester-files", "tester",
                busy, selectedUploads(inputs, "testers"), true, columns.col(1));

        boolean hasFiles = !submissions.isEmpty() && !testers.isEmpty();
        boolean validTesters = testers.isEmpty() || containsTesterSource(testers);
        boolean ready = hasFiles && validTesters;
        if (!validTesters) {
            showError("No runnable tester Java files were found.", "Choose a tester folder under Tester files. "
                    + "Include a Java class with public static void main(String[] args), together with its helper files.",
                    null, JtContainer.MAIN);
        }

        // Keep the plagiarism option above the buttons, with its switch near its label.
        var options = Jt.columns(2).widths(List.of(0.22, 0.78)).gap(ColumnsComponent.Gap.SMALL).use();
        boolean checkPlagiarism = busy ? inputs.getBoolean("similarity")
                : Jt.toggle("Check code similarity").value(SETTINGS.checkPlagiarism())
                        .key("include-similarity")
                        .help("After grading, compare students' code for each question. Similarity needs instructor review.")
                        .use(options.col(0));
        inputs.putAll(inputSnapshot(submissions, testers, checkPlagiarism));

        var actions = Jt.columns(3).widths(List.of(0.18, 0.18, 0.64)).gap(ColumnsComponent.Gap.SMALL)
                .verticalAlignment(ColumnsComponent.VerticalAlignment.CENTER).use();
        if (Jt.button("Run Batch Grading").type("primary").disabled(!ready || busy).key("run-grading")
                .use(actions.col(0))) {
            startGrading(submissions, testers, checkPlagiarism);
            Jt.rerun();
        }
        if (!busy) {
            // Red, like Cancel grading and Clear review, since it discards the selected
            // uploads.
            if (Jt.button("Clear uploads").type("primary").key("clear-grading-inputs")
                    .help("Remove the selected student submissions and tester files.")
                    .disabled(submissions.isEmpty() && testers.isEmpty()).use(actions.col(1))) {
                clearGradingInputs(state, inputs, checkPlagiarism);
                Jt.rerun();
            }
        }
        if (busy) {
            // The button comes first so this same pass already shows "Cancelling". No
            // Jt.rerun() here:
            // restarting mid-render while the results tabs are on screen makes Javelit's
            // page drop an
            // update ("Nested container not found") and can freeze it half drawn.
            if (Jt.button("Cancel grading").type("primary").key("cancel-grading").disabled(task.cancellationRequested())
                    .use(actions.col(1))) {
                task.cancel();
                // The uploads are left untouched, as after a finished batch, so it can be run
                // again.
                // Javelit's setComponentState cannot put uploaded files back into an uploader.
            }
            showBusy(task.status());
        }
        // Drawn on every pass, idle when not busy: if it disappeared when a batch
        // finished, a tick
        // already in flight would reach the server for a component it no longer knows
        // ("Received update for unknown component").
        new GradingStatusUpdate.Builder().active(busy).key("grading-status-update").noPersist().use();
        String gradingError = state.getString("grading-error", "");
        if (!gradingError.isEmpty()) {
            showError("Grading could not be completed.",
                    gradingRecovery(gradingError),
                    gradingError, JtContainer.MAIN);
        }
        String notice = state.getString("grading-notice", "");
        if (!notice.isBlank()) {
            Jt.info(notice).use();
        }
        String latest = state.getString("latest-run", "");
        if (!latest.isBlank() && isRun(Path.of(latest))) {
            Jt.divider().use();
            boolean previous = busy || !gradingError.isEmpty()
                    || (task != null && task.cancellationRequested() && task.result() == null);
            if (previous) {
                Jt.info("These marks were saved before the current attempt. The current batch status is shown above.")
                        .use();
            } else {
                // The headline numbers go right under the Run button; the Marks tab then skips
                // its own copy.
                String summary = runSummary(Path.of(latest));
                Jt.success(summary.isEmpty() ? "Grading is complete." : "Grading complete: " + summary + ".").use();
            }
            showRunResults(Path.of(latest), previous, false);
        } else {
            showHint("No batch has been graded in this session. Previous marks are available under Past gradings.",
                    JtContainer.MAIN);
            showOptionalScoresheet(null, JtContainer.MAIN);
        }

    }

    private static void showUploadTotal(List<JtUploadedFile> files, String kind, JtContainer parent) {
        Jt.html("<span style=\"display:inline-block;padding:0.25rem 0.5rem;border-radius:4px;"
                + "background:#f1f5f9;color:#334155\">Total "
                + escapeHtml(kind) + " files selected: <strong>"
                + files.size() + "</strong></span>").width("content").use(parent);
    }

    /**
     * Collapse selected uploads while keeping their file count visible. Javelit
     * reports new files after drawing the uploader, so changes need one rerun.
     * Invalid tester selections stay open so the user can correct them.
     */
    private static List<JtUploadedFile> uploadStep(String title, String uploaderLabel, String key, String kind,
            boolean busy, List<JtUploadedFile> whileBusy, boolean needsTesters, JtContainer parent) {
        List<JtUploadedFile> chosen;
        if (busy) {
            Jt.text(title).use(parent);
            chosen = whileBusy;
        } else {
            TypedMap state = Jt.sessionState();
            String openKey = "upload-panel-open-" + kind;
            boolean open = !Boolean.FALSE.equals(state.get(openKey));
            // Own key, not derived from the uploader's, so lookups by the uploader key
            // never find the panel.
            var panel = Jt.expander(title).key("upload-panel-" + kind).expanded(open).use(parent);
            chosen = Jt.fileUploader(uploaderLabel)
                    .key(key)
                    .acceptMultipleFiles(MultipleFiles.DIRECTORY)
                    .help("Browse folders, or drop ZIP folders here.")
                    .use(panel);
            boolean shouldBeOpen = chosen.isEmpty()
                    || (needsTesters && !containsTesterSource(chosen));
            if (shouldBeOpen != open) {
                state.put(openKey, shouldBeOpen);
                Jt.rerun();
            }
        }
        showUploadTotal(chosen, kind, parent);
        return chosen;
    }

    // One quiet line of guidance; a full callout box is too heavy for a short hint.
    private static void showHint(String message, JtContainer parent) {
        Jt.html("<p style=\"margin:0;color:#64748b;font-size:0.9rem\">" + escapeHtml(message) + "</p>")
                .width("stretch").use(parent);
    }

    private static Map<String, Object> inputSnapshot(List<JtUploadedFile> submissions, List<JtUploadedFile> testers,
            boolean similarity) {
        return Map.of("submissions", List.copyOf(submissions), "testers", List.copyOf(testers), "similarity",
                similarity);
    }

    @SuppressWarnings("unchecked")
    private static List<JtUploadedFile> selectedUploads(TypedMap values, String key) {
        return (List<JtUploadedFile>) values.getOrDefault(key, List.of());
    }

    private static void clearGradingInputs(TypedMap state, TypedMap inputs, boolean similarity) {
        inputs.putAll(inputSnapshot(List.of(), List.of(), similarity));
        state.put("restore-grading-inputs", true);
    }

    @SuppressWarnings("unchecked")
    private static TypedMap gradingInputs(TypedMap state) {
        Object saved = state.get("grading-inputs");
        if (!(saved instanceof Map<?, ?>)) {
            // Recover old session objects after hot reload; persist only reload-independent
            // data.
            TypedMap widgets = Jt.componentsState();
            saved = new HashMap<>(inputSnapshot(selectedUploads(widgets, "submission-files"),
                    selectedUploads(widgets, "tester-files"),
                    widgets.getBoolean("include-similarity", SETTINGS.checkPlagiarism())));
            state.put("grading-inputs", saved);
            state.remove("restore-grading-inputs");
        }
        return new TypedMap((Map<String, Object>) saved);
    }

    static String folderUploadScript() {
        Path frontend = ROOT.resolve(Files.isRegularFile(ROOT.resolve("src/frontend/App.java"))
                ? "src/frontend"
                : "app/frontend");
        try {
            return Files.readString(frontend.resolve("folder-upload.html"));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException("Could not load folder upload support.", e);
        }
    }

    static final class FolderUploadSupport extends JtComponent<String> {
        static final class Builder extends JtComponentBuilder<String, FolderUploadSupport, Builder> {
            @Override
            public FolderUploadSupport build() {
                return new FolderUploadSupport(this);
            }
        }

        private FolderUploadSupport(Builder builder) {
            super(builder, "", null);
        }

        @Override
        protected String register() {
            return folderUploadScript();
        }

        @Override
        protected String render() {
            return "<grading-folder-upload-support hidden></grading-folder-upload-support>";
        }

        @Override
        protected com.fasterxml.jackson.core.type.TypeReference<String> getTypeReference() {
            return new com.fasterxml.jackson.core.type.TypeReference<>() {
            };
        }
    }

    /**
     * A hidden Javelit component keeps a running batch up to date without a manual
     * action.
     */
    static final class GradingStatusUpdate extends JtComponent<Long> {
        static final class Builder extends JtComponentBuilder<Long, GradingStatusUpdate, Builder> {
            private boolean active;

            Builder active(boolean active) {
                this.active = active;
                return this;
            }

            @Override
            public GradingStatusUpdate build() {
                return new GradingStatusUpdate(this);
            }
        }

        private final boolean active;

        private GradingStatusUpdate(Builder builder) {
            super(builder, 0L, null);
            this.active = builder.active;
        }

        @Override
        protected String register() {
            return """
                    <script type="module">
                    if (!customElements.get('grading-status-update')) {
                        customElements.define('grading-status-update', class extends HTMLElement {
                            static get observedAttributes() { return ['tick', 'active']; }
                            connectedCallback() { this.schedule(); }
                            attributeChangedCallback() { if (this.isConnected) this.schedule(); }
                            disconnectedCallback() { clearTimeout(this.timer); }
                            // A new tick normally re-renders this element and schedules the next one. Javelit
                            // drops an update that arrives while it reruns (e.g. after Cancel grading), so
                            // without a reply the tick is sent again rather than leaving the page stuck.
                            schedule(delay = 1000) {
                                clearTimeout(this.timer);
                                if (this.getAttribute('active') !== 'true') return;
                                this.timer = setTimeout(() => {
                                    if (this.isConnected && this.getAttribute('active') === 'true') {
                                        window.javelit.sendComponentUpdate(this.getAttribute('component-key'), Date.now());
                                        this.schedule(3000);
                                    }
                                }, delay);
                            }
                        });
                    }
                    </script>
                    """;
        }

        @Override
        protected String render() {
            return "<grading-status-update hidden aria-hidden=\"true\" component-key=\""
                    + escapeHtml(getInternalKey()) + "\" active=\"" + active + "\" tick=\"" + currentValue
                    + "\"></grading-status-update>";
        }

        @Override
        protected com.fasterxml.jackson.core.type.TypeReference<Long> getTypeReference() {
            return new com.fasterxml.jackson.core.type.TypeReference<>() {
            };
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
                            .getBytes(StandardCharsets.UTF_8)))
                    .use(parent);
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
        if (details.contains("AccessDenied") || details.contains("Access is denied")
                || details.contains("Permission denied")) {
            return "The app could not read or save a file. Close files open in other programs and check that the app's folder "
                    + "allows saving, then retry.";
        }
        return "Open Technical details below to see which file or step failed. Fix or replace that upload, "
                + "then click Run Batch Grading again. Marks from earlier runs are still in Past gradings.";
    }

    private static JtUploadedFile scoresheetTemplateUpload(JtContainer container) {
        TypedMap state = Jt.sessionState();
        String uploadLimit = ReportFiles.sizeLabel(SETTINGS.reports().maxUploadBytes());
        Jt.text("Upload a course scoresheet CSV (max " + uploadLimit + ") to fill").use(container);
        var format = Jt.expander("Required course scoresheet format").key("scoresheet-format").use(container);
        Jt.text("Upload the grade export from eLearn (Brightspace). Keep this header exactly:")
                .use(format);
        Jt.code(String.join(",", report.scoresheet.ScoresheetTemplate.HEADER)).language("text").wrapLines(true)
                .use(format);
        Jt.markdown("""
                **Columns**
                - **OrgDefinedId**: required, unique.
                - **Username**: required, unique. Matches each row to a graded student (case and leading `#` ignored).
                - **Calculated Final Grade Numerator**: leave blank. The export fills it in.
                - **Calculated Final Grade Denominator**: the run's total marks, e.g. `20`. Marks are not rescaled.
                - **End-of-Line Indicator**: `#`.

                **File**
                - Eight cells per row. No blank rows between students.
                - CSV UTF-8 format.
                - Not `scores.csv`. That file is grading output, not a template.

                **Export**
                - Graded students with no row in the template are skipped and listed.
                - Any other row error stops the export. No file is written.
                """).use(format);
        List<JtUploadedFile> uploads = Jt.fileUploader("Course scoresheet template")
                .type(List.of(".csv")).acceptMultipleFiles(MultipleFiles.FALSE)
                .help("One CSV file, up to " + uploadLimit
                        + ". Use the supplied course format and matching student identifiers.")
                .key("course-template-initial").use(container);
        boolean hasUpload = uploads != null && !uploads.isEmpty();
        // Javelit rebuilds expanders on each rerun. Keep this optional section open
        // while it has an upload.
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
            var checked = validateScoresheetTemplate(template.filename(), template.content(),
                    SETTINGS.reports().maxUploadBytes());
            showTemplateSummary(checked, container);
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

    // AI-generated (Claude Code): confirms the template passed its checks and
    // points out pre-filled
    // marks, which would block the export unless they equal the grader's marks.
    private static void showTemplateSummary(report.scoresheet.ScoresheetTemplate template, JtContainer container) {
        int rows = template.rows().size();
        List<String> denominators = template.denominators();
        Jt.info("Template format OK: " + rows + (rows == 1 ? " student row" : " student rows") + ", denominator "
                + String.join(" / ", denominators) + ". The denominator must equal the grading run's total.")
                .use(container);
        int prefilled = template.prefilledMarks();
        if (prefilled > 0) {
            Jt.warning(prefilled + (prefilled == 1 ? " row already has" : " rows already have")
                    + " a value in Calculated Final Grade Numerator. Each of those rows blocks the export unless it equals "
                    + "the grader's mark. To let the grader fill them, clear that column and upload the template again.")
                    .use(container);
        }
    }

    private static void startGrading(List<JtUploadedFile> submissions, List<JtUploadedFile> testers,
            boolean similarity) {
        TypedMap state = Jt.sessionState();
        GradingTask previous = (GradingTask) state.get("grading-task");
        if (previous != null && !previous.done())
            return;
        clearScoresheetState(state);
        clearState(state, "scoresheet-auto-run", "grading-error", "grading-notice");
        // Freeze the selection before handing work to a thread without a UI context.
        List<JtUploadedFile> selectedSubmissions = List.copyOf(submissions);
        List<JtUploadedFile> selectedTesters = List.copyOf(testers);
        state.put("grading-task",
                new GradingTask(progress -> grade(selectedSubmissions, selectedTesters, similarity, progress)));
    }

    private static void collectGradingResult(TypedMap state, GradingTask task) {
        if (task == null || !task.done() || state.get("collected-grading-task") == task)
            return;
        state.put("collected-grading-task", task);
        state.remove("grading-notice");
        GradingTask.Result result = task.result();
        if (result != null && result.run() != null) {
            String run = result.run().toAbsolutePath().normalize().toString();
            state.put("latest-run", run);
            state.put("backend-log", result.log());
            if (!task.cancellationRequested())
                state.put("scoresheet-auto-run", run);
            state.remove("grading-error");
            if (!result.similarityError().isBlank()) {
                state.put("plagiarism-error-" + run, result.similarityError());
            }
        }
        if (task.cancellationRequested()) {
            state.put("grading-notice", result != null && result.run() != null
                    ? "The batch stopped after marks were saved. You can review those marks below."
                    : "Grading cancelled. Previous saved marks are available in Past gradings.");
        } else if (task.failure() != null) {
            state.put("grading-error",
                    Objects.toString(task.failure().getMessage(), "The grading process stopped unexpectedly."));
        }
    }

    static GradingTask.Result grade(List<JtUploadedFile> submissions, List<JtUploadedFile> testers,
            boolean checkPlagiarism, GradingTask.Progress progress)
            throws IOException, InterruptedException {
        Path resultsDir = null;
        String log = "";
        try {
            progress.accept("Preparing the uploaded files...");
            UploadPreparer.PreparedUploads uploaded = UploadPreparer.prepare(
                    uploads(submissions), uploads(testers), OUTPUT);
            Path run = uploaded.workspace();

            progress.accept("Starting the grader...");
            resultsDir = run.resolve("results");
            log = BACKEND.grade(uploaded.submissions(), uploaded.testers(), resultsDir, run.resolve("backend.log"),
                    line -> reportBackendProgress(line, progress));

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
                    if (isRun(saved))
                        return new GradingTask.Result(saved, log,
                                "The batch was stopped. A code similarity report may not have been saved.");
                } catch (IOException ignored) {
                    // An interrupted batch is allowed to have no published scores.
                }
            }
            throw e;
        }
    }

    /**
     * Reads a backend progress line, "done total message", into the task's
     * progress.
     */
    static void reportBackendProgress(String line, GradingTask.Progress progress) {
        String[] parts = line.split(" ", 3);
        try {
            progress.update(parts.length > 2 ? parts[2] : "Grading...", Integer.parseInt(parts[0]),
                    Integer.parseInt(parts[1]));
        } catch (NumberFormatException | ArrayIndexOutOfBoundsException malformed) {
            // Keep the previous progress rather than show a broken line.
        }
    }

    /** "Grading students: 23 of 60" when counted, otherwise the step's message. */
    static String progressText(GradingTask.Status status) {
        return status.counted()
                ? status.message() + ": " + status.done() + " of " + status.total()
                : status.message();
    }

    private static void showBusy(GradingTask.Status status) {
        showBusy(progressText(status), status.done(), status.total(), JtContainer.MAIN);
    }

    /** Spinner and status text, plus a bar when total is positive. */
    private static void showBusy(String text, int done, int total, JtContainer parent) {
        String bar = "";
        if (total > 0) {
            int percent = (int) Math.round(100.0 * Math.min(done, total) / total);
            bar = "<div role=\"progressbar\" aria-valuemin=\"0\" aria-valuemax=\"" + total
                    + "\" aria-valuenow=\"" + done + "\" aria-label=\"" + escapeHtml(text) + "\""
                    + " style=\"height:8px;border-radius:4px;background:#e2e8f0;overflow:hidden\">"
                    + "<div style=\"height:100%;width:" + percent
                    + "%;background:#2563eb;transition:width 0.4s\"></div></div>";
        }
        Jt.html("""
                <div style="padding:0.75rem 0">
                <div role="status" aria-live="polite" aria-atomic="true"
                     style="display:flex;align-items:center;gap:0.75rem;margin-bottom:0.5rem">
                    <style>
                        .grading-spinner { width:1.25rem;height:1.25rem;flex-shrink:0;box-sizing:border-box;
                            border:3px solid #cbd5e1;border-top-color:#2563eb;border-radius:50%;
                            animation:grading-spin 0.8s linear infinite; }
                        @keyframes grading-spin { to { transform:rotate(360deg); } }
                        @media (prefers-reduced-motion:reduce) { .grading-spinner { animation:none; } }
                    </style>
                    <span class="grading-spinner" aria-hidden="true"></span>
                    <strong>""" + escapeHtml(text) + "</strong></div>" + bar + "</div>")
                .width("stretch").use(parent);
    }

    static boolean containsTesterSource(List<JtUploadedFile> testers) {
        return UploadPreparer.containsTesterSource(uploads(testers));
    }

    private static List<UploadPreparer.Upload> uploads(List<JtUploadedFile> files) {
        return files.stream().map(file -> new UploadPreparer.Upload(file.filename(), file.content())).toList();
    }

    private static void showSavedRuns() {
        Jt.title("Past gradings").use();
        Jt.text("Reopen a completed grading run. These marks were saved earlier; "
                + "your current uploads are not used here.").use();
        try {
            TypedMap state = Jt.sessionState();
            String latest = state.getString("latest-run", "");
            // A new session (e.g. after Back from the similarity report) starts on the run
            // shown last.
            // It is read once per session, so choosing another run does not reorder the
            // list.
            if (!state.containsKey("reopen-run")) {
                state.put("reopen-run", LAST_SHOWN_RUN.get());
            }
            String preferred = latest.isBlank() ? state.getString("reopen-run", "") : latest;
            List<String> runs = savedRuns(ROOT, CONFIG, preferred);
            if (runs.isEmpty()) {
                Jt.info("No completed runs yet. Open Run grading to grade your first batch.").use();
                return;
            }
            String runKey = "saved-run-" + preferred;
            String selected = statefulSelectbox("Saved grading run", runs, runKey)
                    .formatFunction(App::runLabel).use();
            if (selected == null) {
                return;
            }
            showRunResults(Path.of(selected), true, true);
        } catch (IOException | IllegalArgumentException e) {
            showError("Saved results could not be opened.",
                    "Try loading the saved results again, or return to Run grading to create a new batch.",
                    e.getMessage(), JtContainer.MAIN);
            if (Jt.button("Reload saved results").key("reload-saved-results").use())
                Jt.rerun();
        }
    }

    /*
     * A readable name for a saved run, e.g. "26 Oct 2026, 00:37:18 · 7 students",
     * from a folder named
     * 20261026-003718. Folders with other names keep their name; the count is left
     * out when unknown.
     */
    static String runLabel(String run) {
        Path folder = Path.of(run);
        String label = folder.getFileName().toString();
        try {
            label = LocalDateTime.parse(label, DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
                    .format(DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm:ss", Locale.ENGLISH));
        } catch (DateTimeParseException notATimestamp) {
            // keep the folder name
        }
        Report scores = ReportFiles.scores(folder, SETTINGS.reports().previewBytes());
        int students = ScoreTable.studentNames(scores.content()).size();
        return students > 0 ? label + " · " + students + " students" : label;
    }

    /**
     * "7 students · average … · 1 similar pair", or "" when the scores cannot be
     * previewed.
     */
    private static String runSummary(Path folder) {
        Report scores = ReportFiles.scores(folder, SETTINGS.reports().previewBytes());
        if (!scores.previewAvailable()) {
            return "";
        }
        String summary = ScoreTable.summary(scores.content());
        OptionalInt flaggedPairs = flaggedPairCount(folder);
        if (flaggedPairs.isPresent()) {
            int pairs = flaggedPairs.getAsInt();
            summary += " · " + pairs + (pairs == 1 ? " similar pair" : " similar pairs");
        }
        return summary;
    }

    private static void showRunResults(Path folder, boolean showSummary, boolean showSavedAiHistory) {
        LAST_SHOWN_RUN.set(folder.toAbsolutePath().normalize().toString());
        // Javelit inserts layout keys into CSS selectors without escaping Windows path
        // separators.
        String tabsKey = "result-tabs-" + UUID.nameUUIDFromBytes(
                folder.toAbsolutePath().normalize().toString().getBytes(StandardCharsets.UTF_8));
        // Tab titles say whether the similarity tab has anything in it before it is
        // opened.
        OptionalInt flaggedPairs = flaggedPairCount(folder);
        String similarityTab = similarityMarker(folder) == null ? "Code similarity (not run)"
                : flaggedPairs.isEmpty() ? "Code similarity"
                        : "Code similarity ("
                                + (flaggedPairs.getAsInt() == 0 ? "none flagged" : flaggedPairs.getAsInt() + " flagged")
                                + ")";
        var tabs = Jt.tabs(List.of("Performance dashboard", "Marks", similarityTab, "AI review"))
                .key(tabsKey).use();
        GradingRun run = showPerformanceDashboard(folder, tabsKey, tabs.tab(0));
        JtContainer marks = tabs.tab(1);
        try {
            Report scores = ReportFiles.scores(folder, SETTINGS.reports().previewBytes());
            TypedMap state = Jt.sessionState();
            if (scores.previewAvailable()) {
                Jt.subheader("Marks overview").use(marks);
                if (showSummary) {
                    Jt.html("<p style=\"margin:0;font-weight:600\">" + escapeHtml(runSummary(folder)) + "</p>")
                            .use(marks);
                }
                String selectedSort = statefulSelectbox("Sort students by",
                        Arrays.stream(SortOrder.values()).map(SortOrder::label).toList(),
                        "marks-table-sort-" + tabsKey).use(marks);
                SortOrder sortOrder = Arrays.stream(SortOrder.values())
                        .filter(order -> order.label().equals(selectedSort)).findFirst().orElse(SortOrder.ORIGINAL);
                String expandedKey = "marks-table-expanded-" + tabsKey;
                boolean expanded = state.getBoolean(expandedKey, false);
                if (Jt.button(expanded ? "Collapse table" : "Expand table").type("tertiary")
                        .key("marks-table-size-" + tabsKey).use(marks)) {
                    state.put(expandedKey, !expanded);
                    Jt.rerun();
                }
                Jt.html(scoresTable(scores.content(), expanded, sortOrder)).width("stretch").use(marks);
            }
            if (scores.available() && !scores.previewAvailable()) {
                Jt.info(scores.previewNotice()).use(marks);
            }
            showReportDownloads(folder, scores, marks);
            showOptionalScoresheet(folder, marks);
            String backendOutput = backendOutputPreview(state.getString("backend-log", ""));
            if (folder.toString().equals(state.getString("latest-run", "")) && !backendOutput.isBlank()) {
                var details = Jt.expander("Backend output").use(marks);
                Jt.code(backendOutput).language("text").wrapLines(true).use(details);
            }
            if (scores.previewAvailable()) {
                showAiReview(folder, scores.content(), run, tabs.tab(3));
            } else {
                Jt.info("AI review needs an available scores preview. "
                        + "Open the Marks tab to check the scores report.").use(tabs.tab(3));
            }
        } catch (IllegalArgumentException e) {
            showError("These saved marks could not be displayed.",
                    "Choose another Saved grading run, or return to Run grading to grade this batch again.",
                    e.getMessage(), marks);
        }
        showSavedPlagiarism(folder, tabs.tab(2));
        if (showSavedAiHistory) {
            showAiHistory(folder, tabs.tab(3));
        }
        showFeedbackEmail(folder, tabs.tab(3));
    }

    /**
     * Hides internal location notices in the UI while preserving the original
     * backend log.
     */
    static String backendOutputPreview(String log) {
        List<String> hiddenPrefixes = List.of("Run workspace:", "Arranged submissions:", "Issues report:",
                "Arrangement report:",
                "Results saved to ", "Diagnostics saved to ");
        return log.lines().filter(line -> hiddenPrefixes.stream().noneMatch(line.stripLeading()::startsWith))
                .collect(java.util.stream.Collectors.joining("\n"));
    }

    private static GradingRun showPerformanceDashboard(Path folder, String runKey, JtContainer parent) {
        try {
            GradingRun run = new ResultStore(folder.getParent()).load(folder);
            double benchmark = grader.GraderSettings.from(config.AppConfig.load(CONFIG)).passPercent();
            if (run.students().isEmpty()) {
                Jt.info("This run contains no students. Grade a batch of student submissions to see performance.")
                        .use(parent);
                return run;
            }
            Jt.html(PerformanceDashboard.styled(PerformanceDashboard.overview(run.students(), benchmark)))
                    .width("stretch").use(parent);
            var chartJson = new ObjectMapper();
            List<PerformanceDashboard.Chart> charts = PerformanceDashboard.charts(run.students());
            showPerformanceChart(charts.getFirst(), chartJson, runKey, parent);
            var questionCharts = Jt.columns(2).key("performance-question-charts-" + runKey).use(parent);
            for (int i = 1; i < charts.size(); i++) {
                showPerformanceChart(charts.get(i), chartJson, runKey, questionCharts.col(i - 1));
            }
            return run;
        } catch (IOException | IllegalArgumentException | IllegalStateException e) {
            showError("The performance dashboard could not be loaded.",
                    "Open the Marks tab for the saved scores, or choose another run in Past gradings.",
                    e.getMessage(), parent);
            return null;
        }
    }

    private static void showPerformanceChart(PerformanceDashboard.Chart chart, ObjectMapper chartJson,
            String runKey, JtContainer parent) throws IOException {
        Jt.subheader(chart.title()).use(parent);
        if (!chart.emptyNotice().isBlank()) {
            Jt.info(chart.emptyNotice()).use(parent);
        } else {
            Jt.echarts(chartJson.writeValueAsString(chart.options())).height(chart.height()).border(true)
                    .key("performance-chart-" + runKey + "-" + chart.key()).use(parent);
        }
    }

    private static void showReportDownloads(Path folder, Report scores, JtContainer parent) {
        Jt.subheader("CSV reports").use(parent);
        Jt.text("Download the reports saved automatically for the selected grading run.").use(parent);
        if (!scores.available()) {
            showError("The marks report is unavailable.",
                    "Choose another Saved grading run, restore its scores.csv file, or grade the batch again.",
                    scores.error(), parent);
        } else {
            try {
                Jt.html(DOWNLOADS.fileLink(scores)).use(parent);
            } catch (IOException e) {
                showError("The marks download could not be prepared.",
                        "Reopen this run from Past gradings to try again.", e.getMessage(), parent);
            }
        }
        Path issuesReport = ArrangementReport.savedFile(folder);
        if (!Files.exists(issuesReport)) {
            Jt.info("No issues report was saved for this run.").use(parent);
        } else {
            try {
                Jt.html(DOWNLOADS.fileLink(issuesReport, ArrangementReport.FILE_NAME, false))
                        .use(parent);
            } catch (IOException e) {
                showError("The issues report download could not be prepared.",
                        "Reopen this run from Past gradings to try again.", e.getMessage(), parent);
            }
        }
    }

    private static String checkPlagiarism(Path uploadRun) throws InterruptedException {
        try {
            String log = BACKEND.command("plagiarism.PlagiarismJob",
                    List.of(CONFIG.toString(), uploadRun.resolve("arranged").toString()),
                    uploadRun.resolve("plagiarism.log"), SETTINGS.similarityTimeoutSeconds());
            Path report = reportFolder(log).toAbsolutePath().normalize();
            if (!Files.isRegularFile(report.resolve("pairs.csv"))
                    || !Files.isRegularFile(report.resolve("index.html"))) {
                throw new IOException("The code similarity check did not save a complete report.");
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
                    "Your marks are saved. To try the check again, run a new batch with Check code similarity turned on.",
                    error, parent);
        }
        Path marker = similarityMarker(savedRun);
        if (marker == null) {
            Jt.info("No code similarity report is available for this run. "
                    + "Enable the code similarity check when grading a new batch to generate one.").use(parent);
            return;
        }
        Jt.subheader("Code similarity").use(parent);
        try {
            Path report = Path.of(ReportFiles.readBounded(marker, SETTINGS.reports().previewBytes()).trim());
            String pairs = ReportFiles.readBounded(report.resolve("pairs.csv"), SETTINGS.reports().previewBytes());
            var flagged = flaggedPairsTable(pairs);
            if (flagged.rowCount() == 0) {
                Jt.info("No pair reached the configured similarity threshold.")
                        .use(parent);
            } else {
                Jt.warning(flagged.rowCount() + " pair(s) reached the similarity threshold. Compare their code "
                        + "before drawing conclusions; marks have not changed.").use(parent);
                Jt.table(flagged).use(parent);
            }
            Jt.html(DOWNLOADS.reportLink(report)).use(parent);
        } catch (IOException | IllegalArgumentException e) {
            showError("The saved code similarity report could not be opened.",
                    "Choose another saved run, or run this batch again with Check code similarity turned on.",
                    e.getMessage(),
                    parent);
        }
    }

    /**
     * The file recording where a run's similarity report was written, or null when
     * the check was not run.
     */
    private static Path similarityMarker(Path savedRun) {
        Path results = savedRun.toAbsolutePath().normalize().getParent();
        Path uploadRun = results == null ? null : results.getParent();
        Path marker = uploadRun == null ? null : uploadRun.resolve("plagiarism-report.txt");
        if (uploadRun == null || !uploadRun.startsWith(OUTPUT) || !results.getFileName().toString().equals("results")
                || !Files.isRegularFile(marker)) {
            return null;
        }
        return marker;
    }

    /**
     * Pairs at or above the similarity threshold; empty when the check was not run
     * or its report is unreadable.
     */
    private static OptionalInt flaggedPairCount(Path savedRun) {
        Path marker = similarityMarker(savedRun);
        if (marker == null) {
            return OptionalInt.empty();
        }
        try {
            Path report = Path.of(ReportFiles.readBounded(marker, SETTINGS.reports().previewBytes()).trim());
            String pairs = ReportFiles.readBounded(report.resolve("pairs.csv"), SETTINGS.reports().previewBytes());
            return OptionalInt.of(flaggedPairsTable(pairs).rowCount());
        } catch (IOException | IllegalArgumentException e) {
            return OptionalInt.empty();
        }
    }

    static Path reportFolder(String log) throws IOException {
        String folder = lineValue(log, "Report: ");
        if (folder.isBlank()) {
            throw new IOException("The code similarity check did not say where it saved its report.");
        }
        return Path.of(folder.trim());
    }

    static tech.tablesaw.api.Table flaggedPairsTable(String csv) {
        List<List<String>> rows = parseCsv(csv);
        List<String> required = List.of("question", "student_a", "student_b", "similarity", "overlap", "flagged");
        if (rows.isEmpty() || !rows.get(0).containsAll(required)) {
            throw new IllegalArgumentException("The code similarity report is missing required columns.");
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
                .expanded(state.getBoolean("scoresheet-export-active", false)).key("optional-course-export")
                .use(parent);
        JtUploadedFile template = scoresheetTemplateUpload(container);
        if (state.getBoolean("scoresheet-export-active", false)) {
            if (Jt.button("Cancel scoresheet export").type("primary").key("cancel-scoresheet-export").use(container)) {
                state.put("cancel-scoresheet", true);
                Jt.rerun();
            }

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
                ? "Fill course scoresheet for selected run"
                : "Retry course scoresheet export")
                .type("primary").key("fill-course-scoresheet").use(container)) {
            fillCourseScoresheet(run, template);
        }
        String error = state.getString("scoresheet-error", "");
        if (!error.isEmpty()) {
            List<String> problems = scoresheetProblems(error);
            showError("The course scoresheet could not be filled.", scoresheetFix(problems), error, container);
            int shown = Math.min(problems.size(), MAX_SCORESHEET_PROBLEMS);
            for (String problem : problems.subList(0, shown)) {
                Jt.text("• " + problem).use(container);
            }
            if (problems.size() > shown) {
                Jt.text("…and " + (problems.size() - shown) + " more (see Technical details).").use(container);
            }
        }
        String csv = state.getString("scoresheet-csv", "");
        if (!csv.isEmpty()) {
            String log = state.getString("scoresheet-log", "");
            // Keep unmatched students visible above the download, outside the detailed log.
            List<String> unmatched = log.lines().filter(line -> line.startsWith("Warning: Unmatched "))
                    .map(line -> line.substring("Warning: ".length())).toList();
            if (unmatched.isEmpty()) {
                Jt.success(
                        "Course scoresheet prepared for the selected run. Review the export details before importing it.")
                        .use(container);
            } else {
                Jt.warning(
                        "Course scoresheet prepared with unmatched students. Only matching existing rows were filled. "
                                + "Review the students listed below before importing it.")
                        .use(container);
                for (String warning : unmatched) {
                    Jt.text(warning).use(container);
                }
            }
            Jt.code(log).language("text").wrapLines(true).height(320).use(container);
            try {
                Jt.html(DOWNLOADS.textLink(csv, "course-scoresheet.csv", "text/csv")).use(container);
            } catch (IOException e) {
                showError("The course scoresheet download could not be prepared.",
                        "Use Fill course scoresheet for selected run to prepare it again.", e.getMessage(), container);
            }
        }
    }

    private static final int MAX_SCORESHEET_PROBLEMS = 15;

    // AI-generated (Claude Code): pulls the job's Conflict and Error lines out of a
    // failed export's log.
    /**
     * The reasons a scoresheet export was blocked, without the log's prefixes;
     * empty when none were printed.
     */
    static List<String> scoresheetProblems(String error) {
        List<String> problems = new ArrayList<>();
        for (String line : error.lines().toList()) {
            for (String prefix : List.of("Conflict: ", "Error: ")) {
                if (line.startsWith(prefix)) {
                    problems.add(line.substring(prefix.length()));
                }
            }
        }
        return problems;
    }

    // AI-generated (Claude Code): picks the instruction that fixes the most common
    // blocking reasons.
    static String scoresheetFix(List<String> problems) {
        List<String> fixes = new ArrayList<>();
        if (problems.stream().anyMatch(p -> p.contains("existing mark"))) {
            fixes.add("clear the Calculated Final Grade Numerator column");
        }
        if (problems.stream().anyMatch(p -> p.contains("template denominator"))) {
            fixes.add("set Calculated Final Grade Denominator to the grading run's total");
        }
        if (problems.stream().anyMatch(p -> p.contains("No students matched"))) {
            fixes.add("check that the Username column matches this run's students");
        }
        String start = fixes.isEmpty() ? "Fix the problems listed below"
                : "In the template, " + String.join(" and ", fixes);
        return start + ". Upload the corrected CSV above, then retry the export. No file was written.";
    }

    // Clear the previous download before exporting so a failed attempt cannot show
    // stale marks.
    private static void fillCourseScoresheet(Path run, JtUploadedFile template) {
        TypedMap state = Jt.sessionState();
        clearScoresheetState(state);
        state.put("scoresheet-selection", scoresheetSelectionKey(run, template.filename(), template.content()));
        try {
            CourseScoresheet exported = SCORESHEETS.exportCourseScoresheet(run, template.filename(),
                    template.content());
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
        for (String key : keys)
            state.remove(key);
    }

    private static void showAiReview(Path folder, String csv, GradingRun run, JtContainer parent) {
        AiGeneration generation = (AiGeneration) Jt.sessionState().get("ai-generation");
        boolean generating = generation != null && !generation.done();
        // Drawn before any early return so a tick in flight always reaches a known
        // component.
        new GradingStatusUpdate.Builder().active(generating).key("ai-status-update").noPersist().use(parent);
        Jt.header("AI Code Review Assistant").use(parent);
        Jt.text("Evaluate code quality").use(parent);
        var setup = Jt.columns(2).key("ai-setup").use(parent);
        List<String> reviewTypes = AiTask.available().stream().map(AiTask::label).toList();
        String taskLabel = statefulSelectbox("Review type", reviewTypes, "ai-task").use(setup.col(0));
        String mode = switch (taskLabel == null ? "Class review" : taskLabel) {
            case "Student feedback" -> "student";
            default -> "class";
        };
        String student = "";
        String question = "";
        if (mode.equals("student")) {
            List<String> students = studentNames(csv);
            if (students.isEmpty()) {
                Jt.info("This run has no student records to review.").use(parent);
                return;
            }
            String studentKey = "ai-student-" + folder;
            student = statefulSelectbox("Student", students, studentKey).use(setup.col(1));
            if (student == null) {
                return;
            }
            try {
                // The dashboard already loaded and validated this run during the same page
                // render.
                if (run == null) {
                    throw new IllegalArgumentException(
                            "Saved results could not be loaded. Check the performance dashboard for details.");
                }
                List<QuestionResult> recordedQuestions = run.student(student)
                        .orElseThrow(() -> new IllegalArgumentException("Student not found in this run."))
                        .questions();
                if (recordedQuestions.isEmpty()) {
                    clearState(Jt.sessionState(), "ai-error", "ai-active-report");
                    Jt.info("No recorded questions are available for this student.").use(parent);
                    return;
                }
                List<String> questions = recordedQuestions.stream()
                        .map(QuestionResult::question).distinct().toList();
                question = statefulSelectbox("Question to review", questions,
                        "ai-question-" + folder + "-" + student)
                        .use(parent);
                if (question == null) {
                    return;
                }
            } catch (IllegalArgumentException e) {
                clearState(Jt.sessionState(), "ai-error", "ai-active-report");
                showError("The questions could not be loaded.", "Reopen the saved grading run and select a student.",
                        e.getMessage(), parent);
                return;
            }
        }
        var contextPanel = Jt.expander("Assessment context (optional)").key("ai-context-panel").use(parent);
        String context = Jt.textArea("Question requirements and learning goals")
                .help("Describe expected behaviour and edge cases so the AI does not have to guess the specification. "
                        + "For student feedback, include only the selected question's requirements to guide the code review. "
                        + "Do not paste credentials or personal data.")
                .maxChars(6000).key("ai-context").use(contextPanel);
        if (context == null) {
            context = "";
        }
        TypedMap state = Jt.sessionState();
        String selection = selectionKey(folder, mode, student, question, context);
        if (!selection.equals(state.getString("ai-selection", ""))) {
            state.put("ai-selection", selection);
            clearState(state, "ai-error", "ai-active-report", "ai-notice");
        }
        collectAiGeneration(state, generation, selection);
        String sharedData = mode.equals("student")
                ? "this question's available Java code, test results and assessment context"
                : "class grading summaries and assessment context";
        Jt.text("Generate sends " + sharedData + " to Groq. Each request uses your Groq quota.").use(parent);
        var actions = Jt.columns(2).key("ai-actions").use(parent);
        if (Jt.button("Generate AI report").type("primary").key("ai-generate-button").disabled(generating)
                .use(actions.col(0))) {
            clearState(state, "ai-error", "ai-active-report", "ai-notice");
            // Freeze the inputs; the worker thread has no Javelit context.
            String aiMode = mode, aiStudent = student, aiQuestion = question, aiContext = context;
            generation = new AiGeneration(folder, selection, SETTINGS.aiTimeoutSeconds(),
                    () -> runAi(folder, aiMode, aiStudent, aiQuestion, aiContext));
            state.put("ai-generation", generation);
            Jt.rerun();
        }
        if (generating) {
            if (Jt.button("Cancel review").type("primary").key("stop-ai-review")
                    .help("Stop waiting for Groq. A request Groq already received still counts towards your quota.")
                    .disabled(generation.cancellationRequested()).use(actions.col(1))) {
                generation.cancel();
            }
            // Groq gives no progress for one request, so the bar shows time used against
            // the timeout.
            if (generation.cancellationRequested()) {
                showBusy("Cancelling the AI review...", 0, 0, parent);
            } else {
                long elapsed = Math.min(generation.elapsedSeconds(), generation.timeoutSeconds());
                showBusy("Generating the AI report with Groq... " + elapsed + " s (stops after "
                        + generation.timeoutSeconds() + " s)", (int) elapsed, (int) generation.timeoutSeconds(),
                        parent);
            }
        } else if (Jt.button("Clear review").type("primary").key("cancel-ai-review")
                .help("Clear the open report and error message. Saved reports are available in history.")
                .use(actions.col(1))) {
            clearState(state, "ai-error", "ai-active-report", "ai-notice");
        }
        String notice = state.getString("ai-notice", "");
        if (!notice.isEmpty()) {
            Jt.info(notice).use(parent);
        }
        String error = state.getString("ai-error", "");
        if (!error.isEmpty()) {
            showError(aiErrorTitle(error), aiErrorGuidance(error), error, parent);
        }
        String active = state.getString("ai-active-report", "");
        if (!active.isEmpty()) {
            showAiReport(folder, active, parent);
        }
    }

    /** Moves a finished AI request's outcome into session state, once. */
    private static void collectAiGeneration(TypedMap state, AiGeneration generation, String selection) {
        if (generation == null || !generation.done() || state.get("collected-ai-generation") == generation) {
            return;
        }
        state.put("collected-ai-generation", generation);
        if (generation.cancellationRequested()) {
            state.put("ai-notice", "The AI review was cancelled. No report was opened.");
            return;
        }
        if (generation.failure() instanceof InterruptedException) {
            state.put("ai-error", "AI generation interrupted. Saved grades remain available.");
        } else if (generation.failure() != null) {
            state.put("ai-error", String.valueOf(generation.failure().getMessage()));
        } else if (!generation.selection().equals(selection)) {
            // The selection changed while waiting; don't show this report under a different
            // student or question.
            state.put("ai-notice", "The AI report for your previous selection is ready. "
                    + "Open it from Saved AI reports.");
        } else {
            try {
                openGeneratedAiReport(generation.run(), generation.response(), state);
            } catch (IOException e) {
                state.put("ai-error", e.getMessage());
            }
        }
    }

    static String aiErrorTitle(String error) {
        if (error.startsWith(AI_SAVED_REPORT_ERROR)) {
            return AI_SAVED_REPORT_ERROR;
        }
        if (error.contains("json_validate_failed")) {
            return "Groq could not generate the required report format.";
        }
        // The job's final error line contains the reason, without its status/log
        // wrapper.
        String reason = lineValue(error, "Error: ");
        return reason.isBlank() ? error.lines().findFirst().orElse("The AI review could not be completed.") : reason;
    }

    static String aiErrorGuidance(String error) {
        if (error.startsWith(AI_SAVED_REPORT_ERROR)) {
            return "Restart the application to load the latest code, then open this report from Saved AI reports in Past gradings. "
                    + "You do not need to generate again or use more Groq quota. If it still cannot open, "
                    + "share the technical details below.";
        }
        if (error.contains("HTTP 429")) {
            return "Student feedback and class review share your Groq limits. Wait for the suggested time shown above, "
                    + "or wait 1–2 minutes if no time is provided, then click Generate AI report again. "
                    + "You can keep the same selections. If it still fails, check Limits and Usage in Groq Console; "
                    + "a daily limit may take longer to reset. Your marks are saved.";
        }
        if (error.contains("json_validate_failed")) {
            return "Groq rejected its generated response because it did not match the report format. "
                    + "No report was saved for this attempt. A new review selection starts another request; "
                    + "this uses Groq quota. If it repeats, share the technical details below. ";
        }
        if (error.contains("HTTP 413")) {
            return "Groq rejected this request because it is too large. Shorten the assessment context to the selected "
                    + "question and generate again. If it still fails, check the model's request limits. "
                    + "Waiting or increasing the app's character limit will not make this request smaller. Your marks are saved.";
        }
        return "Check the review type, student and question above, then change the selection or assessment context to start a new review. "
                + "Check the technical details below. No automatic retry was made. ";
    }

    /**
     * Opening a saved result can fail even though the provider request and save
     * succeeded.
     */
    static void openGeneratedAiReport(Path run, String response, TypedMap state) throws IOException {
        // This final backend control line identifies the saved artifact; report prose
        // is never parsed.
        String file = lineValue(response, "Saved AI report: ");
        if (file.isBlank()) {
            throw new IOException(
                    "No saved report was returned. Open Past gradings, select this run, and check Saved AI reports.");
        }
        try {
            openAiReport(run, file, state);
        } catch (IOException e) {
            state.remove("ai-active-report");
            state.put("ai-error", AI_SAVED_REPORT_ERROR + "\n" + e.getMessage());
        }
    }

    private static void showAiHistory(Path run, JtContainer parent) {
        var history = Jt.expander("Saved AI reports").key("ai-history-panel").use(parent);
        try {
            List<String> reports = savedAiReports(run);
            if (reports.isEmpty()) {
                Jt.info("No saved AI reports for this grading run yet.").use(history);
                return;
            }
            String historyKey = "ai-history-" + run;
            String activeKey = "ai-history-active-" + run;
            TypedMap state = Jt.sessionState();
            String selected = statefulSelectbox("Choose a report", reports, historyKey)
                    .formatFunction(value -> AiReportView.historyLabel(Path.of(value))).use(history);
            if (Jt.button("Open saved report").type("primary").key("ai-open-report").disabled(selected == null)
                    .use(history)) {
                state.remove(activeKey);
                loadAiReport(run, selected);
                state.put(activeKey, selected);
            }
            String active = state.getString(activeKey, "");
            if (!active.isEmpty()) {
                showAiReport(run, active, history);
            }
        } catch (IOException e) {
            showError("Saved AI reports could not be opened.",
                    "Choose a report from this grading run and try again.", e.getMessage(), history);
        }
    }

    /**
     * Select saved advice for one student without changing reports or making
     * another AI request.
     */
    private static void showFeedbackEmail(Path folder, JtContainer parent) {
        var panel = Jt.expander("Prepare feedback email").key("feedback-email-panel").use(parent);
        try {
            GradingRun run = new ResultStore(folder.getParent()).load(folder);
            Map<String, List<FeedbackEmail.Note>> reports = new LinkedHashMap<>();
            Set<String> studentsWithFeedback = new HashSet<>();
            int unreadable = 0;
            for (String file : savedAiReports(folder)) {
                try {
                    List<FeedbackEmail.Note> notes = FeedbackEmail.notes(Path.of(file), run);
                    if (!notes.isEmpty()) {
                        reports.put(file, notes);
                        studentsWithFeedback.add(notes.getFirst().student());
                    }
                } catch (IOException | IllegalArgumentException e) {
                    unreadable++;
                }
            }
            if (unreadable > 0) {
                Jt.warning(unreadable + " saved report(s) could not be read and are excluded from email selection.")
                        .use(panel);
            }
            if (reports.isEmpty()) {
                Jt.info("^Generate student feedback in AI review above first. Saved student feedback will appear here.")
                        .use(panel);
                return;
            }
            Jt.text("Select advice from this student's saved reports, then compile and review an email draft. ")
                    .use(panel);
            List<String> students = run.students().stream().map(StudentResult::username)
                    .filter(studentsWithFeedback::contains).toList();
            String runKey = UUID.nameUUIDFromBytes(folder.toAbsolutePath().normalize().toString()
                    .getBytes(StandardCharsets.UTF_8)).toString();
            String student = statefulSelectbox("Select student", students, "feedback-student-" + runKey).use(panel);
            if (student == null) {
                return;
            }
            String scope = UUID.nameUUIDFromBytes((runKey + "\n" + student).getBytes(StandardCharsets.UTF_8))
                    .toString();
            List<FeedbackEmail.Note> selected = new ArrayList<>();
            var date = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm:ss", Locale.ENGLISH)
                    .withZone(ZoneId.systemDefault());
            for (var entry : reports.entrySet()) {
                List<FeedbackEmail.Note> notes = entry.getValue();
                if (!notes.getFirst().student().equals(student)) {
                    continue;
                }
                String reportKey = UUID.nameUUIDFromBytes(entry.getKey().getBytes(StandardCharsets.UTF_8)).toString();
                var reportPanel = Jt.expander(date.format(notes.getFirst().generatedAt()) + " · "
                        + notes.size() + " feedback note(s)").key("feedback-report-" + reportKey).use(panel);
                for (int i = 0; i < notes.size(); i++) {
                    FeedbackEmail.Note note = notes.get(i);
                    if (Boolean.TRUE.equals(Jt.checkbox(note.label() + " — Feedback " + (i + 1))
                            .value(true).key("feedback-note-" + reportKey + "-" + i).use(reportPanel))) {
                        selected.add(note);
                    }
                    Jt.text(note.advice()).use(reportPanel);
                }
            }
            Jt.text(selected.size() + " feedback note(s) selected.").use(panel);
            // Include the advice in the selection signature so a changed report cannot
            // leave a stale draft.
            String selection = selected.stream().map(note -> note.id() + "\n" + note.label() + "\n" + note.advice())
                    .collect(java.util.stream.Collectors.joining("\n"));
            TypedMap state = Jt.sessionState();
            String draftKey = "feedback-draft-" + scope;
            if (Jt.button("Compile selected feedback").type("primary").key("feedback-compile-" + scope)
                    .disabled(selected.isEmpty()).use(panel)) {
                state.put(draftKey, FeedbackEmail.body(run.runId(), student, selected));
                state.put(draftKey + "-selection", selection);
                state.put(draftKey + "-revision", UUID.randomUUID().toString());
            }
            if (!state.containsKey(draftKey)) {
                return;
            }
            if (!selection.equals(state.getString(draftKey + "-selection", ""))) {
                Jt.info("The feedback selection changed. Compile it again to update the email draft.").use(panel);
                return;
            }
            StudentResult recipient = run.student(student).orElseThrow();
            showFeedbackDraft(recipient, run.runId(), state.getString(draftKey),
                    state.getString(draftKey + "-revision"), panel);
        } catch (IOException | IllegalArgumentException e) {
            showError("The feedback email could not be prepared.",
                    "Check that the saved grading run and student reports can be reopened.", e.getMessage(), panel);
        }
    }

    private static void showFeedbackDraft(StudentResult student, String runId, String initialBody,
            String revision, JtContainer parent) throws IOException {
        Jt.subheader("Review email draft").use(parent);
        Jt.text("Check the recipient and advice before sending. The address comes from saved grading details.")
                .use(parent);
        String recipient = Jt.textInput("To").value(student.details().email()).maxChars(254)
                .key("feedback-to-" + revision).use(parent);
        String subject = Jt.textInput("Subject").value("Coding test feedback — " + runId).maxChars(200)
                .key("feedback-subject-" + revision).use(parent);
        String body = Jt.textArea("Email message").value(initialBody).height(320)
                .key("feedback-body-" + revision).use(parent);
        if (recipient == null || subject == null || body == null) {
            return;
        }
        try {
            String mailto = FeedbackEmail.mailto(recipient, subject, body);
            // A link styled like the download button: a Javelit button reruns on the
            // server, which cannot
            // open mailto. Jt.html drops <style> blocks, so the style must be inline.
            Jt.html("<a href=\"" + escapeHtml(mailto) + "\" style=\"" + ReportDownloads.BUTTON_STYLE + "\">"
                    + "<span aria-hidden=\"true\">&#x2709;</span>Open email draft</a>").use(parent);
        } catch (IllegalArgumentException e) {
            Jt.warning(e.getMessage()).use(parent);
        }
        Jt.text("Your email app opens the draft; you review and send it there. If it does not open or the message "
                + "is incomplete, copy the message above.").use(parent);
    }

    private static void openAiReport(Path run, String file, TypedMap state) throws IOException {
        loadAiReport(run, file);
        // Keep a path in session state so source reloads do not retain old Java record
        // classes.
        state.put("ai-active-report", Path.of(file).toAbsolutePath().normalize().toString());
    }

    private static AiReport loadAiReport(Path run, String file) throws IOException {
        if (file == null || file.isBlank()) {
            throw new IOException(
                    "No saved report was returned. Open Past gradings, select this run, and check Saved AI reports.");
        }
        Path report;
        try {
            report = Path.of(file).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            throw new IOException("The saved report path is invalid.");
        }
        if (!savedAiReports(run).contains(report.toString())) {
            throw new IOException("This report is not available in the selected grading run.");
        }
        return AiReportView.load(report);
    }

    private static void showAiReport(Path run, String file, JtContainer parent) {
        try {
            AiReport report = loadAiReport(run, file);
            Jt.subheader("Review report").use(parent);
            Jt.text(AiReportView.label(report)).use(parent);
            if (!report.student().isBlank()) {
                Jt.text("Student: " + report.student()).use(parent);
            }
            if (!AiReport.usesJavaObservations(report.promptVersion())) {
                Jt.info("This historical report contains AI-written interpretations. "
                        + "Check them against the recorded results before using its advice.").use(parent);
            }
            Jt.html(DOWNLOADS.textLink(report.text(), "ai-review.txt", "text/plain")).use(parent);
            if (!report.ratings().isEmpty()) {
                Jt.html(AiReportView.ratingsHtml(report)).use(parent);
            }
            Jt.html(AiReportView.findingsHtml(report)).use(parent);
        } catch (IOException e) {
            showError("The AI report could not be opened.",
                    "Choose a report from Saved AI reports and open it again. Saved marks are unchanged.",
                    e.getMessage(), parent);
        }
    }

    static String selectionKey(Path run, String mode, String student, String question, String context) {
        return run.toAbsolutePath().normalize() + "\u0000" + mode + "\u0000" + student
                + "\u0000" + question + "\u0000" + context;
    }

    // Javelit 0.86 hashes the selected index into the widget ID. Keep its identity
    // stable
    // while updating the displayed index, so a selection does not recreate the
    // widget.
    static io.javelit.components.input.SelectBoxComponent.Builder<String> statefulSelectbox(
            String label, List<String> options, String key) {
        String widgetKey = Jt.urlPath() + "/" + key;
        // Navigation stores the latest value under the bare key after the page
        // finishes.
        // A plain map reads that value without applying Javelit's page prefix again.
        Map<String, Object> values = new HashMap<>(Jt.componentsState());
        Object selected = values.getOrDefault(widgetKey, Jt.componentsState().getString(widgetKey, ""));
        int index = Math.max(0, options.indexOf(selected));
        return new io.javelit.components.input.SelectBoxComponent.Builder<String>(label, options) {
            @Override
            protected String generateInternalKey() {
                // Different pages or option lists still get independent selection state.
                String identity = Jt.urlPath() + "\u0000" + key + "\u0000" + String.join("\u0000", options);
                return Jt.urlPath() + "/select-" + UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8));
            }
        }.index(index).key(widgetKey).noPersist();
    }

    private static String runAi(Path savedRun, String mode, String student, String question, String context)
            throws IOException, InterruptedException {
        Path scratch = Files.createDirectories(SETTINGS.aiDirectory());
        Path contextFile = Files.createTempFile(scratch, "context-", ".txt");
        Path logFile = Files.createTempFile(scratch, "response-", ".txt");
        try {
            Files.writeString(contextFile, context, StandardCharsets.UTF_8);
            List<String> arguments = aiArguments(savedRun, mode, student, question, contextFile);
            return BACKEND.job("ai.AiReviewJob", arguments, logFile, SETTINGS.aiTimeoutSeconds());
        } finally {
            Files.deleteIfExists(contextFile);
            Files.deleteIfExists(logFile);
        }
    }

    static List<String> aiArguments(Path run, String mode, String student, String question, Path contextFile) {
        List<String> arguments = new ArrayList<>(List.of("--run", run.toString(),
                "--mode", mode, "--context-file", contextFile.toString(), "--generate"));
        if (mode.equals("student")) {
            arguments.add("--student=" + student);
            arguments.add("--question=" + question);
        }
        return List.copyOf(arguments);
    }

    static String lineValue(String text, String prefix) {
        return text.lines().filter(line -> line.startsWith(prefix)).reduce((first, last) -> last)
                .map(line -> line.substring(prefix.length()).trim()).orElse("");
    }

    /**
     * Read-only class summaries and ECharts options over authoritative saved
     * grades.
     */
    static final class PerformanceDashboard {
        private static final String BLUE = "#367bc3";
        private static final String CHART_TEXT = "#172b45";
        private static final List<String> QUESTION_COLORS = List.of(
                BLUE, "#218c74", "#8863bd", "#c58a25", "#ce657b", "#498eaa");

        private PerformanceDashboard() {
        }

        /**
         * Options contain only JSON-compatible data; the frontend owns serialization
         * and rendering.
         */
        public record Chart(String key, String title, Map<String, Object> options,
                int height, String emptyNotice) {
        }

        /**
         * Students without an assessable maximum are excluded from percentage
         * statistics.
         */
        public static Statistics percentages(List<StudentResult> students) {
            return Statistics.of(students.stream().filter(student -> student.maxTotal() > 0)
                    .map(StudentResult::percent).toList());
        }

        // AI-generated (OpenAI Codex): excludes unassessable results before calculating
        // dashboard metrics.
        public static String overview(List<StudentResult> students, double benchmark) {
            Statistics stats = percentages(students);
            Statistics totals = Statistics.of(students.stream().filter(student -> student.maxTotal() > 0)
                    .map(StudentResult::total).toList());
            long passed = students.stream().filter(student -> student.maxTotal() > 0 && student.percent() >= benchmark)
                    .count();
            return "<div class='pd'><div class='pd-metrics'>"
                    + metric("Class Median", percent(stats.median()))
                    + metric("Lowest score", totals.isEmpty() ? "N/A" : number(totals.min()) + " marks")
                    + metric("Highest score", totals.isEmpty() ? "N/A" : number(totals.max()) + " marks")
                    + metric("Number of Passes", stats.isEmpty() ? "N/A" : passed + " out of " + stats.count())
                    + "</div></div>";
        }

        public static List<Chart> charts(List<StudentResult> students) {
            List<QuestionSummary> questions = summarizeQuestions(students);
            return List.of(scoreDistribution(students), questionFullMarkRates(questions, students.size()),
                    questionAverages(questions));
        }

        // AI-generated (OpenAI Codex): groups percentage scores and offsets endpoint
        // bars to keep labels visible.
        private static Chart scoreDistribution(List<StudentResult> students) {
            Map<Double, Integer> frequencies = new TreeMap<>();
            for (StudentResult student : students) {
                if (student.maxTotal() > 0) {
                    frequencies.merge(student.percent(), 1, Integer::sum);
                }
            }
            List<Map<String, Object>> bars = new ArrayList<>();
            for (var score : frequencies.entrySet()) {
                String scoreText = number(score.getKey()) + "%";
                int offset = score.getKey() == 0.0 ? 14 : score.getKey() == 100.0 ? -14 : 0;
                Map<String, Object> bar = new LinkedHashMap<>();
                bar.put("name", scoreText);
                bar.put("value", List.of(score.getKey(), score.getValue()));
                // Keep both endpoint bars and their labels inside the aligned axes.
                bar.put("symbolOffset", List.of(offset, 0));
                bar.put("label", Map.of("formatter", score.getValue().toString(), "offset", List.of(offset, 0)));
                bar.put("tooltip",
                        Map.of("formatter", "Final score: " + scoreText + " · Students: " + score.getValue()));
                bars.add(bar);
            }

            Map<String, Object> axisLine = Map.of("show", true, "onZero", true,
                    "lineStyle", Map.of("color", "#94a3b8"));
            Map<String, Object> tickLabels = Map.of("color", CHART_TEXT, "fontSize", 14, "margin", 12);
            Map<String, Object> options = new LinkedHashMap<>();
            options.put("animation", false);
            options.put("backgroundColor", "#ffffff");
            options.put("textStyle", Map.of("color", CHART_TEXT, "fontSize", 14));
            options.put("aria", Map.of("enabled", true,
                    "description", "Number of students at each final percentage score, after penalties."));
            options.put("grid", Map.of("left", 48, "right", 32, "top", 48, "bottom", 64, "containLabel", true));
            options.put("xAxis", Map.of("type", "value", "min", 0, "max", 100, "splitNumber", 5,
                    "name", "Final score (%)", "nameLocation", "middle", "nameGap", 36,
                    "axisLabel", Map.of("color", CHART_TEXT, "fontSize", 14, "formatter", "{value}%"),
                    "axisLine", axisLine));
            options.put("yAxis", Map.of("type", "value", "min", 0, "minInterval", 1,
                    "max", frequencies.values().stream().max(Integer::compareTo).orElse(0) + 1,
                    "name", "Students", "nameTextStyle", Map.of("color", CHART_TEXT, "fontSize", 14),
                    "axisLabel", tickLabels, "axisLine", axisLine,
                    "splitLine", Map.of("lineStyle", Map.of("color", "#e2e8f0"))));
            options.put("tooltip", Map.of("trigger", "item", "renderMode", "richText", "confine", true));
            options.put("series",
                    List.of(Map.of("type", "pictorialBar", "symbol", "rect", "name", "Students", "data", bars,
                            "dimensions", List.of("Final score (%)", "Students"),
                            "encode", Map.of("x", 0, "y", 1), "barMaxWidth", 22, "clip", true,
                            "itemStyle", Map.of("color", BLUE),
                            "label",
                            Map.of("show", true, "position", "top", "color", CHART_TEXT))));
            return new Chart("score-distribution", "Score distribution", options, 360,
                    frequencies.isEmpty() ? "No students have available marks for a score distribution." : "");
        }

        private static Chart questionFullMarkRates(List<QuestionSummary> questions, int studentCount) {
            String title = "Percentage of students who scored full marks";
            List<Map<String, Object>> data = questions.stream().map(question -> Map.<String, Object>of(
                    "value", MarkMath.round(question.fullMarks() * 100.0 / studentCount),
                    "name",
                    question.question() + " · " + question.fullMarks() + " out of " + studentCount + " students"))
                    .toList();
            Map<String, Object> options = percentageBars(title, "Students (%)", questions, data);
            options.put("tooltip", Map.of("trigger", "item", "renderMode", "richText", "confine", true,
                    "formatter", "{b}\n{c}%"));
            return new Chart("full-marks", title, options, rowHeight(questions.size()),
                    questions.isEmpty() ? "No assessable question scores were recorded." : "");
        }

        private static Chart questionAverages(List<QuestionSummary> questions) {
            String title = "Average score by question (%)";
            List<Double> data = questions.stream().map(question -> MarkMath.round(question.averagePercent())).toList();
            Map<String, Object> options = percentageBars(title, "Average score (%)", questions, data);
            return new Chart("question-averages", title, options, rowHeight(questions.size()),
                    questions.isEmpty() ? "No assessable question scores were recorded." : "");
        }

        // AI-generated (OpenAI Codex): builds shared chart options so question labels
        // and percentage data stay aligned.
        private static Map<String, Object> percentageBars(String title, String axisLabel,
                List<QuestionSummary> questions, List<?> data) {
            Map<String, Object> options = baseChart(title, "");
            options.put("grid", Map.of("left", 32, "right", 64, "top", 40, "bottom", 68, "containLabel", true));
            options.put("xAxis", Map.of("type", "value", "name", axisLabel, "min", 0, "max", 100,
                    "axisLabel", Map.of("formatter", "{value}%", "color", CHART_TEXT, "fontSize", 14),
                    "nameTextStyle", Map.of("color", CHART_TEXT, "fontSize", 14),
                    "nameLocation", "middle", "nameGap", 30));
            options.put("yAxis",
                    Map.of("type", "category", "data", questions.stream().map(QuestionSummary::question).toList(),
                            "inverse", true,
                            "axisLabel", Map.of("color", CHART_TEXT, "fontSize", 14, "fontWeight", 600, "margin", 12)));
            options.put("series", List.of(Map.of("name", title, "type", "bar", "barMaxWidth", 28, "data", data,
                    "colorBy", "data", "color", QUESTION_COLORS,
                    "itemStyle", Map.of("borderRadius", List.of(0, 4, 4, 0)),
                    "label", Map.of("show", true, "position", "right", "formatter", "{c}%"))));
            return options;
        }

        private static Map<String, Object> baseChart(String title, String description) {
            Map<String, Object> options = new LinkedHashMap<>();
            options.put("animation", false);
            options.put("backgroundColor", "#ffffff");
            options.put("textStyle", Map.of("color", CHART_TEXT, "fontSize", 14));
            options.put("aria", Map.of("enabled", true, "description", title + ". " + description));
            // Canvas tooltips render names as text rather than interpreting report data as
            // HTML.
            options.put("tooltip", Map.of("trigger", "axis", "renderMode", "richText", "confine", true));
            options.put("grid", Map.of("left", 32, "right", 48, "top", 52, "bottom", 68, "containLabel", true));
            return options;
        }

        private static int rowHeight(int rows) {
            return Math.max(280, rows * 42 + 110);
        }

        private record QuestionSummary(String question, long fullMarks, double averagePercent) {
        }

        /**
         * AI-generated (OpenAI Codex): groups assessable results by question, counting
         * each
         * question once per student, for both full-mark counts and average percentages.
         */
        private static List<QuestionSummary> summarizeQuestions(List<StudentResult> students) {
            Map<String, List<QuestionResult>> byQuestion = new LinkedHashMap<>();
            for (StudentResult student : students) {
                Set<String> seenQuestions = new HashSet<>();
                for (QuestionResult question : student.questions()) {
                    if (!seenQuestions.add(question.question()))
                        continue;
                    List<QuestionResult> results = byQuestion.computeIfAbsent(question.question(),
                            name -> new ArrayList<>());
                    if (question.maxMarks() > 0)
                        results.add(question);
                }
            }
            List<QuestionSummary> summaries = new ArrayList<>();
            for (var entry : byQuestion.entrySet()) {
                List<QuestionResult> results = entry.getValue();
                if (results.isEmpty())
                    continue;
                long fullMarks = results.stream().filter(question -> question.awarded() >= question.maxMarks()).count();
                double average = results.stream().mapToDouble(question -> question.fraction() * 100).average()
                        .orElseThrow();
                summaries.add(new QuestionSummary(entry.getKey(), fullMarks, average));
            }
            return List.copyOf(summaries);
        }

        private static String metric(String label, String value) {
            return "<div class='pd-metric'><div class='pd-muted'>" + escapeHtml(label) + "</div><div class='pd-value'>"
                    + escapeHtml(value) + "</div></div>";
        }

        public static String number(double value) {
            return Double.isFinite(value) ? MarkMath.format(value) : "N/A";
        }

        private static String percent(double value) {
            return Double.isFinite(value) ? number(value) + "%" : "N/A";
        }

        /** Each Javelit HTML component has its own shadow root. */
        public static String styled(String content) {
            return """
                    <div><style>
                        .pd { color:var(--jt-text-color,#172b45); font:inherit; line-height:1.5; }
                        .pd-muted { color:#52677f; font-size:.9rem; font-weight:400; }
                        .pd-footnote { color:#52677f; font-size:.78rem; }
                        .pd-metrics {
                            display:grid; grid-template-columns:repeat(4,minmax(0,1fr));
                            gap:12px; margin:0 0 12px;
                        }
                        .pd-metric {
                            border:1px solid #dce5ef; border-radius:12px; padding:16px;
                            background:#f8fafc; min-width:0;
                        }
                        .pd-value {
                            font-size:1.9rem; letter-spacing:-.04em; font-weight:750;
                            color:#153f70; margin:.3rem 0;
                        }
                        @media(max-width:720px) {
                            .pd-metrics { grid-template-columns:repeat(2,minmax(0,1fr)); }
                        }
                        @media(max-width:400px) {
                            .pd-metrics { grid-template-columns:1fr; }
                            .pd-value { font-size:1.6rem; }
                        }
                        @media(prefers-color-scheme:dark) {
                            .pd { color:#e4edf8; }
                            .pd-muted,.pd-footnote { color:#afbed0; }
                            .pd-metric { background:#172437; border-color:#3a4b61; }
                            .pd-value { color:#a2cbf7; }
                        }
                    </style>
                    """ + content + "</div>";
        }
    }
}

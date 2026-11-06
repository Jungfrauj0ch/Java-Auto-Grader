package ai;

import config.AppConfig;
import marking.GradingRun;
import marking.ResultStore;
import report.diagnostics.RunDiagnostics;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.List;

/**
 * Read saved results -> prepare input -> explicitly request assistance -> save a separate report.
 * The grading pipeline never calls this service.
 */
// provider failures cannot modify deterministic scores or run diagnostics.
public final class AiReviewService {
    private final AiSettings settings;
    private final AiProvider provider;
    private final Path arrangedRoot;
    private final String testerSuffix;

    public AiReviewService(AppConfig config) {
        settings = AiSettings.from(config);
        provider = new GroqProvider(settings, System::getenv);
        arrangedRoot = Path.of(config.optional("arranged.dir", "output/arranged"));
        testerSuffix = config.optional("tester.suffix", "Tester.java");
    }
    AiReviewService(AiSettings settings, AiProvider provider) {
        this(settings, provider, Path.of("output/arranged"), "Tester.java");
    }
    AiReviewService(AiSettings settings, AiProvider provider, Path arrangedRoot, String testerSuffix) {
        this.settings = Objects.requireNonNull(settings);
        this.provider = Objects.requireNonNull(provider);
        this.arrangedRoot = Objects.requireNonNull(arrangedRoot);
        this.testerSuffix = Objects.requireNonNull(testerSuffix);
    }

    public String status() {
        String key = System.getenv(settings.keyEnvironment());
        return "Groq / " + settings.model() + " — "
                + (key == null || key.isBlank() ? settings.keyEnvironment() + " is not set."
                : "API key is configured. Generation sends the selected evidence to Groq.")
                + " Reasoning effort: " + (settings.reasoningEffort().isEmpty() ? "model default" : settings.reasoningEffort())
                + ". Output limit: " + settings.maxOutputTokens() + " tokens.";
    }

    /** Bind destination, model, reasoning and output limit to the reviewed evidence. */
    public String previewHash(AiRequest request) {
        return AiRequest.sha256("groq\n" + settings.model() + "\n"
                + settings.reasoningEffort() + "\n" + settings.maxOutputTokens() + "\n" + request.inputHash());
    }

    public AiRequest preview(Path savedRun, AiTask task, String student, String context) throws IOException {
        return preview(savedRun, task, student, "", context);
    }

    /** The UI lists the actual questions recorded for the selected student. */
    public List<String> questions(Path savedRun, String student) throws IOException {
        Path folder = savedRun.toAbsolutePath().normalize();
        AiReportStore.regularDirectory(folder);
        GradingRun run = new ResultStore(folder.getParent()).load(folder);
        return run.student(student == null ? "" : student.trim())
                .orElseThrow(() -> new IllegalArgumentException("Student not found in this run."))
                .questions().stream().map(marking.QuestionResult::question).distinct().toList();
    }

    public AiRequest preview(Path savedRun, AiTask task, String student, String question, String context) throws IOException {
        return preview(savedRun, task, student, question, context, false);
    }

    private AiRequest preview(Path savedRun, AiTask task, String student, String question, String context,
                              boolean preparedContext) throws IOException {
        requireAvailableTask(task);
        String selectedQuestion = question == null ? "" : question.trim();
        requireQuestion(task, selectedQuestion);
        Path folder = savedRun.toAbsolutePath().normalize();
        AiReportStore.regularDirectory(folder);
        ResultStore store = new ResultStore(folder.getParent());
        GradingRun run = store.load(folder);
        if (task == AiTask.STUDENT_FEEDBACK) {
            var selected = run.student(student == null ? "" : student.trim())
                    .orElseThrow(() -> new IllegalArgumentException("Student not found in this run."));
            if (selected.question(selectedQuestion).isEmpty()) {
                throw new IllegalArgumentException("Question not found for this student. Choose a question from the selected run.");
            }
        }
        RunDiagnostics diagnostics = store.loadDiagnostics(folder);
        AiSource.Snapshot source = task == AiTask.STUDENT_FEEDBACK
                ? AiSource.read(run, diagnostics, student, arrangedRoot, folder, testerSuffix, selectedQuestion)
                : AiSource.Snapshot.empty();
        return AiEvidence.build(run, diagnostics, task, student, context, settings.maxInputCharacters(), preparedContext, source,
                selectedQuestion);
    }

    public AiReport generate(AiRequest request) throws IOException {
        validate(request);
        String response = provider.review(request);
        try {
            return AiReport.parse(response, request, settings.model(), "Groq");
        } catch (AiReport.ValidationException e) {
            // This exception contains only our fixed labels, never the rejected response itself.
            throw new IOException("AI report validation failed: " + e.getMessage() + " No grades were changed.");
        } catch (IllegalArgumentException e) {
            throw new IOException("The AI response was not a valid evidence-linked report. No grades were changed.");
        }
    }

    public Path save(Path savedRun, AiRequest request, AiReport report) throws IOException {
        validate(request);
        if (!report.inputHash().equals(request.inputHash()) || !report.runId().equals(request.runId())
                || report.task() != request.task() || !report.student().equals(request.student())
                || !report.promptVersion().equals(request.promptVersion()) || !report.question().equals(request.question())) {
            throw new IOException("The AI report does not belong to the prepared input.");
        }
        // Also validate programmatically constructed reports before publication.
        try {
            AiReport checked = AiReport.parse(Json.write(report.data()), request, report.model(), report.provider());
            if (!checked.observedFacts().equals(report.observedFacts())
                    || !checked.summary().equals(report.summary())
                    || !checked.findings().equals(report.findings())
                    || !checked.ratings().equals(report.ratings())
                    || !checked.limitations().equals(report.limitations())) {
                throw new IllegalArgumentException("Observed results do not match the preview.");
            }
        }
        catch (IllegalArgumentException e) { throw new IOException("Invalid AI report; nothing was saved."); }
        AiRequest current = preview(savedRun, request.task(), request.student(), request.question(), request.context(), true);
        if (!current.runId().equals(request.runId()) || !current.inputHash().equals(request.inputHash())) {
            throw new IOException("Saved grading evidence changed while generating the AI report. "
                    + "Generate again using the current results.");
        }
        return AiReportStore.save(savedRun, request, report);
    }

    public static String loadReport(Path reportFile) throws IOException {
        return AiReportStore.load(reportFile);
    }

    /** Reads validated fields for display without making an AI request. */
    public static AiReport loadReportData(Path reportFile) throws IOException {
        return AiReportStore.loadData(reportFile);
    }

    private void validate(AiRequest request) {
        requireAvailableTask(request.task());
        requireQuestion(request.task(), request.question());
        if (!AiRequest.PROMPT_VERSION.equals(request.promptVersion())
                || !request.inputHash().equals(AiRequest.hash(request.task(), request.context(), request.evidenceJson()))
                || request.payload().length() > settings.maxInputCharacters()) {
            throw new IllegalArgumentException("Invalid or oversized AI input. "
                    + "Check the selected question and assessment context, then generate again.");
        }
        var evidence = Json.object(Json.read(request.evidenceJson()));
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (Object row : Json.array(evidence.get("records"))) {
            String id = Json.string(Json.object(row).get("id"));
            if (!id.matches("E[0-9]{4,}") || !ids.add(id)) {
                throw new IllegalArgumentException("Invalid AI evidence identifiers.");
            }
        }
        if (!ids.equals(request.evidenceIds()) || ids.isEmpty()) {
            throw new IllegalArgumentException("Invalid AI evidence identifiers.");
        }
    }

    private static void requireQuestion(AiTask task, String question) {
        if (task == AiTask.STUDENT_FEEDBACK && question.isBlank()) {
            throw new IllegalArgumentException("Student feedback needs one question. Choose a question and generate again.");
        }
        if (task != AiTask.STUDENT_FEEDBACK && !question.isBlank()) {
            throw new IllegalArgumentException("A question filter is only valid for student feedback.");
        }
    }

    private static void requireAvailableTask(AiTask task) {
        if (!AiTask.available().contains(task)) {
            throw new IllegalArgumentException("Choose class review or student feedback. Test ideas are available only in saved reports.");
        }
    }
}

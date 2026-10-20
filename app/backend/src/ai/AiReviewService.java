package ai;

import config.AppConfig;
import grading.GradingRun;
import grading.ResultStore;
import report.diagnostics.RunDiagnostics;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Read saved results -> preview -> explicitly request assistance -> save a separate report.
 * The grading pipeline never calls this service.
 */
// AI-assisted with Codex: provider failures cannot modify deterministic scores or run diagnostics.
public final class AiReviewService {
    private final AiSettings settings;
    private final AiProvider provider;

    public AiReviewService(AppConfig config) {
        settings = AiSettings.from(config);
        provider = new OpenAiProvider(settings, System::getenv);
    }
    AiReviewService(AiSettings settings, AiProvider provider) {
        this.settings = Objects.requireNonNull(settings);
        this.provider = Objects.requireNonNull(provider);
    }

    public String status() {
        String key = System.getenv(settings.keyEnvironment());
        return "OpenAI / " + settings.model() + " — "
                + (key == null || key.isBlank() ? settings.keyEnvironment() + " is not set; preview is available."
                : "API key is configured. Generation sends the previewed evidence to OpenAI.");
    }

    public AiRequest preview(Path savedRun, AiTask task, String student, String context) throws IOException {
        return preview(savedRun, task, student, context, false);
    }

    private AiRequest preview(Path savedRun, AiTask task, String student, String context,
                              boolean preparedContext) throws IOException {
        Path folder = savedRun.toAbsolutePath().normalize();
        AiReportStore.regularDirectory(folder);
        ResultStore store = new ResultStore(folder.getParent());
        GradingRun run = store.load(folder);
        RunDiagnostics diagnostics = store.loadDiagnostics(folder);
        return AiEvidence.build(run, diagnostics, task, student, context, settings.maxInputCharacters(), preparedContext);
    }

    public AiReport generate(AiRequest request) throws IOException {
        validate(request);
        String response = provider.review(request);
        try {
            return AiReport.parse(response, request, settings.model());
        } catch (IllegalArgumentException e) {
            throw new IOException("The AI response was not a valid evidence-linked report. No grades were changed.");
        }
    }

    public Path save(Path savedRun, AiRequest request, AiReport report) throws IOException {
        validate(request);
        if (!report.inputHash().equals(request.inputHash()) || !report.runId().equals(request.runId())
                || report.task() != request.task() || !report.student().equals(request.student())) {
            throw new IOException("The AI report does not belong to this preview.");
        }
        // Also validate programmatically constructed reports before publication.
        try { AiReport.parse(Json.write(report.data()), request, report.model()); }
        catch (IllegalArgumentException e) { throw new IOException("Invalid AI report; nothing was saved."); }
        AiRequest current = preview(savedRun, request.task(), request.student(), request.context(), true);
        if (!current.runId().equals(request.runId()) || !current.inputHash().equals(request.inputHash())) {
            throw new IOException("Saved grading evidence changed after preview. Prepare a fresh preview.");
        }
        return AiReportStore.save(savedRun, request, report);
    }

    public static String loadReport(Path reportFile) throws IOException {
        return AiReportStore.load(reportFile);
    }

    private void validate(AiRequest request) {
        if (!request.inputHash().equals(AiRequest.hash(request.task(), request.context(), request.evidenceJson()))
                || request.payload().length() > settings.maxInputCharacters()) {
            throw new IllegalArgumentException("Invalid or oversized AI preview; prepare a fresh preview.");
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
}

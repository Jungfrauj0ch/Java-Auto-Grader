package ai;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Immutable, bounded preview. Local identity/run metadata is never sent to the provider. */
public record AiRequest(AiTask task, String runId, String student, String context,
                        String evidenceJson, String inputHash, Set<String> evidenceIds, String promptVersion) {
    public static final String PROMPT_VERSION = "grading-assistant-v12";
    static final String LEGACY_PROMPT_VERSION = "grading-assistant-v1";

    public AiRequest(AiTask task, String runId, String student, String context,
                     String evidenceJson, String inputHash, Set<String> evidenceIds) {
        this(task, runId, student, context, evidenceJson, inputHash, evidenceIds, PROMPT_VERSION);
    }

    public AiRequest {
        Objects.requireNonNull(task);
        Objects.requireNonNull(runId);
        student = student == null ? "" : student;
        context = context == null ? "" : context;
        Objects.requireNonNull(evidenceJson);
        Objects.requireNonNull(inputHash);
        evidenceIds = Set.copyOf(evidenceIds);
        if (!supportsPromptVersion(promptVersion)) {
            throw new IllegalArgumentException("Unsupported AI prompt version.");
        }
    }

    /** Older versions can be reopened; AiReviewService generates only the current version. */
    static boolean supportsPromptVersion(String version) {
        return version != null && Set.of(LEGACY_PROMPT_VERSION, "grading-assistant-v2",
                "grading-assistant-v3", "grading-assistant-v4", "grading-assistant-v5", "grading-assistant-v6", "grading-assistant-v7",
                "grading-assistant-v8", "grading-assistant-v9", "grading-assistant-v10", "grading-assistant-v11",
                PROMPT_VERSION).contains(version);
    }

    /** The question lives in the hashed evidence, so it cannot drift from a saved preview. */
    public String question() {
        Object question = Json.object(Json.read(evidenceJson)).get("question");
        return question instanceof String name ? name : "";
    }

    String payload() { return payload(task, context, evidenceJson); }
    static String payload(AiTask task, String context, String evidenceJson) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("task", task.option());
        data.put("assessment_context", context);
        data.put("evidence", Json.read(evidenceJson));
        return Json.write(data);
    }
    static String hash(AiTask task, String context, String evidenceJson) {
        return hash(PROMPT_VERSION, task, context, evidenceJson);
    }
    static String hash(String version, AiTask task, String context, String evidenceJson) {
        return sha256(version + "\n" + payload(task, context, evidenceJson));
    }
    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    public String previewText() {
        String sourceNotice = AiReport.usesFullSourceReview(promptVersion)
                ? "Available student Java files are included in full for student feedback, after identity redaction.\n"
                    + "Separate tester files, raw process logs, roster and local paths are excluded. Known usernames,\n"
                    + "email addresses and paths in code/test text/context are redacted on a best-effort basis.\n"
                : AiReport.usesSourceReview(promptVersion)
                ? "Available student code excerpts are included for student feedback. Raw process logs,\n"
                    + "roster and local paths are excluded. Known usernames, email addresses and paths\n"
                    + "in code/test text/context are redacted on a best-effort basis.\n"
                : "Source files, raw process logs, roster and local paths are excluded. Known usernames,\n"
                    + "email addresses and paths in test text/context are redacted on a best-effort basis.\n";
        return "AI evidence preview — " + task.label() + "\n"
                + "Run: " + runId + (student.isBlank() ? "" : "\nStudent (local only): " + student) + "\n"
                + (question().isBlank() ? "" : "Question: " + question() + " only\n")
                + "Input hash: " + inputHash + "\n"
                + "Prompt version: " + promptVersion + "\n"
                + "No request has been sent. The JSON below is the complete task data sent on Generate.\n"
                + sourceNotice
                + "Review the preview for any remaining sensitive text. AI output is advisory.\n\n"
                + payload() + "\n";
    }
}

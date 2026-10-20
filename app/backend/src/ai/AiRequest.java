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
                        String evidenceJson, String inputHash, Set<String> evidenceIds) {
    public static final String PROMPT_VERSION = "grading-assistant-v1";

    public AiRequest {
        Objects.requireNonNull(task);
        Objects.requireNonNull(runId);
        student = student == null ? "" : student;
        context = context == null ? "" : context;
        Objects.requireNonNull(evidenceJson);
        Objects.requireNonNull(inputHash);
        evidenceIds = Set.copyOf(evidenceIds);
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
        return sha256(PROMPT_VERSION + "\n" + payload(task, context, evidenceJson));
    }
    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    public String previewText() {
        return "AI evidence preview — " + task.label() + "\n"
                + "Run: " + runId + (student.isBlank() ? "" : "\nStudent (local only): " + student) + "\n"
                + "Input hash: " + inputHash + "\n"
                + "No request has been sent. The JSON below is the complete task data sent on Generate.\n"
                + "Source files, raw process logs, roster and local paths are excluded. Known usernames,\n"
                + "email addresses and paths in test text/context are redacted on a best-effort basis.\n"
                + "Review the preview for any remaining sensitive text. AI output is advisory.\n\n"
                + payload() + "\n";
    }
}

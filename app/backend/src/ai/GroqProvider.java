package ai;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/** Groq Chat Completions adapter: one request for advisory JSON, with no tools or retries. */
public final class GroqProvider implements AiProvider {
    private static final URI ENDPOINT = URI.create("https://api.groq.com/openai/v1/chat/completions");
    private final AiSettings settings;
    private final AiHttpClient http;

    public GroqProvider(AiSettings settings, Function<String, String> environment) {
        this.settings = Objects.requireNonNull(settings);
        this.http = new AiHttpClient(settings, environment, ENDPOINT);
    }

    /** Package-only transport seam for offline localhost tests, not application configuration. */
    GroqProvider(AiSettings settings, Function<String, String> environment, URI endpoint, HttpClient client) {
        this.settings = Objects.requireNonNull(settings);
        this.http = new AiHttpClient(settings, environment, endpoint, client);
    }

    @Override
    public String review(AiRequest request) throws IOException {
        Objects.requireNonNull(request);
        return extractResponse(http.post(requestBody(request)));
    }

    private String requestBody(AiRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", settings.model());
        body.put("messages", List.of(
                Map.of("role", "system", "content", AiReport.instructions()),
                Map.of("role", "user", "content", request.payload())));
        body.put("max_completion_tokens", settings.maxOutputTokens());
        body.put("stream", false);
        body.put("response_format", Map.of("type", "json_schema", "json_schema",
                Map.of("name", "grading_assistant", "strict", true, "schema", AiReport.schema(request))));
        if (!settings.reasoningEffort().isEmpty()) {
            body.put("reasoning_effort", settings.reasoningEffort());
        }
        if (settings.model().equals("qwen/qwen3.8-27b")) {
            // JSON-compatible format; hiding reasoning alone does not disable its token use.
            body.put("reasoning_format", "hidden");
        }
        // Groq does not support a `store` parameter. No tools or browsing are enabled.
        return Json.write(body);
    }

    private static String extractResponse(byte[] bytes) throws IOException {
        try {
            String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            Map<String, Object> envelope = Json.object(Json.read(json));
            if (envelope.get("error") != null) {
                throw new IOException("AI provider returned an unsuccessful response. No report was saved.");
            }
            List<?> choices = Json.array(envelope.get("choices"));
            if (choices.size() != 1) {
                throw new IOException("AI provider returned an unexpected output. No report was saved.");
            }
            Map<String, Object> choice = Json.object(choices.get(0));
            if (!"stop".equals(choice.get("finish_reason"))) {
                throw new IOException("AI provider did not complete the response. No report was saved.");
            }
            Map<String, Object> message = Json.object(choice.get("message"));
            if (message.get("refusal") != null) {
                throw new IOException("AI provider declined this request. No report was saved.");
            }
            if (!"assistant".equals(message.get("role")) || message.get("function_call") != null
                    || (message.get("tool_calls") != null && !Json.array(message.get("tool_calls")).isEmpty())) {
                throw new IOException("AI provider returned an unexpected output. No report was saved.");
            }
            // Reasoning metadata is never displayed; the answer must be a single JSON object.
            String answer = Json.string(message.get("content"));
            Json.object(Json.read(answer));
            return answer;
        } catch (IllegalArgumentException | CharacterCodingException e) {
            throw new IOException("AI provider returned invalid structured output. No report was saved.");
        }
    }
}

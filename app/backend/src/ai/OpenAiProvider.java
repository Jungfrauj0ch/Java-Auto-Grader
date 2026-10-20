package ai;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/** One explicit Responses API request; credentials and provider errors are never reported verbatim. */
// AI-assisted with Codex: bounded HTTP transport and strict structured-response extraction.
public final class OpenAiProvider implements AiProvider {
    private static final URI ENDPOINT = URI.create("https://api.openai.com/v1/responses");
    static final int MAX_RESPONSE_BYTES = 256 * 1024;
    private final AiSettings settings;
    private final Function<String, String> environment;
    private final URI endpoint;
    private final HttpClient client;

    public OpenAiProvider(AiSettings settings, Function<String, String> environment) {
        this(settings, environment, ENDPOINT, HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(settings.timeoutSeconds()))
                .build());
    }

    /** Package-only transport seam for offline localhost tests, not application configuration. */
    OpenAiProvider(AiSettings settings, Function<String, String> environment,
                   URI endpoint, HttpClient client) {
        this.settings = Objects.requireNonNull(settings);
        this.environment = Objects.requireNonNull(environment);
        this.endpoint = Objects.requireNonNull(endpoint);
        this.client = Objects.requireNonNull(client);
        if (client.followRedirects() != HttpClient.Redirect.NEVER) {
            throw new IllegalArgumentException("AI transport must not follow redirects.");
        }
    }

    @Override
    public String review(AiRequest request) throws IOException {
        Objects.requireNonNull(request);
        if (Thread.currentThread().isInterrupted()) {
            throw new IOException("AI request was cancelled.");
        }
        String key = settings.key(environment);
        HttpRequest httpRequest = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(settings.timeoutSeconds()))
                .header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(requestBody(request), StandardCharsets.UTF_8))
                .build();
        CompletableFuture<HttpResponse<byte[]>> pending =
                client.sendAsync(httpRequest, ignored -> new BoundedBodySubscriber());
        HttpResponse<byte[]> response;
        try {
            // The future completes after the body, so this also bounds a stalled/chunked response.
            response = pending.get(settings.timeoutSeconds(), TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new IOException("AI request was cancelled.");
        } catch (TimeoutException e) {
            pending.cancel(true);
            throw new IOException("AI request timed out. No automatic retry was made.");
        } catch (ExecutionException e) {
            pending.cancel(true);
            if (hasCause(e, ResponseTooLargeException.class)) {
                throw new IOException("AI response exceeded the 256 KiB limit.");
            }
            if (hasCause(e, java.net.http.HttpTimeoutException.class)) {
                throw new IOException("AI request timed out. No automatic retry was made.");
            }
            // Transport exceptions may include untrusted server text; do not retain their causes.
            throw new IOException("AI request failed during transport. No automatic retry was made.");
        }
        int status = response.statusCode();
        if (status == 401 || status == 403) {
            throw new IOException("AI provider rejected the credentials or access permissions (HTTP " + status + ").");
        }
        if (status == 429) {
            throw new IOException("AI provider rate or quota limit reached (HTTP 429). No automatic retry was made.");
        }
        if (status < 200 || status >= 300) {
            throw new IOException("AI provider returned HTTP " + status + ". No automatic retry was made.");
        }
        return extractResponse(response.body());
    }

    private String requestBody(AiRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", settings.model());
        body.put("instructions", AiReport.instructions());
        body.put("input", request.payload());
        body.put("store", false);
        body.put("max_output_tokens", settings.maxOutputTokens());
        body.put("text", Map.of("format", Map.of("type", "json_schema",
                "name", "grading_assistant", "strict", true, "schema", AiReport.schema())));
        if (settings.model().equals("gpt-5") || settings.model().startsWith("gpt-5-")
                || settings.model().startsWith("gpt-5.")) {
            body.put("reasoning", Map.of("effort", "low"));
        }
        return Json.write(body);
    }

    private static String extractResponse(byte[] bytes) throws IOException {
        try {
            String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            Map<String, Object> envelope = Json.object(Json.read(json));
            if (!"completed".equals(envelope.get("status"))) {
                throw new IOException("AI provider did not complete the response. No report was saved.");
            }
            if (envelope.get("error") != null || envelope.get("incomplete_details") != null) {
                throw new IOException("AI provider returned an unsuccessful response. No report was saved.");
            }
            StringBuilder text = new StringBuilder();
            for (Object value : Json.array(envelope.get("output"))) {
                Map<String, Object> item = Json.object(value);
                String type = Json.string(item.get("type"));
                // Reasoning metadata is not the structured answer and is never displayed.
                if (type.equals("reasoning")) { continue; }
                if (!type.equals("message") || !"assistant".equals(item.get("role"))
                        || !"completed".equals(item.get("status"))) {
                    throw new IOException("AI provider returned an unexpected output. No report was saved.");
                }
                for (Object part : Json.array(item.get("content"))) {
                    Map<String, Object> content = Json.object(part);
                    String contentType = Json.string(content.get("type"));
                    if (contentType.equals("refusal")) {
                        throw new IOException("AI provider declined this request. No report was saved.");
                    }
                    if (!contentType.equals("output_text")) {
                        throw new IOException("AI provider returned an unexpected output. No report was saved.");
                    }
                    text.append(Json.string(content.get("text")));
                }
            }
            String answer = text.toString();
            // Schema-specific validation belongs to AiReport; transport still rejects non-JSON output.
            Json.object(Json.read(answer));
            return answer;
        } catch (IllegalArgumentException | CharacterCodingException e) {
            throw new IOException("AI provider returned invalid structured output. No report was saved.");
        }
    }

    private static boolean hasCause(Throwable failure, Class<? extends Throwable> type) {
        for (int depth = 0; failure != null && depth < 10; depth++, failure = failure.getCause()) {
            if (type.isInstance(failure)) { return true; }
        }
        return false;
    }

    /** Enforces the limit while bytes arrive, before an unbounded body can be allocated. */
    private static final class BoundedBodySubscriber implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private Flow.Subscription subscription;

        @Override
        public CompletionStage<byte[]> getBody() { return result; }

        @Override
        public void onSubscribe(Flow.Subscription value) {
            if (subscription != null) { value.cancel(); return; }
            subscription = value;
            value.request(1);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            if (result.isDone()) { return; }
            long incoming = 0;
            for (ByteBuffer buffer : buffers) { incoming += buffer.remaining(); }
            if (incoming > MAX_RESPONSE_BYTES - bytes.size()) {
                subscription.cancel();
                result.completeExceptionally(new ResponseTooLargeException());
                return;
            }
            for (ByteBuffer buffer : buffers) {
                byte[] chunk = new byte[buffer.remaining()];
                buffer.get(chunk);
                bytes.write(chunk, 0, chunk.length);
            }
            subscription.request(1);
        }

        @Override
        public void onError(Throwable failure) { result.completeExceptionally(failure); }

        @Override
        public void onComplete() { result.complete(bytes.toByteArray()); }
    }

    private static final class ResponseTooLargeException extends IOException { }
}

package ai;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;

/** Bounded HTTP requests; GroqProvider owns the request and response JSON format. */
final class AiHttpClient {
    static final int MAX_RESPONSE_BYTES = 256 * 1024;
    private final AiSettings settings;
    private final Function<String, String> environment;
    private final URI endpoint;
    private final HttpClient client;

    AiHttpClient(AiSettings settings, Function<String, String> environment, URI endpoint) {
        this(settings, environment, endpoint, HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(settings.timeoutSeconds())).build());
    }

    /** Package-only transport seam for offline localhost tests, not application configuration. */
    AiHttpClient(AiSettings settings, Function<String, String> environment, URI endpoint, HttpClient client) {
        this.settings = Objects.requireNonNull(settings);
        this.environment = Objects.requireNonNull(environment);
        this.endpoint = Objects.requireNonNull(endpoint);
        this.client = Objects.requireNonNull(client);
        if (client.followRedirects() != HttpClient.Redirect.NEVER) {
            throw new IllegalArgumentException("AI transport must not follow redirects.");
        }
    }

    byte[] post(String body) throws IOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new IOException("AI request was cancelled.");
        }
        String key = settings.key(environment);
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(settings.timeoutSeconds()))
                .header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        CompletableFuture<HttpResponse<byte[]>> pending =
                client.sendAsync(request, ignored -> new BoundedBodySubscriber());
        HttpResponse<byte[]> response;
        try {
            // The future completes after the body, so a stalled/chunked response is also bounded.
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
            // Do not retain exceptions that could contain credentials or untrusted server text.
            throw new IOException("AI request failed during transport. No automatic retry was made.");
        }
        int status = response.statusCode();
        if (status == 401 || status == 403) {
            throw new IOException("AI provider rejected the credentials or access permissions (HTTP " + status + ").");
        }
        if (status == 429) {
            throw new IOException("AI provider rate or quota limit reached (HTTP 429). "
                    + retryGuidance(response) + " No automatic retry was made.");
        }
        if (status == 413) {
            throw new IOException("AI request is too large for the provider (HTTP 413). "
                    + "Use student feedback for one question and shorten its assessment context, "
                    + "or check the provider's request limits. Raising the local character limit will not fix this. "
                    + "No automatic retry was made.");
        }
        if (status < 200 || status >= 300) {
            String details = rejectionDetails(response.body());
            String guidance = details.contains("code: json_validate_failed")
                    ? " Groq could not generate the required JSON report format. No report was saved. You can retry manually."
                    : "";
            throw new IOException("AI provider returned HTTP " + status + details + "." + guidance
                    + " No automatic retry was made.");
        }
        return response.body();
    }

    /** Groq's Retry-After header gives seconds to wait; never show raw provider text. */
    private static String retryGuidance(HttpResponse<?> response) {
        try {
            long seconds = response.headers().firstValueAsLong("Retry-After").orElse(-1);
            if (seconds >= 0) {
                return "Groq suggests waiting " + seconds + (seconds == 1 ? " second" : " seconds")
                        + " before trying again.";
            }
        } catch (NumberFormatException ignored) {
            // A missing or invalid wait time should not hide the rate-limit error.
        }
        return "Groq did not provide a usable retry time.";
    }

    /** Report only known machine labels; provider messages can echo keys, prompts or failed output. */
    private static String rejectionDetails(byte[] body) {
        try {
            Map<String, Object> envelope = Json.object(Json.read(new String(body, StandardCharsets.UTF_8)));
            Map<String, Object> error = Json.object(envelope.get("error"));
            StringJoiner details = new StringJoiner("; ");
            Object type = error.get("type");
            if (type instanceof String && Set.of("invalid_request_error", "authentication_error",
                    "permission_error", "not_found_error", "rate_limit_error", "server_error").contains(type)) {
                details.add("type: " + type);
            }
            Object code = error.get("code");
            if (code instanceof String && Set.of("json_validate_failed", "model_not_found", "model_decommissioned",
                    "model_permission_blocked", "unsupported_parameter", "invalid_parameter", "invalid_value",
                    "context_length_exceeded", "invalid_request_error").contains(code)) {
                details.add("code: " + code);
            }
            // Some provider errors name the parameter only in the message. Never display that raw text.
            String parameter = knownParameter(error.get("param"));
            if (parameter.isEmpty() && error.get("message") instanceof String message) {
                String lower = message.toLowerCase(Locale.ROOT);
                for (String candidate : REQUEST_PARAMETERS) {
                    if (lower.contains(candidate)) { parameter = candidate; break; }
                }
            }
            if (!parameter.isEmpty()) { details.add("parameter: " + parameter); }
            return details.length() == 0 ? "" : " (" + details + ")";
        } catch (IllegalArgumentException ignored) {
            return ""; // Malformed or unknown error bodies retain the safe HTTP status alone.
        }
    }

    private static final List<String> REQUEST_PARAMETERS = List.of("reasoning_format", "reasoning_effort",
            "response_format", "max_completion_tokens", "max_tokens", "messages", "temperature", "top_p", "stream", "model");

    private static String knownParameter(Object value) {
        if (!(value instanceof String parameter)) { return ""; }
        if (REQUEST_PARAMETERS.contains(parameter)) { return parameter; }
        if (parameter.startsWith("response_format.")) { return "response_format"; }
        return "";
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

    private static final class ResponseTooLargeException extends IOException {
        private static final long serialVersionUID = 1L;
    }
}

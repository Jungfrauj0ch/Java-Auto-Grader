package ai;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** AI-assisted with Codex: real local HTTP checks without a real provider, credential or billable request. */
public final class OpenAiProviderTest {
    private static final String KEY = "synthetic-provider-test-secret";
    private static final String ANSWER = "{\"summary\":\"Review only; marks remain unchanged.\"}";
    private static int checks;

    public static void main(String[] args) throws Exception {
        normalRequest();
        errorResponses();
        malformedResponses();
        sizeLimit();
        timeoutIncludesBody();
        interruptedRequest();
        missingCredentials();
        redirectsNeverFollowed();
        System.out.println("ALL " + checks + " OPENAI PROVIDER CHECKS PASSED");
    }

    private static void normalRequest() throws Exception {
        try (Server server = new Server(exchange -> respond(exchange, 200, completed(ANSWER)))) {
            AiRequest request = request();
            AtomicReference<String> requestedEnvironment = new AtomicReference<>();
            OpenAiProvider provider = new OpenAiProvider(settings(5), name -> {
                requestedEnvironment.set(name); return KEY;
            }, server.uri(), client());
            check(provider.review(request).equals(ANSWER), "returns only structured output text");
            check(server.calls.get() == 1, "one explicit request");
            check(requestedEnvironment.get().equals("TEST_AI_KEY"), "reads only configured environment name");
            check(server.authorization.get().equals("Bearer " + KEY), "key is sent in authorization header");
            check(server.method.get().equals("POST"), "uses POST");
            check(server.contentType.get().equals("application/json"), "JSON content type");
            Map<String, Object> wire = Json.object(Json.read(server.body.get()));
            check(wire.get("model").equals("gpt-5.6-terra"), "configured model");
            check(wire.get("instructions").equals(AiReport.instructions()), "trusted instructions separate from input");
            check(wire.get("input").equals(request.payload()), "sends preview payload exactly");
            check(Boolean.FALSE.equals(wire.get("store")), "provider storage disabled");
            check(wire.get("max_output_tokens").toString().equals("6000"), "token bound sent");
            check(!wire.containsKey("temperature"), "no unsupported temperature");
            check(Json.object(wire.get("reasoning")).get("effort").equals("low"), "gpt-5 low effort");
            Map<String, Object> format = Json.object(Json.object(wire.get("text")).get("format"));
            check(format.get("type").equals("json_schema") && Boolean.TRUE.equals(format.get("strict")),
                    "strict structured outputs");
            check(format.get("name").equals("grading_assistant"), "stable schema name");
            check(Json.write(format.get("schema")).equals(Json.write(AiReport.schema())), "complete expected schema");
            for (String local : List.of("private-run-id", "private-student", "private-input-hash", KEY)) {
                check(!server.body.get().contains(local), "local metadata and credentials omitted from payload");
            }
            new OpenAiProvider(new AiSettings("gpt-4.1-mini", "TEST_AI_KEY", 5, 6000, 32000),
                    ignored -> KEY, server.uri(), client()).review(request);
            check(!Json.object(Json.read(server.body.get())).containsKey("reasoning"),
                    "non-gpt-5 model does not receive reasoning option");
        }
    }

    private static void errorResponses() throws Exception {
        for (int status : new int[] {401, 403, 429, 500}) {
            try (Server server = new Server(exchange -> respond(exchange, status,
                    "{\"error\":{\"message\":\"" + KEY + " untrusted provider detail\"}}"))) {
                IOException error = reject(() -> server.provider(5).review(request()), "HTTP " + status);
                check(error.getMessage().contains(Integer.toString(status)), "status retained safely");
                check(server.calls.get() == 1, "provider errors are never retried");
                redacted(error);
            }
        }
    }

    private static void malformedResponses() throws Exception {
        List<String> invalid = new ArrayList<>();
        invalid.add("not JSON " + KEY);
        invalid.add("{\"status\":\"incomplete\",\"incomplete_details\":{\"reason\":\"" + KEY + "\"},\"output\":[]}");
        invalid.add("{\"status\":\"failed\",\"error\":{\"message\":\"" + KEY + "\"},\"output\":[]}");
        invalid.add("{\"status\":\"completed\",\"error\":{\"message\":\"" + KEY + "\"},\"output\":[]}");
        invalid.add("{\"status\":\"completed\",\"output\":[]}");
        invalid.add(completed("not JSON " + KEY));
        invalid.add(completed("[\"not an object\"]"));
        invalid.add(completed("{\"duplicate\":1,\"duplicate\":2}"));
        invalid.add(completed(ANSWER).replace("\"output_text\"", "\"refusal\""));
        invalid.add(completed(ANSWER).replace("\"assistant\"", "\"user\""));
        invalid.add(completed(ANSWER).replace("\"output_text\"", "\"unexpected\""));
        invalid.add("{\"output_text\":" + Json.write(ANSWER) + ",\"status\":\"completed\",\"output\":[]}");
        for (String body : invalid) {
            try (Server server = new Server(exchange -> respond(exchange, 200, body))) {
                redacted(reject(() -> server.provider(5).review(request()), "invalid response rejected"));
                check(server.calls.get() == 1, "invalid response not retried");
            }
        }
        String withReasoning = Json.write(Map.of("status", "completed", "output", List.of(
                Map.of("type", "reasoning", "summary", List.of(Map.of("text", KEY))),
                message(ANSWER))));
        try (Server server = new Server(exchange -> respond(exchange, 200, withReasoning))) {
            check(server.provider(5).review(request()).equals(ANSWER), "reasoning metadata is not returned");
        }
    }

    private static void sizeLimit() throws Exception {
        String prefix = completed("{}");
        String exactly = completed("{\"text\":\"" + "a".repeat(OpenAiProvider.MAX_RESPONSE_BYTES
                - prefix.getBytes(StandardCharsets.UTF_8).length - 13) + "\"}");
        // Construct an exact byte boundary without depending on JSON-map field ordering.
        int missing = OpenAiProvider.MAX_RESPONSE_BYTES - exactly.getBytes(StandardCharsets.UTF_8).length;
        exactly = exactly.replace("\"text\":\"", "\"text\":\"" + "a".repeat(missing));
        final String boundary = exactly;
        check(boundary.getBytes(StandardCharsets.UTF_8).length == OpenAiProvider.MAX_RESPONSE_BYTES,
                "fixture reaches exact byte cap");
        try (Server server = new Server(exchange -> respond(exchange, 200, boundary))) {
            check(!server.provider(5).review(request()).isBlank(), "response exactly at byte cap allowed");
        }
        for (String large : List.of(boundary + " ", "é".repeat(OpenAiProvider.MAX_RESPONSE_BYTES / 2 + 1))) {
            try (Server server = new Server(exchange -> {
                byte[] bytes = large.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, 0); // Chunked: no Content-Length shortcut.
                exchange.getResponseBody().write(bytes);
            })) {
                IOException error = reject(() -> server.provider(5).review(request()), "oversized response");
                check(error.getMessage().contains("256 KiB"), "streaming byte cap reports bounded failure");
            }
        }
    }

    private static void timeoutIncludesBody() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (Server server = new Server(exchange -> stalled(exchange, started, release))) {
            long began = System.nanoTime();
            IOException error = reject(() -> server.provider(1).review(request()), "body deadline");
            check(started.await(2, TimeUnit.SECONDS), "server sent headers and partial body");
            check(error.getMessage().contains("timed out"), "stalled body reports timeout");
            check(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began) < 6000,
                    "whole response deadline bounds a stalled body");
            check(server.calls.get() == 1, "timeout not retried");
        } finally { release.countDown(); }
    }

    private static void interruptedRequest() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean interruptRestored = new AtomicBoolean();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try (Server server = new Server(exchange -> stalled(exchange, started, release))) {
            Thread worker = new Thread(() -> {
                try { server.provider(20).review(request()); }
                catch (Throwable e) { failure.set(e); interruptRestored.set(Thread.currentThread().isInterrupted()); }
            }, "provider-interruption-test");
            worker.start();
            try {
                check(started.await(5, TimeUnit.SECONDS), "request reached local server");
                worker.interrupt();
                worker.join(5000);
                check(!worker.isAlive(), "interruption stops waiting for body");
                check(failure.get() instanceof IOException, "interruption exposes safe checked failure");
                check(interruptRestored.get(), "interrupted flag restored");
                redacted(failure.get());
            } finally { release.countDown(); worker.interrupt(); worker.join(5000); }
        }
        try (Server server = new Server(exchange -> respond(exchange, 200, completed(ANSWER)))) {
            Thread.currentThread().interrupt();
            try {
                reject(() -> server.provider(5).review(request()), "already interrupted");
                check(Thread.currentThread().isInterrupted(), "pre-existing interrupt retained");
                check(server.calls.get() == 0, "already cancelled request is not sent");
            } finally { Thread.interrupted(); }
        }
    }

    private static void missingCredentials() throws Exception {
        try (Server server = new Server(exchange -> respond(exchange, 200, completed(ANSWER)))) {
            for (String key : new String[] {null, "", " \t", "invalid\n" + KEY}) {
                try {
                    new OpenAiProvider(settings(5), ignored -> key, server.uri(), client()).review(request());
                    throw new AssertionError("invalid key accepted");
                } catch (IllegalStateException expected) {
                    check(expected.getMessage().contains("TEST_AI_KEY"), "configuration guidance names variable");
                    redacted(expected);
                }
            }
            check(server.calls.get() == 0, "invalid credentials rejected before network");
        }
    }

    private static void redirectsNeverFollowed() throws Exception {
        try (Server target = new Server(exchange -> respond(exchange, 200, completed(ANSWER)));
             Server server = new Server(exchange -> {
                 exchange.getResponseHeaders().add("Location", target.uri().toString());
                 respond(exchange, 302, "untrusted redirect " + KEY);
             })) {
            redacted(reject(() -> server.provider(5).review(request()), "redirect rejected"));
            check(target.calls.get() == 0, "redirect destination never receives credentials");
            try {
                new OpenAiProvider(settings(5), ignored -> KEY, server.uri(),
                        HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).build());
                throw new AssertionError("unsafe client accepted");
            } catch (IllegalArgumentException expected) { check(true, "redirecting injection rejected"); }
        }
    }

    private static AiSettings settings(int seconds) {
        return new AiSettings("gpt-5.6-terra", "TEST_AI_KEY", seconds, 6000, 32000);
    }
    private static HttpClient client() {
        return HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    }
    private static AiRequest request() {
        return new AiRequest(AiTask.STUDENT_FEEDBACK, "private-run-id", "private-student",
                "Explain the observed failure.", "{\"parts\":[]}", "private-input-hash", Set.of());
    }
    private static Map<String, Object> message(String text) {
        return Map.of("type", "message", "role", "assistant", "status", "completed",
                "content", List.of(Map.of("type", "output_text", "text", text)));
    }
    private static String completed(String text) {
        return Json.write(Map.of("status", "completed", "output", List.of(message(text))));
    }
    private static void respond(HttpExchange exchange, int status, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
    private static void stalled(HttpExchange exchange, CountDownLatch started, CountDownLatch release)
            throws Exception {
        exchange.sendResponseHeaders(200, 0);
        exchange.getResponseBody().write('{');
        exchange.getResponseBody().flush();
        started.countDown();
        release.await(15, TimeUnit.SECONDS);
    }
    private static IOException reject(Action action, String message) throws Exception {
        try { action.run(); }
        catch (IOException expected) {
            check(expected.getMessage() != null && !expected.getMessage().isBlank(), message); return expected;
        }
        throw new AssertionError(message);
    }
    private static void redacted(Throwable error) {
        StringWriter text = new StringWriter();
        error.printStackTrace(new PrintWriter(text));
        check(!text.toString().contains(KEY), "credentials excluded from complete error chain");
        check(!text.toString().contains("untrusted provider detail"), "raw provider detail excluded from errors");
    }
    private static void check(boolean condition, String description) {
        if (!condition) { throw new AssertionError(description); }
        checks++;
    }
    @FunctionalInterface private interface Action { void run() throws Exception; }
    @FunctionalInterface private interface Handler { void handle(HttpExchange exchange) throws Exception; }

    private static final class Server implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "offline-provider-server"); thread.setDaemon(true); return thread;
        });
        final AtomicInteger calls = new AtomicInteger();
        final AtomicReference<String> body = new AtomicReference<>();
        final AtomicReference<String> authorization = new AtomicReference<>();
        final AtomicReference<String> method = new AtomicReference<>();
        final AtomicReference<String> contentType = new AtomicReference<>();

        Server(Handler handler) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(executor);
            server.createContext("/responses", exchange -> {
                try {
                    calls.incrementAndGet();
                    body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                    method.set(exchange.getRequestMethod());
                    contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
                    handler.handle(exchange);
                } catch (Exception ignored) {
                    // Client cancellation intentionally closes the connection during boundary tests.
                } finally { exchange.close(); }
            });
            server.start();
        }
        URI uri() { return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/responses"); }
        OpenAiProvider provider(int seconds) {
            return new OpenAiProvider(settings(seconds), ignored -> KEY, uri(), client());
        }
        @Override public void close() {
            server.stop(0);
            executor.shutdownNow();
        }
    }
}

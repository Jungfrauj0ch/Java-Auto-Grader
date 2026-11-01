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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Synthetic localhost requests only; no real credentials, provider calls or charges. */
public final class GroqProviderTest {
    private static final String KEY = "synthetic-groq-test-secret";
    private static final String ANSWER = "{\"findings\":[{\"next_step\":\"Re-run the supplied test case.\","
            + "\"evidence_ids\":[\"E0001\"]}]}";
    private static int checks;

    public static void main(String[] args) throws Exception {
        normalRequest();
        studentFeedbackRequest();
        requestSpecificSchema();
        alternativeModels();
        qwenBudgetRejection();
        gptOssFormatRejection();
        rejectedResponses();
        oversizedRequest();
        safeErrorDiagnostics();
        reportValidation();
        transportBoundaries();
        sizeBoundary();
        timeoutIncludesBody();
        interruptedRequest();
        System.out.println("GroqProviderTest: " + checks + " checks passed.");
    }

    private static void normalRequest() throws Exception {
        try (Server server = new Server(exchange -> respond(exchange, 200, completed(ANSWER)))) {
            AtomicReference<String> keyName = new AtomicReference<>();
            GroqProvider provider = new GroqProvider(settings(), name -> {
                keyName.set(name); return KEY;
            }, server.uri(), client());
            String response = provider.review(request());
            check(response.equals(ANSWER), "returns answer without reasoning metadata");
            check(server.calls.get() == 1, "one explicit request");
            check(keyName.get().equals("TEST_GROQ_KEY"), "reads only the selected key variable");
            check(server.authorization.get().equals("Bearer " + KEY), "bearer authentication");
            check(server.method.get().equals("POST"), "POST request");
            check(server.contentType.get().equals("application/json"), "JSON content type");
            Map<String, Object> wire = Json.object(Json.read(server.body.get()));
            check(wire.get("model").equals("openai/gpt-oss-20b"), "configured Groq model");
            check(wire.get("max_completion_tokens").toString().equals("3000"), "completion token bound");
            check(Boolean.FALSE.equals(wire.get("stream")), "non-streaming response");
            check(wire.get("reasoning_effort").equals("low"), "supported gpt-oss reasoning level");
            check(!wire.containsKey("reasoning_format"), "GPT-OSS 20b does not receive unsupported reasoning_format");
            List<?> messages = Json.array(wire.get("messages"));
            check(messages.size() == 2, "only trusted instructions and preview evidence");
            check(Json.object(messages.get(0)).equals(Map.of("role", "system", "content", AiReport.instructions())),
                    "instructions remain separate from untrusted evidence");
            check(Json.object(messages.get(1)).equals(Map.of("role", "user", "content", request().payload())),
                    "sends the exact preview");
            Map<String, Object> format = Json.object(wire.get("response_format"));
            Map<String, Object> schema = Json.object(format.get("json_schema"));
            check(format.get("type").equals("json_schema") && Boolean.TRUE.equals(schema.get("strict")),
                    "strict schema requested");
            check(schema.get("name").equals("grading_assistant"), "stable schema name");
            check(Json.write(schema.get("schema")).equals(Json.write(AiReport.schema(request()))), "same report schema");
            for (String unwanted : List.of("store", "tools", "tool_choice", "max_output_tokens", "reasoning", "temperature")) {
                check(!wire.containsKey(unwanted), "omits unsupported or unnecessary " + unwanted);
            }
            for (String local : List.of("private-run", "private-student", request().inputHash(), KEY)) {
                check(!server.body.get().contains(local), "local metadata and credentials omitted from payload");
            }
            AiReport report = new AiReviewService(settings(), provider).generate(request());
            check(report.findings().get(0).nextStep().equals("Re-run the supplied test case.")
                            && report.findings().get(0).explanation().contains("[E0001] Q1a test 1: FAILED.")
                            && report.observedFacts().equals(AiFacts.summary(request())),
                    "provider works through existing review service with Java-generated observations");
            check(report.model().equals(settings().model()), "selected model retained in report");
        }
    }

    private static void requestSpecificSchema() throws Exception {
        try (Server server = new Server(exchange -> respond(exchange, 200, completed("{\"findings\":[]}")))) {
            GroqProvider provider = server.provider();
            String evidence = Json.write(Map.of("records", List.of(
                    Map.of("id", "E0009", "kind", "diagnostic_code", "code", "MISSING_HEADER", "severity", "INFO"),
                    Map.of("id", "E0004", "kind", "test_result", "part", "Q1a", "test_number", 1, "outcome", "PASSED"))));
            AiRequest other = new AiRequest(AiTask.CLASS_REVIEW, "private-run", "", "", evidence,
                    AiRequest.hash(AiTask.CLASS_REVIEW, "", evidence), Set.of("E0009", "E0004"));
            for (AiRequest preview : List.of(request(), other)) {
                provider.review(preview);
                Map<String, Object> wire = Json.object(Json.read(server.body.get()));
                Map<String, Object> format = Json.object(wire.get("response_format"));
                Map<String, Object> schema = Json.object(Json.object(format.get("json_schema")).get("schema"));
                Map<String, Object> findings = Json.object(Json.object(schema.get("properties")).get("findings"));
                Map<String, Object> fields = Json.object(Json.object(findings.get("items")).get("properties"));
                Map<String, Object> ids = Json.object(fields.get("evidence_ids"));
                List<?> permitted = Json.array(Json.object(ids.get("items")).get("enum"));
                check(permitted.equals(preview.evidenceIds().stream().sorted().toList()),
                        "wire schema lists exactly this preview's evidence IDs in stable order");
                check(!permitted.contains("E9999"), "invented evidence IDs are excluded by the response schema");
                check(!preview.equals(other) || permitted.equals(List.of("E0004", "E0009")),
                        "passing results and supporting diagnostics remain permitted citations");
                check(Json.object(schema.get("properties")).keySet().equals(Set.of("findings"))
                                && fields.keySet().equals(Set.of("next_step", "evidence_ids")),
                        "schema leaves Java-owned facts out of model output");
            }
            check(server.calls.get() == 2, "each explicit preview uses one request with its own schema");
        }
    }

    private static void studentFeedbackRequest() throws Exception {
        AiRequest base = request();
        Map<String, Object> scoped = Json.object(Json.read(base.evidenceJson()));
        scoped.put("scope", "one_question");
        scoped.put("question", "Q1");
        String evidence = Json.write(scoped);
        AiRequest student = new AiRequest(AiTask.STUDENT_FEEDBACK, base.runId(), "private-student", base.context(),
                evidence, AiRequest.hash(AiTask.STUDENT_FEEDBACK, base.context(), evidence), base.evidenceIds());
        Map<String, Object> answer = Json.object(Json.read(ANSWER));
        try (Server server = new Server(exchange -> respond(exchange, 200, completed(Json.write(answer))))) {
            AiReport report = new AiReviewService(settings(), server.provider()).generate(student);
            check(report.ratings().isEmpty() && report.findings().size() == 1,
                    "descriptive student feedback passes through the HTTP provider and report validation");
            Map<String, Object> wire = Json.object(Json.read(server.body.get()));
            Map<String, Object> format = Json.object(wire.get("response_format"));
            Map<String, Object> schema = Json.object(Json.object(format.get("json_schema")).get("schema"));
            Map<String, Object> properties = Json.object(schema.get("properties"));
            check(properties.keySet().equals(Set.of("findings")), "student request uses the same simple findings schema");
            check(Boolean.FALSE.equals(schema.get("additionalProperties"))
                            && Json.array(schema.get("required")).equals(List.of("findings")),
                    "wire schema excludes numerical scores and undeclared fields");
            check(!report.text().contains(" / 5") && report.text().contains("Feedback (AI)"),
                    "generated student download contains advice without a numeric score scale");
            check(!server.body.get().contains("private-student"), "student local identity is not sent with feedback");
            check(server.calls.get() == 1, "feedback uses the same single explicit provider call");
        }
    }

    private static void alternativeModels() throws Exception {
        for (String model : List.of("openai/gpt-oss-120b", "qwen/qwen3.8-27b", "future/model")) {
            try (Server server = new Server(exchange -> respond(exchange, 200, completed(ANSWER)))) {
                AiSettings selected = new AiSettings(model, "TEST_GROQ_KEY", 5, 3000, 16000);
                GroqProvider provider = new GroqProvider(selected, ignored -> KEY, server.uri(), client());
                AiReport report = new AiReviewService(selected, provider).generate(request());
                check(report.model().equals(model), "report preserves the selected alternative model");
                check(server.calls.get() == 1, "alternative model makes one call without a fallback");
                Map<String, Object> wire = Json.object(Json.read(server.body.get()));
                check(wire.get("model").equals(model), "selected model sent unchanged");
                check(((Number) wire.get("max_completion_tokens")).intValue() == 3000,
                        "alternative model retains the configured completion budget");
                List<?> messages = Json.array(wire.get("messages"));
                check(Json.object(messages.get(1)).get("content").equals(request().payload()),
                        "alternative model receives the exact preview evidence");
                Map<String, Object> format = Json.object(wire.get("response_format"));
                Map<String, Object> schema = Json.object(format.get("json_schema"));
                check(format.get("type").equals("json_schema") && Boolean.TRUE.equals(schema.get("strict")),
                        "alternative model still requests strict structured output");
                check(Json.write(schema.get("schema")).equals(Json.write(AiReport.schema(request()))),
                        "alternative model uses the same report schema");
                if (model.equals("future/model")) {
                    check(!wire.containsKey("reasoning_effort"), "unknown models receive no unsupported reasoning option");
                } else if (model.equals("qwen/qwen3.8-27b")) {
                    check("none".equals(wire.get("reasoning_effort")), "Qwen disables reasoning to reserve tokens for JSON");
                } else {
                    check("low".equals(wire.get("reasoning_effort")), "GPT-OSS 120b retains low reasoning effort");
                }
                if (model.equals("qwen/qwen3.8-27b")) {
                    check("hidden".equals(wire.get("reasoning_format")),
                            "Qwen explicitly keeps reasoning outside strict JSON output");
                } else {
                    check(!wire.containsKey("reasoning_format"),
                            "GPT-OSS and unknown models receive no unsupported reasoning_format");
                }
            }
        }
    }

    private static void qwenBudgetRejection() throws Exception {
        String body = Json.write(Map.of("error", Map.of("type", "invalid_request_error",
                "code", "json_validate_failed", "message", "Check max_completion_tokens. " + KEY,
                "failed_generation", "PRIVATE_STUDENT_OUTPUT")));
        try (Server server = new Server(exchange -> respond(exchange, 400, body))) {
            AiSettings selected = new AiSettings("qwen/qwen3.8-27b", "TEST_GROQ_KEY", 5, 3000, 16000);
            GroqProvider provider = new GroqProvider(selected, ignored -> KEY, server.uri(), client());
            IOException failure = reject(() -> new AiReviewService(selected, provider).generate(request()),
                    "Qwen JSON validation failure cannot become a report");
            check(failure.getMessage().contains("code: json_validate_failed")
                    && failure.getMessage().contains("parameter: max_completion_tokens"), "safe budget hint retained");
            check(!failure.getMessage().contains("PRIVATE_STUDENT_OUTPUT"), "failed generation stays private");
            check(server.calls.get() == 1, "Qwen failure makes no retry or fallback request");
            Map<String, Object> wire = Json.object(Json.read(server.body.get()));
            check(wire.get("model").equals(selected.model()) && wire.get("reasoning_effort").equals("none")
                    && ((Number) wire.get("max_completion_tokens")).intValue() == 3000,
                    "failure does not change the selected model, mode or budget");
        }
    }

    private static void gptOssFormatRejection() throws Exception {
        String privateText = "PRIVATE_STUDENT_OUTPUT " + KEY + " untrusted provider detail";
        String body = Json.write(Map.of("error", Map.of("type", "invalid_request_error",
                "code", "json_validate_failed", "param", "response_format", "message", privateText,
                "failed_generation", privateText)));
        try (Server server = new Server(exchange -> respond(exchange, 400, body))) {
            AiSettings selected = new AiSettings("openai/gpt-oss-120b", "TEST_GROQ_KEY", 5, 3000, 16000);
            GroqProvider provider = new GroqProvider(selected, ignored -> KEY, server.uri(), client());
            IOException failure = reject(() -> new AiReviewService(selected, provider).generate(request()),
                    "GPT-OSS rejected JSON cannot become a saved report");
            String message = failure.getMessage();
            check(message.contains("HTTP 400") && message.contains("code: json_validate_failed")
                            && message.contains("type: invalid_request_error") && message.contains("parameter: response_format"),
                    "format failure retains safe HTTP, code, type and parameter details");
            check(message.contains("Groq could not generate the required JSON report format")
                            && message.contains("No report was saved") && message.contains("retry manually")
                            && message.contains("No automatic retry was made"),
                    "format failure explains what happened and leaves retries to the user");
            check(!message.contains("PRIVATE_STUDENT_OUTPUT"), "format explanation excludes failed generation and raw provider text");
            check(server.calls.get() == 1, "GPT-OSS format failure makes exactly one request without fallback");
            Map<String, Object> wire = Json.object(Json.read(server.body.get()));
            check(wire.get("model").equals(selected.model()) && wire.get("reasoning_effort").equals("low")
                            && ((Number) wire.get("max_completion_tokens")).intValue() == 3000,
                    "format failure does not change the model or completion budget");
        }
        String messageOnly = Json.write(Map.of("error", Map.of("message", "json_validate_failed " + privateText)));
        try (Server server = new Server(exchange -> respond(exchange, 400, messageOnly))) {
            IOException failure = reject(() -> server.provider().review(request()), "raw error text cannot select format guidance");
            check(!failure.getMessage().contains("required JSON report format"),
                    "specific guidance requires an allowlisted error code, not provider prose");
            check(server.calls.get() == 1, "unclassified rejection is also never retried");
        }
    }

    private static void rejectedResponses() throws Exception {
        for (int status : new int[] {400, 401, 403, 429, 500}) {
            try (Server server = new Server(exchange -> respond(exchange, status,
                    "{\"error\":{\"message\":\"" + KEY + " untrusted provider detail\"}}"))) {
                IOException failure = reject(() -> server.provider().review(request()), "HTTP " + status);
                check(failure.getMessage().contains(Integer.toString(status)), "safe HTTP status shown");
                check(server.calls.get() == 1, "provider failure is not retried");
            }
        }
        List<String> invalid = new ArrayList<>(List.of(
                "not JSON " + KEY,
                "{\"choices\":[]}",
                "{\"choices\":[{},{}]}",
                "{\"error\":{\"message\":\"" + KEY + "\"},\"choices\":[]}",
                completed("not JSON " + KEY), completed("[]"), completed(""),
                completed("{\"duplicate\":1,\"duplicate\":2}"),
                completed(ANSWER).replace("\"stop\"", "\"length\""),
                completed(ANSWER).replace("\"stop\"", "\"tool_calls\""),
                completed(ANSWER).replace("\"assistant\"", "\"user\"")));
        for (String extra : List.of("refusal", "function_call", "tool_calls")) {
            Map<String, Object> message = new java.util.LinkedHashMap<>();
            message.put("role", "assistant"); message.put("content", ANSWER);
            message.put(extra, extra.equals("tool_calls") ? List.of(Map.of("id", KEY)) : KEY);
            invalid.add(Json.write(Map.of("choices", List.of(Map.of("finish_reason", "stop", "message", message)))));
        }
        for (String body : invalid) {
            try (Server server = new Server(exchange -> respond(exchange, 200, body))) {
                reject(() -> server.provider().review(request()), "malformed, refused or incomplete response");
                check(server.calls.get() == 1, "invalid output not retried");
            }
        }
        try (Server server = new Server(exchange -> {
            exchange.sendResponseHeaders(200, 2);
            exchange.getResponseBody().write(new byte[] {(byte) 0xc3, 0x28});
        })) {
            reject(() -> server.provider().review(request()), "invalid UTF-8 rejected");
        }
    }

    private static void oversizedRequest() throws Exception {
        String privateText = "PRIVATE_STUDENT_CODE " + KEY;
        String body = Json.write(Map.of("error", Map.of("message", privateText, "param", "model")));
        try (Server server = new Server(exchange -> respond(exchange, 413, body))) {
            IOException failure = reject(() -> server.provider().review(request()), "oversized request");
            check(failure.getMessage().contains("too large") && failure.getMessage().contains("HTTP 413"),
                    "413 is clearly a request-size rejection");
            check(failure.getMessage().contains("one question") && failure.getMessage().contains("local character limit"),
                    "413 explains scope and the separate provider limit");
            check(!failure.getMessage().contains(privateText) && !failure.getMessage().contains("parameter: model"),
                    "413 does not leak code or mislabel the model as the problem");
            check(server.calls.get() == 1, "oversized request is never retried automatically");
        }
    }

    private static void reportValidation() throws Exception {
        // JSON syntax alone is insufficient: AiReport validates shape and evidence references.
        String privateText = "PRIVATE_STUDENT_OUTPUT " + KEY + " untrusted provider detail";
        Map<String, String> answers = Map.of(
                Json.write(Map.of("summary", privateText)), "The report must contain only the findings field.",
                Json.write(Map.of("findings", List.of(Map.of("next_step", privateText,
                        "evidence_ids", List.of(privateText))))),
                "A suggestion cites an evidence ID that was not in the preview.");
        for (var example : answers.entrySet()) {
            String answer = example.getKey();
            try (Server server = new Server(exchange -> respond(exchange, 200, completed(answer)))) {
                IOException failure = reject(() -> new AiReviewService(settings(), server.provider()).generate(request()),
                        "invalid report rejected by existing validation");
                check(failure.getMessage().contains(example.getValue()), "safe validation reason reaches the caller");
                check(failure.getMessage().contains("No grades were changed"), "grading remains independent");
                check(!failure.getMessage().contains("PRIVATE_STUDENT_OUTPUT"), "validation error excludes student text");
                check(server.calls.get() == 1, "report validation failure does not retry or fall back");
            }
        }
    }

    private static void safeErrorDiagnostics() throws Exception {
        String privateText = "PRIVATE_STUDENT_OUTPUT " + KEY + " untrusted provider detail";
        for (String parameter : List.of("reasoning_format", "reasoning_effort", "response_format", "max_completion_tokens")) {
            String body = Json.write(Map.of("error", Map.of("type", "invalid_request_error",
                    "param", parameter, "message", privateText, "failed_generation", privateText)));
            checkErrorDiagnostic(body, privateText, "parameter: " + parameter, "type: invalid_request_error");
        }
        // Some provider responses name the rejected parameter only in their message.
        checkErrorDiagnostic(Json.write(Map.of("error", Map.of("message", "Unsupported reasoning_format. " + privateText))),
                privateText, "parameter: reasoning_format");
        for (String code : List.of("json_validate_failed", "model_not_found", "model_decommissioned")) {
            String body = Json.write(Map.of("error", Map.of("code", code, "message", privateText,
                    "param", privateText, "type", privateText, "failed_generation", privateText)));
            checkErrorDiagnostic(body, privateText, "code: " + code);
        }
        String unknown = Json.write(Map.of("error", Map.of("code", privateText, "type", privateText,
                "param", privateText, "message", privateText, "failed_generation", privateText)));
        String unknownMessage = checkErrorDiagnostic(unknown, privateText);
        check(!unknownMessage.contains("parameter:") && !unknownMessage.contains("type:") && !unknownMessage.contains("code:"),
                "unknown error metadata is omitted rather than echoed");
        String malformedMessage = checkErrorDiagnostic("not JSON " + privateText, privateText);
        check(!malformedMessage.contains("parameter:") && !malformedMessage.contains("code:"),
                "malformed provider errors retain a safe status-only fallback");

        for (int status : new int[] {401, 403, 429}) {
            String body = Json.write(Map.of("error", Map.of("code", "model_not_found", "param", "reasoning_format",
                    "type", "invalid_request_error", "message", privateText, "failed_generation", privateText)));
            try (Server server = new Server(exchange -> respond(exchange, status, body))) {
                IOException failure = reject(() -> server.provider().review(request()), "existing credential/quota error");
                check(failure.getMessage().contains("HTTP " + status), "credential/quota status remains visible");
                check(!failure.getMessage().contains("parameter:") && !failure.getMessage().contains("code:"),
                        "credential/quota handling is not replaced by generic provider diagnostics");
                check(!failure.getMessage().contains("PRIVATE_STUDENT_OUTPUT"), "credential/quota error excludes student text");
                check(server.calls.get() == 1, "credential/quota error makes no automatic retry");
            }
        }
    }

    private static String checkErrorDiagnostic(String body, String privateText, String... expected) throws Exception {
        try (Server server = new Server(exchange -> respond(exchange, 400, body))) {
            IOException failure = reject(() -> server.provider().review(request()), "safe HTTP 400 diagnostic");
            String message = failure.getMessage();
            check(message.contains("HTTP 400"), "diagnostic keeps original HTTP status");
            for (String hint : expected) { check(message.contains(hint), "known provider hint retained: " + hint); }
            check(!message.contains(privateText) && !message.contains("PRIVATE_STUDENT_OUTPUT"),
                    "provider error never exposes student text or failed generation");
            check(server.calls.get() == 1, "diagnostic failure makes one call without fallback");
            return message;
        }
    }

    private static void transportBoundaries() throws Exception {
        try (Server server = new Server(exchange -> respond(exchange, 200,
                "x".repeat(AiHttpClient.MAX_RESPONSE_BYTES + 1)))) {
            check(reject(() -> server.provider().review(request()), "oversized body").getMessage().contains("256 KiB"),
                    "Groq uses the shared response byte cap");
        }
        try (Server server = new Server(exchange -> respond(exchange, 200, completed(ANSWER)))) {
            for (String key : new String[] {null, "", " \t", "invalid\n" + KEY, "x".repeat(1001)}) {
                try {
                    new GroqProvider(settings(), ignored -> key, server.uri(), client()).review(request());
                    throw new AssertionError("invalid credentials accepted");
                } catch (IllegalStateException expected) {
                    check(expected.getMessage().contains("TEST_GROQ_KEY"), "missing key guidance names environment variable");
                    redacted(expected);
                }
            }
            check(server.calls.get() == 0, "missing credentials do not send a request");
            Thread.currentThread().interrupt();
            try {
                reject(() -> server.provider().review(request()), "cancelled before request");
                check(Thread.currentThread().isInterrupted(), "interrupt flag retained");
                check(server.calls.get() == 0, "already cancelled request not sent");
            } finally { Thread.interrupted(); }
        }
        try (Server target = new Server(exchange -> respond(exchange, 200, completed(ANSWER)));
             Server server = new Server(exchange -> {
                 exchange.getResponseHeaders().add("Location", target.uri().toString());
                 respond(exchange, 302, KEY);
             })) {
            reject(() -> server.provider().review(request()), "redirect rejected");
            check(target.calls.get() == 0, "redirect destination does not receive credentials");
            try {
                new GroqProvider(settings(), ignored -> KEY, server.uri(),
                        HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).build());
                throw new AssertionError("redirecting transport accepted");
            } catch (IllegalArgumentException expected) { check(true, "unsafe transport rejected"); }
        }
    }

    private static void sizeBoundary() throws Exception {
        String body = completed("{\"padding\":\"\"}");
        int padding = AiHttpClient.MAX_RESPONSE_BYTES - body.getBytes(StandardCharsets.UTF_8).length;
        final String boundary = completed("{\"padding\":\"" + "a".repeat(padding) + "\"}");
        check(boundary.getBytes(StandardCharsets.UTF_8).length == AiHttpClient.MAX_RESPONSE_BYTES,
                "fixture reaches exact byte limit");
        try (Server server = new Server(exchange -> respond(exchange, 200, boundary))) {
            check(!server.provider().review(request()).isBlank(), "response at exact byte cap accepted");
        }
        for (String oversized : List.of(boundary + " ", "é".repeat(AiHttpClient.MAX_RESPONSE_BYTES / 2 + 1))) {
            try (Server server = new Server(exchange -> {
                exchange.sendResponseHeaders(200, 0); // Chunked response has no Content-Length shortcut.
                exchange.getResponseBody().write(oversized.getBytes(StandardCharsets.UTF_8));
            })) {
                check(reject(() -> server.provider().review(request()), "chunked response cap")
                                .getMessage().contains("256 KiB"),
                        "response limit counts arriving bytes, including multibyte text");
            }
        }
    }

    private static void timeoutIncludesBody() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (Server server = new Server(exchange -> stalled(exchange, started, release))) {
            long began = System.nanoTime();
            IOException failure = reject(() -> server.provider(1).review(request()), "stalled response deadline");
            check(started.await(2, TimeUnit.SECONDS), "server sent headers and partial body");
            check(failure.getMessage().contains("timed out"), "deadline covers response body");
            check(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began) < 6000,
                    "whole response deadline bounds a stalled body");
            check(server.calls.get() == 1, "timeout is not retried");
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
                catch (Throwable error) {
                    failure.set(error);
                    interruptRestored.set(Thread.currentThread().isInterrupted());
                }
            }, "groq-interruption-test");
            worker.start();
            try {
                check(started.await(5, TimeUnit.SECONDS), "request reached local server");
                worker.interrupt();
                worker.join(5000);
                check(!worker.isAlive(), "interruption stops waiting for body");
                check(failure.get() instanceof IOException, "interruption returns a checked failure");
                check(interruptRestored.get(), "interrupt flag is restored");
                redacted(failure.get());
            } finally { release.countDown(); worker.interrupt(); worker.join(5000); }
        }
    }

    private static void stalled(HttpExchange exchange, CountDownLatch started, CountDownLatch release)
            throws Exception {
        exchange.sendResponseHeaders(200, 0);
        exchange.getResponseBody().write('{');
        exchange.getResponseBody().flush();
        started.countDown();
        release.await(15, TimeUnit.SECONDS);
    }

    private static AiSettings settings() {
        return settings(5);
    }
    private static AiSettings settings(int seconds) {
        return new AiSettings("openai/gpt-oss-20b", "TEST_GROQ_KEY", seconds, 3000, 16000);
    }
    private static HttpClient client() {
        return HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    }
    private static AiRequest request() {
        String context = "Explain the observed failure.";
        String evidence = "{\"records\":[{\"id\":\"E0001\",\"kind\":\"test_result\",\"part\":\"Q1a\","
                + "\"test_number\":1,\"outcome\":\"FAILED\"}]}";
        return new AiRequest(AiTask.CLASS_REVIEW, "private-run", "", context, evidence,
                AiRequest.hash(AiTask.CLASS_REVIEW, context, evidence), Set.of("E0001"));
    }
    private static String completed(String answer) {
        return Json.write(Map.of("choices", List.of(Map.of("finish_reason", "stop", "message",
                Map.of("role", "assistant", "content", answer, "reasoning", KEY)))));
    }
    private static void respond(HttpExchange exchange, int status, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
    private static IOException reject(Action action, String description) throws Exception {
        try { action.run(); }
        catch (IOException expected) {
            check(expected.getMessage() != null && !expected.getMessage().isBlank(), description);
            redacted(expected); return expected;
        }
        throw new AssertionError(description);
    }
    private static void redacted(Throwable error) {
        StringWriter text = new StringWriter();
        error.printStackTrace(new PrintWriter(text));
        check(!text.toString().contains(KEY) && !text.toString().contains("untrusted provider detail"),
                "no credential or raw provider detail in error chain");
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
            Thread thread = new Thread(runnable, "offline-groq-server");
            thread.setDaemon(true);
            return thread;
        });
        final AtomicInteger calls = new AtomicInteger();
        final AtomicReference<String> body = new AtomicReference<>();
        final AtomicReference<String> authorization = new AtomicReference<>();
        final AtomicReference<String> method = new AtomicReference<>();
        final AtomicReference<String> contentType = new AtomicReference<>();

        Server(Handler handler) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(executor);
            server.createContext("/chat/completions", exchange -> {
                try {
                    calls.incrementAndGet();
                    body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                    method.set(exchange.getRequestMethod());
                    contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
                    handler.handle(exchange);
                } catch (Exception ignored) {
                    // Cancellation/size-limit tests may close the connection while the server writes.
                } finally { exchange.close(); }
            });
            server.start();
        }
        URI uri() { return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/chat/completions"); }
        GroqProvider provider() { return new GroqProvider(settings(), ignored -> KEY, uri(), client()); }
        GroqProvider provider(int seconds) {
            return new GroqProvider(settings(seconds), ignored -> KEY, uri(), client());
        }
        @Override public void close() { server.stop(0); executor.shutdownNow(); }
    }
}

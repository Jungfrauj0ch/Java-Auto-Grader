package ui.cli;

import grading.GradeStatus;
import grading.GradingRun;
import grading.PartResult;
import grading.QuestionResult;
import grading.ResultStore;
import grading.StudentResult;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** AI-assisted with Codex: previews, flag validation and reviewed-input guards never invoke a live provider. */
public final class AiReviewCliTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("ai-review-cli-");
        try {
            Path results = root.resolve("results");
            Path config = Files.writeString(root.resolve("app.properties"),
                    "results.dir=" + results.toString().replace('\\', '/') + "\n"
                            + "ai.api.key.env=JAVA_GRADER_TEST_KEY_MUST_NOT_EXIST_61F4AE\n",
                    StandardCharsets.UTF_8);
            Path saved = new ResultStore(results).save(new GradingRun("20261020-120000",
                    LocalDateTime.of(2026, 10, 20, 12, 0), "synthetic fixture",
                    List.of(student("amy.student"), student("ben.student"), student("-amy"))));
            Path context = Files.writeString(root.resolve("context.txt"), "Check empty and duplicate list entries.");
            Map<String, String> before = snapshot(saved);
            Result preview = invoke(config, "ai-review");
            check(preview.code() == 0 && preview.err().isEmpty(), "default class preview needs no API credentials");
            check(preview.out().contains("Prompt version: grading-assistant-v5"),
                    "frontend backend preview identifies the revised advice instructions");
            check(preview.out().contains("Local preview only.") && preview.out().contains("Input hash: "),
                    "default operation explicitly explains its local-only boundary");
            String hash = preview.out().lines().filter(line -> line.startsWith("Preview hash: "))
                    .reduce((a, b) -> b).orElseThrow().substring("Preview hash: ".length());
            check(hash.matches("[0-9a-f]{64}"), "preview supplies a reproducible SHA-256 input guard");
            check(invoke(config, "ai-review", "--mode", "tests", "--context-file", context.toString()).code() == 0,
                    "test idea preview accepts assessment context");
            check(invoke(config, "ai-review", "--mode", "student", "--student", "amy.student",
                    "--run", saved.toString()).code() == 0, "student preview accepts exact username and saved path");
            check(invoke(config, "ai-review", "--mode", "student", "--student", "unknown").code() == 1,
                    "missing student is a clear operational failure");
            check(invoke(config, "ai-review", "--mode", "student", "--student=-amy").code() == 0,
                    "leading-dash exact username is supported without being parsed as another option");

            Result changed = invoke(config, "ai-review", "--generate", "--preview-hash", "0".repeat(64));
            check(changed.code() == 1 && changed.err().contains("changed after the preview"),
                    "changed preview hash is rejected before contacting a provider");
            Result noKey = invoke(config, "ai-review", "--generate", "--preview-hash", hash);
            check(noKey.code() == 1 && noKey.err().contains("JAVA_GRADER_TEST_KEY_MUST_NOT_EXIST_61F4AE"),
                    "explicit generation explains missing server credentials");
            check(!Files.exists(results.resolve(".ai-reviews")), "preview and failed generation do not publish reports");
            check(before.equals(snapshot(saved)), "all previews and failed generation preserve saved grading files");

            String originalConfig = Files.readString(config);
            Files.writeString(config, originalConfig + "ai.provider=groq\n");
            Result groqPreview = invoke(config, "ai-review");
            check(groqPreview.code() == 0 && groqPreview.out().contains("Groq / openai/gpt-oss-20b"),
                    "Groq preview displays the actual provider and model without a key");
            check(groqPreview.out().contains("Reasoning effort: low. Output limit: 3000 tokens."),
                    "GPT-OSS preview discloses its reasoning mode and completion limit");
            Files.writeString(config, originalConfig + "ai.model=qwen/qwen3.8-27b\n");
            Result qwenPreview = invoke(config, "ai-review");
            check(qwenPreview.code() == 0 && qwenPreview.out().contains("Reasoning effort: none. Output limit: 3000 tokens."),
                    "Qwen preview discloses disabled reasoning and unchanged completion limit");
            String inputHash = qwenPreview.out().lines().filter(line -> line.startsWith("Input hash: "))
                    .findFirst().orElseThrow().substring("Input hash: ".length());
            String oldQwenHash = sha256("groq\nqwen/qwen3.8-27b\n3000\n" + inputHash);
            check(invoke(config, "ai-review", "--generate", "--preview-hash", oldQwenHash)
                            .err().contains("changed after the preview"),
                    "approval from the old Qwen reasoning mode is rejected before credentials or network use");
            String qwenHash = sha256("groq\nqwen/qwen3.8-27b\nnone\n3000\n" + inputHash);
            check(qwenPreview.out().contains("Preview hash: " + qwenHash), "approval binds the actual reasoning mode");
            check(invoke(config, "ai-review", "--generate", "--preview-hash", qwenHash)
                            .err().contains("JAVA_GRADER_TEST_KEY_MUST_NOT_EXIST_61F4AE"),
                    "fresh Qwen preview passes the settings guard and reaches credential validation");
            check(!Files.exists(results.resolve(".ai-reviews")) && before.equals(snapshot(saved)),
                    "Qwen preview and failed generation leave reports and grading files untouched");
            Files.writeString(config, originalConfig + "ai.provider=openai\n");
            Result switched = invoke(config, "ai-review", "--generate", "--preview-hash", hash);
            check(switched.code() != 0 && switched.err().contains("Only Groq is supported"),
                    "stale OpenAI configuration is rejected before any network call");
            Files.writeString(config, originalConfig + "ai.model=different-model\n");
            check(invoke(config, "ai-review", "--generate", "--preview-hash", hash)
                            .err().contains("changed after the preview"),
                    "changing model also requires a new preview");
            String groqHash = groqPreview.out().lines().filter(line -> line.startsWith("Preview hash: "))
                    .reduce((a, b) -> b).orElseThrow().substring("Preview hash: ".length());
            Files.writeString(config, originalConfig + "ai.provider=groq\n");
            Result groqNoKey = invoke(config, "ai-review", "--generate", "--preview-hash", groqHash);
            check(groqNoKey.code() == 1 && groqNoKey.err().contains("JAVA_GRADER_TEST_KEY_MUST_NOT_EXIST_61F4AE"),
                    "Groq generation requires its configured credential without fallback");
            check(before.equals(snapshot(saved)), "Groq preview and rejection leave grades unchanged");
            Files.writeString(config, originalConfig);

            for (String[] invalid : List.of(
                    new String[]{"ai-review", "unexpected"},
                    new String[]{"ai-review", "--mode", "invalid"},
                    new String[]{"ai-review", "--mode", "student"},
                    new String[]{"ai-review", "--mode", "student", "--student="},
                    new String[]{"ai-review", "--student", "amy.student"},
                    new String[]{"ai-review", "--section", "G1"},
                    new String[]{"ai-review", "--details"},
                    new String[]{"ai-review", "--attempt", "folder"},
                    new String[]{"ai-review", "--preview-hash", hash},
                    new String[]{"ai-review", "--generate", "--preview-hash", "bad"},
                    new String[]{"report", "--generate"},
                    new String[]{"run", "--mode", "tests"},
                    new String[]{"diagnostics", "--context-file", context.toString()},
                    new String[]{"ai-review", "--mode"})) {
                Result result = invoke(config, invalid);
                check(result.code() == 2 && !result.err().isBlank(), "invalid usage rejected: " + Arrays.toString(invalid));
            }
            Path huge = Files.write(root.resolve("large-context.txt"), new byte[32 * 1024 + 1]);
            check(invoke(config, "ai-review", "--context-file", huge.toString()).code() == 2,
                    "oversized context is rejected before loading into a request");
            check(Arrays.equals(LaunchArguments.forBatch(new String[]{"ai-review"}), new String[]{"ai-review"}),
                    "legacy launcher recognizes AI command");
            check(Arrays.equals(LaunchArguments.forBatch(new String[]{"--mode", "tests", "ai-review"}),
                    new String[]{"--mode", "tests", "ai-review"}), "launcher skips new option values correctly");
            check(invoke(config, "help").out().contains("ai-review"), "AI command is discoverable in CLI help");
            System.out.println("AiReviewCliTest: " + checks + " checks passed.");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private static StudentResult student(String name) {
        PartResult part = new PartResult("Q1a", "Q1", "Q1aTester", 10, 5, GradeStatus.PARTIAL,
                List.of(), List.of(), "");
        return new StudentResult(name, "G1", List.of(new QuestionResult("Q1", 1, List.of(part))),
                0, List.of(), List.of());
    }

    private static Result invoke(Path config, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        List<String> command = new ArrayList<>(List.of("--config", config.toString()));
        command.addAll(Arrays.asList(args));
        int code = new GraderCli(new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8)).execute(command.toArray(String[]::new));
        return new Result(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private static String sha256(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static Map<String, String> snapshot(Path root) throws Exception {
        Map<String, String> hashes = new TreeMap<>();
        try (var paths = Files.walk(root)) {
            for (Path file : paths.filter(Files::isRegularFile).toList()) {
                hashes.put(root.relativize(file).toString(), HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))));
            }
        }
        return hashes;
    }

    private static void check(boolean condition, String description) {
        if (!condition) {
            throw new AssertionError(description);
        }
        checks++;
    }

    private record Result(int code, String out, String err) { }
}

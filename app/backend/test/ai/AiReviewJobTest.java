package ai;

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

import marking.GradeStatus;
import marking.GradingRun;
import marking.PartResult;
import marking.QuestionResult;
import marking.ResultStore;
import marking.StudentResult;

/* The frontend's AI job: local previews, option checks and report reopening, without a live provider. */
public final class AiReviewJobTest {
    private static final String MISSING_KEY = "JAVA_GRADER_TEST_KEY_MUST_NOT_EXIST_61F4AE";
    private static int checks;

    private AiReviewJobTest() {
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("ai-review-job-");
        try {
            Path results = root.resolve("results");
            Path config = Files.writeString(root.resolve("app.properties"),
                    "results.dir=" + results.toString().replace('\\', '/') + "\n"
                            + "ai.api.key.env=" + MISSING_KEY + "\n",
                    StandardCharsets.UTF_8);
            Path saved = new ResultStore(results).save(new GradingRun("20261020-120000",
                    LocalDateTime.of(2026, 10, 20, 12, 0), "synthetic fixture",
                    List.of(student("amy.student"), student("ben.student"), student("-amy"))));
            Path context = Files.writeString(root.resolve("context.txt"), "Check empty and duplicate list entries.");
            Map<String, String> before = snapshot(saved);

            previews(config, saved, context);
            String hash = lastValue(run(config.toString()).out(), AiReviewJob.PREVIEW_HASH_PREFIX);
            Result changed = run(config.toString(), "--generate", "--preview-hash", "0".repeat(64));
            check(changed.code() == 1 && changed.err().contains("changed after the preview"),
                    "a changed preview hash is rejected before contacting a provider");
            Result noKey = run(config.toString(), "--generate", "--preview-hash", hash);
            check(noKey.code() == 1 && noKey.err().contains(MISSING_KEY),
                    "explicit generation explains missing server credentials");
            check(!Files.exists(results.resolve(".ai-reviews")), "previews and failed generation publish no report");
            check(before.equals(snapshot(saved)), "previews and failed generation preserve saved grading files");

            providerSettings(config, results, saved, before, hash);
            invalidUsage(root, config, hash);
            System.out.println("AiReviewJobTest: " + checks + " checks passed.");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private static void previews(Path config, Path saved, Path context) {
        Result preview = run(config.toString());
        check(preview.code() == 0 && preview.err().isEmpty(), "the default class preview needs no API credentials");
        check(preview.out().contains("Prompt version: " + AiRequest.PROMPT_VERSION),
                "the preview identifies the advice instructions it will send");
        check(preview.out().contains("Local preview only.") && preview.out().contains(AiReviewJob.INPUT_HASH_PREFIX),
                "the default operation explains its local-only boundary");
        String hash = lastValue(preview.out(), AiReviewJob.PREVIEW_HASH_PREFIX);
        check(hash.matches("[0-9a-f]{64}") && lastValue(preview.out(), AiReviewJob.INPUT_HASH_PREFIX)
                        .matches("[0-9a-f]{64}"), "the preview supplies SHA-256 input and preview guards");
        check(lastValue(run(config.toString()).out(), AiReviewJob.PREVIEW_HASH_PREFIX).equals(hash),
                "the same saved evidence and settings give the same preview hash");
        check(run(config.toString(), "--mode", "tests", "--context-file", context.toString()).code() == 2,
                "removed test ideas are rejected before provider use");
        check(run(config.toString(), "--mode", "class", "--context-file", context.toString()).code() == 0,
                "class review still accepts assessment context");
        check(run(config.toString(), "--mode", "student", "--student", "amy.student", "--question", "Q1", "--run", saved.toString())
                .code() == 0, "a student preview accepts an exact username and a saved run folder");
        check(run(config.toString(), "--mode", "student", "--student", "amy.student", "--question", "Q1", "--run", "20261020-120000")
                .code() == 0, "a saved run id is resolved inside the results folder");
        check(run(config.toString(), "--mode", "student", "--student=-amy", "--question=Q1").code() == 0,
                "a username starting with '-' is not read as another option");
        check(run(config.toString(), "--mode", "student", "--student", "unknown", "--question", "Q1").code() == 1,
                "an unknown student is an operational failure");
        check(run(config.toString(), "--mode", "student", "--student", "amy.student", "--question", "Q99").code() == 1,
                "an unknown question is rejected rather than reviewing the whole student");
        Result firstQuestion = run(config.toString(), "--mode", "student", "--student", "amy.student", "--question=Q1");
        Result secondQuestion = run(config.toString(), "--mode", "student", "--student", "amy.student", "--question", "Q2");
        check(firstQuestion.code() == 0 && secondQuestion.code() == 0
                        && firstQuestion.out().contains("Q1a") && !firstQuestion.out().contains("Q2a")
                        && secondQuestion.out().contains("Q2a") && !secondQuestion.out().contains("Q1a"),
                "each preview includes only the selected question's recorded parts");
        String firstHash = lastValue(firstQuestion.out(), AiReviewJob.PREVIEW_HASH_PREFIX);
        check(!firstHash.equals(lastValue(secondQuestion.out(), AiReviewJob.PREVIEW_HASH_PREFIX)),
                "changing the question changes the preview hash");
        Result stale = run(config.toString(), "--mode", "student", "--student", "amy.student", "--question", "Q2",
                "--generate", "--preview-hash", firstHash);
        check(stale.code() == 1 && stale.err().contains("changed after the preview") && !stale.err().contains(MISSING_KEY),
                "a hash from another question is rejected before credentials or provider use");
        Result fresh = run(config.toString(), "--mode", "student", "--student", "amy.student", "--question", "Q2",
                "--generate", "--preview-hash", lastValue(secondQuestion.out(), AiReviewJob.PREVIEW_HASH_PREFIX));
        check(fresh.code() == 1 && fresh.err().contains(MISSING_KEY),
                "the matching question preview reaches credential checks without a live request");
        check(run(config.toString(), "--run", "missing-run").code() == 1, "an unknown run is an operational failure");
    }

    // The preview hash binds the provider, model and output budget, so changing any of them needs a new preview.
    private static void providerSettings(Path config, Path results, Path saved, Map<String, String> before,
            String hash) throws Exception {
        String original = Files.readString(config);
        Files.writeString(config, original + "ai.provider=groq\n");
        Result groq = run(config.toString());
        check(groq.code() == 0 && groq.out().contains("Groq / openai/gpt-oss-20b"),
                "a Groq preview names the actual provider and model without a key");
        check(groq.out().contains("Reasoning effort: low. Output limit: 3000 tokens."),
                "a GPT-OSS preview discloses its reasoning mode and completion limit");

        Files.writeString(config, original + "ai.model=qwen/qwen3.8-27b\n");
        Result qwen = run(config.toString());
        check(qwen.code() == 0 && qwen.out().contains("Reasoning effort: none. Output limit: 3000 tokens."),
                "a Qwen preview discloses disabled reasoning and the same completion limit");
        String inputHash = lastValue(qwen.out(), AiReviewJob.INPUT_HASH_PREFIX);
        String withoutReasoning = sha256("groq\nqwen/qwen3.8-27b\n3000\n" + inputHash);
        check(run(config.toString(), "--generate", "--preview-hash", withoutReasoning).err()
                .contains("changed after the preview"), "an approval that ignores the reasoning mode is rejected");
        String qwenHash = sha256("groq\nqwen/qwen3.8-27b\nnone\n3000\n" + inputHash);
        check(qwen.out().contains(AiReviewJob.PREVIEW_HASH_PREFIX + qwenHash), "the approval binds the reasoning mode");
        check(run(config.toString(), "--generate", "--preview-hash", qwenHash).err().contains(MISSING_KEY),
                "a fresh Qwen preview passes the settings guard and reaches credential checks");

        Files.writeString(config, original + "ai.provider=openai\n");
        Result openAi = run(config.toString(), "--generate", "--preview-hash", hash);
        check(openAi.code() != 0 && openAi.err().contains("Only Groq is supported"),
                "a stale OpenAI configuration is rejected before any network call");
        Files.writeString(config, original + "ai.model=different-model\n");
        check(run(config.toString(), "--generate", "--preview-hash", hash).err().contains("changed after the preview"),
                "changing the model also needs a new preview");
        Files.writeString(config, original + "ai.provider=groq\n");
        Result groqNoKey = run(config.toString(), "--generate", "--preview-hash",
                lastValue(groq.out(), AiReviewJob.PREVIEW_HASH_PREFIX));
        check(groqNoKey.code() == 1 && groqNoKey.err().contains(MISSING_KEY),
                "Groq generation needs its configured credential, with no fallback");
        Files.writeString(config, original);
        check(!Files.exists(results.resolve(".ai-reviews")) && before.equals(snapshot(saved)),
                "provider checks leave reports and grading files untouched");
    }

    private static void invalidUsage(Path root, Path config, String hash) throws Exception {
        for (String[] invalid : List.of(
                new String[]{"unexpected"},
                new String[]{"--mode", "invalid"},
                new String[]{"--mode", "student"},
                new String[]{"--mode", "student", "--student="},
                new String[]{"--mode", "student", "--student", "amy.student"},
                new String[]{"--mode", "student", "--student", "amy.student", "--question="},
                new String[]{"--mode", "student", "--student", "amy.student", "--question"},
                new String[]{"--mode", "student", "--student", "amy.student", "--question", " "},
                new String[]{"--question", "Q1"},
                new String[]{"--student", "amy.student"},
                new String[]{"--section", "G1"},
                new String[]{"--preview-hash", hash},
                new String[]{"--generate", "--preview-hash", "bad"},
                new String[]{"--report", "report.txt"},
                new String[]{"--mode"})) {
            List<String> arguments = new ArrayList<>(List.of(config.toString()));
            arguments.addAll(Arrays.asList(invalid));
            Result result = run(arguments.toArray(new String[0]));
            check(result.code() == 2 && !result.err().isBlank(), "invalid usage is rejected: " + Arrays.toString(invalid));
        }
        check(run().code() == 2 && run("--mode", "class").code() == 2, "the config file must come first");
        Result missingConfig = run(root.resolve("missing.properties").toString());
        check(missingConfig.code() == 1 && missingConfig.err().contains("Config file not found"),
                "a missing config file is reported");
        Path huge = Files.write(root.resolve("large-context.txt"), new byte[32 * 1024 + 1]);
        check(run(config.toString(), "--context-file", huge.toString()).code() == 2,
                "oversized context is rejected before it reaches a request");
    }

    private static String sha256(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static StudentResult student(String name) {
        PartResult part = new PartResult("Q1a", "Q1", "Q1aTester", 10, 5, GradeStatus.PARTIAL,
                List.of(), List.of(), "");
        PartResult second = new PartResult("Q2a", "Q2", "Q2aTester", 5, 0, GradeStatus.ZERO,
                List.of(), List.of(), "");
        return new StudentResult(name, "G1", List.of(new QuestionResult("Q1", 1, List.of(part)),
                new QuestionResult("Q2", 1, List.of(second))),
                0, List.of(), List.of());
    }

    private static String lastValue(String text, String prefix) {
        String value = "";
        for (String line : text.split("\\R")) {
            if (line.startsWith(prefix)) {
                value = line.substring(prefix.length()).trim();
            }
        }
        return value;
    }

    private static Result run(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = AiReviewJob.execute(args, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new Result(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private static Map<String, String> snapshot(Path folder) throws Exception {
        Map<String, String> hashes = new TreeMap<>();
        try (var paths = Files.walk(folder)) {
            for (Path file : paths.filter(Files::isRegularFile).toList()) {
                hashes.put(folder.relativize(file).toString(), HexFormat.of().formatHex(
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

    private record Result(int code, String out, String err) {
    }
}

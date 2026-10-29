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
            String hash = lastValue(run(config.toString()).out(), AiReviewJob.HASH_PREFIX);
            Result changed = run(config.toString(), "--generate", "--preview-hash", "0".repeat(64));
            check(changed.code() == 1 && changed.err().contains("changed after the preview"),
                    "a changed preview hash is rejected before contacting a provider");
            Result noKey = run(config.toString(), "--generate", "--preview-hash", hash);
            check(noKey.code() == 1 && noKey.err().contains(MISSING_KEY),
                    "explicit generation explains missing server credentials");
            check(!Files.exists(results.resolve(".ai-reviews")), "previews and failed generation publish no report");
            check(before.equals(snapshot(saved)), "previews and failed generation preserve saved grading files");

            invalidUsage(root, config, hash);
            reopen(root, config, saved);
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
        check(preview.out().contains("Local preview only.") && preview.out().contains(AiReviewJob.HASH_PREFIX),
                "the default operation explains its local-only boundary");
        String hash = lastValue(preview.out(), AiReviewJob.HASH_PREFIX);
        check(hash.matches("[0-9a-f]{64}"), "the preview supplies a SHA-256 input guard");
        check(lastValue(run(config.toString()).out(), AiReviewJob.HASH_PREFIX).equals(hash),
                "the same saved evidence gives the same hash");
        check(run(config.toString(), "--mode", "tests", "--context-file", context.toString()).code() == 0,
                "a test idea preview accepts assessment context");
        check(run(config.toString(), "--mode", "student", "--student", "amy.student", "--run", saved.toString())
                .code() == 0, "a student preview accepts an exact username and a saved run folder");
        check(run(config.toString(), "--mode", "student", "--student", "amy.student", "--run", "20261020-120000")
                .code() == 0, "a saved run id is resolved inside the results folder");
        check(run(config.toString(), "--mode", "student", "--student=-amy").code() == 0,
                "a username starting with '-' is not read as another option");
        check(run(config.toString(), "--mode", "student", "--student", "unknown").code() == 1,
                "an unknown student is an operational failure");
        check(run(config.toString(), "--run", "missing-run").code() == 1, "an unknown run is an operational failure");
    }

    private static void invalidUsage(Path root, Path config, String hash) throws Exception {
        for (String[] invalid : List.of(
                new String[]{"unexpected"},
                new String[]{"--mode", "invalid"},
                new String[]{"--mode", "student"},
                new String[]{"--mode", "student", "--student="},
                new String[]{"--student", "amy.student"},
                new String[]{"--section", "G1"},
                new String[]{"--preview-hash", hash},
                new String[]{"--generate", "--preview-hash", "bad"},
                new String[]{"--report", "report.txt", "--mode", "class"},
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

    // A report saved through the service is reopened, integrity-checked, by the job's --report option.
    private static void reopen(Path root, Path config, Path saved) throws Exception {
        AiReviewService service = new AiReviewService(
                new AiSettings("fake-model", MISSING_KEY, 5, 1000, 32000), AiReviewJobTest::response);
        AiRequest request = service.preview(saved, AiTask.CLASS_REVIEW, null, "");
        Path report = service.save(saved, request, service.generate(request));
        Result reopened = run(config.toString(), "--report", report.toString());
        check(reopened.code() == 0 && reopened.out().trim().equals(AiReviewService.loadReport(report).trim()),
                "a saved report is reopened with its stored text");
        Result missing = run(config.toString(), "--report", root.resolve("no-report.txt").toString());
        check(missing.code() == 1 && !missing.err().isBlank(), "a missing saved report is an operational failure");
    }

    private static String response(AiRequest request) {
        String evidence = new java.util.TreeSet<>(request.evidenceIds()).first();
        return Json.write(Map.of("summary", "Fixture summary", "findings", List.of(Map.of(
                "title", "Check a boundary", "explanation", "The referenced test supports further review.",
                "next_step", "Try an empty input.", "priority", "medium", "evidence_ids", List.of(evidence))),
                "limitations", List.of("Source code was not supplied.")));
    }

    private static StudentResult student(String name) {
        PartResult part = new PartResult("Q1a", "Q1", "Q1aTester", 10, 5, GradeStatus.PARTIAL,
                List.of(), List.of(), "");
        return new StudentResult(name, "G1", List.of(new QuestionResult("Q1", 1, List.of(part))),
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

package pipeline;

import config.AppConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipOutputStream;

/** AI-assisted with Codex: bad setup must fail before student processing or existing output writes. */
public final class PipelinePreflightTest {
    private static int checks;
    public static void main(String[] args) throws Exception {
        try (PipelineFixture f = new PipelineFixture()) {
            Path student = f.student("student.example.2025");
            byte[] original = Files.readAllBytes(student);
            Path report = f.root.resolve("report.csv");
            Files.writeString(report, "previous report");
            rejected(f.config.with("tester.folder", "missing"), null, "Tester");
            rejected(f.config.with("header.scan.lines", "0"), null, "header.scan.lines");
            rejected(f.config.with("questions", ""), null, "questions");
            rejected(f.config.with("question.Q1", "../Q1a.java"), null, "question.Q1");
            rejected(f.config.with("grading.weight.Q1", "NaN"), null, "grading.weight.Q1");
            rejected(f.config.with("work.dir", PipelineFixture.path(f.submissions)), null, "overlaps");
            rejected(f.config.with("arranged.dir", PipelineFixture.path(f.root.resolve("work/subdir"))), null, "separate");
            rejected(f.config.with("report.file", PipelineFixture.path(student)), null, "overlaps");
            Path blocked = Files.writeString(f.root.resolve("blocked"), "file");
            rejected(f.config.with("results.dir", PipelineFixture.path(blocked.resolve("results"))), null, "parent");
            Path emptyZip = f.root.resolve("empty.zip");
            try (var zip = new ZipOutputStream(Files.newOutputStream(emptyZip))) { }
            rejected(f.config.with("submissions.dir", PipelineFixture.path(emptyZip)), null, "No student ZIPs");
            Path duplicate = Files.createDirectories(f.testers.resolve("nested")).resolve("Q1aTester.java");
            Files.writeString(duplicate, Files.readString(f.testers.resolve("Q1aTester.java")) + "// different");
            rejected(f.config, null, "Conflicting tester copies");
            PipelineFixture.require(Files.readString(report).equals("previous report"), "preflight overwrote report"); checks++;
            PipelineFixture.require(java.util.Arrays.equals(original, Files.readAllBytes(student)), "preflight changed input"); checks++;
            PipelineFixture.require(!Files.exists(f.root.resolve("work")) && !Files.exists(f.root.resolve("arranged")), "preflight arranged students"); checks++;
            Files.writeString(duplicate, Files.readString(f.testers.resolve("Q1aTester.java")));
            AtomicInteger warnings = new AtomicInteger();
            try (PreparedInputs prepared = PreparedInputs.prepare(f.config.with("roster.file", PipelineFixture.path(f.root.resolve("absent.csv"))),
                    GraderSettings.from(f.config.with("roster.file", PipelineFixture.path(f.root.resolve("absent.csv")))), null,
                    new PipelineListener() { @Override public void warn(String message) { warnings.incrementAndGet(); } })) {
                PipelineFixture.require(prepared.scheme.allParts().size() == 1, "identical testers duplicated"); checks++;
                PipelineFixture.require(warnings.get() == 2, "identical duplicate and missing roster warnings expected"); checks++;
            }
        }
        System.out.println("PipelinePreflightTest: " + checks + " checks passed.");
    }

    private static void rejected(AppConfig config, Path testers, String text) throws Exception {
        AtomicInteger calls = new AtomicInteger();
        try {
            new GradingPipeline(config, testers, (user, question, tester) -> {
                calls.incrementAndGet(); return PipelineFixture.passed(user, question, tester);
            }, (run, report) -> { calls.incrementAndGet(); return Path.of("unexpected"); }).run(PipelineListener.NONE);
            throw new AssertionError("Expected rejection: " + text);
        } catch (IOException | IllegalArgumentException | IllegalStateException expected) {
            PipelineFixture.require(expected.getMessage().contains(text), expected.toString());
            PipelineFixture.require(calls.get() == 0, "execution/storage called on invalid setup");
            checks++;
        }
    }
}

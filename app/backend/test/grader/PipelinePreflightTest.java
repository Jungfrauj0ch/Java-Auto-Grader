package grader;

import java.util.*;
import config.AppConfig;
import java.io.IOException;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipOutputStream;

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
            for (String invalidPassPercent : List.of("-1", "101", "NaN", "Infinity", "fifty")) {
                rejected(f.config.with("analytics.pass.percent", invalidPassPercent), null, "analytics.pass.percent");
            }
            rejected(f.config.with("work.dir", PipelineFixture.path(f.submissions)), null, "overlaps");
            rejected(f.config.with("arranged.dir", PipelineFixture.path(f.root.resolve("work/subdir"))), null, "separate");
            Path blocked = Files.writeString(f.root.resolve("blocked"), "file");
            rejected(f.config.with("results.dir", PipelineFixture.path(blocked.resolve("results"))), null, "parent");
            for (Path oldReport : java.util.List.of(student, f.root.resolve("results/arrangement.csv"),
                    blocked.resolve("unwritable-report.csv"))) {
                AppConfig legacyConfig = f.config.with("report.file", PipelineFixture.path(oldReport));
                try (PreparedInputs prepared = PreparedInputs.prepare(legacyConfig, GraderSettings.from(legacyConfig),
                        null, PipelineListener.NONE)) {
                    PipelineFixture.require(prepared.submissions.equals(java.util.List.of(student))
                            && prepared.scheme.allParts().size() == 1, "legacy report setting changed prepared inputs"); checks++;
                }
                PipelineFixture.require(java.util.Arrays.equals(original, Files.readAllBytes(student)),
                        "legacy report setting overwrote source archive"); checks++;
                PipelineFixture.require(Files.readString(blocked).equals("file"), "legacy report setting replaced parent file"); checks++;
            }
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
            try (PreparedInputs prepared = PreparedInputs.prepare(f.config, GraderSettings.from(f.config), null,
                    new PipelineListener() { @Override public void warn(String message) { warnings.incrementAndGet(); } })) {
                PipelineFixture.require(prepared.scheme.allParts().size() == 1, "identical testers duplicated"); checks++;
                PipelineFixture.require(warnings.get() == 1, "identical duplicate tester warning expected"); checks++;
            }
        }
        linkedPaths();
        System.out.println("PipelinePreflightTest: " + checks + " checks passed.");
    }
    private static void linkedPaths() throws Exception {
        try (PipelineFixture f = new PipelineFixture()) {
            Path physical = Files.createDirectories(f.root.resolve("physical/child"));
            Path logical = Files.createDirectory(f.root.resolve("logical"));
            Path alias = logical.resolve("alias");
            directoryAlias(alias, physical);
            Path traversal = alias.resolve("..");
            Path actualParent = traversal.toRealPath();
            PipelineFixture.require(Files.isSameFile(PreparedInputs.resolveRealPath(traversal), traversal),
                    "resolved parent differs from the actual linked path"); checks++;
            PipelineFixture.require(PreparedInputs.resolveRealPath(traversal.resolve("future-results"))
                            .equals(actualParent.resolve("future-results")),
                    "nonexistent output resolves beneath a different linked parent"); checks++;
            rejected(f.config.with("submissions.dir", PipelineFixture.path(actualParent))
                    .with("results.dir", PipelineFixture.path(traversal)), null, "overlaps");
        }
    }

    private static void directoryAlias(Path alias, Path target) throws Exception {
        try {
            Files.createSymbolicLink(alias, target);
        } catch (IOException | UnsupportedOperationException unavailable) {
            if (!System.getProperty("os.name").startsWith("Windows")) { throw unavailable; }
            // Junctions do not require the Windows symbolic-link privilege; all paths belong to the fixture.
            Process junction = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", alias.toString(), target.toString())
                    .redirectErrorStream(true).start();
            if (!junction.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) {
                junction.destroyForcibly();
                junction.waitFor(10, java.util.concurrent.TimeUnit.SECONDS);
                throw new IOException("Creating fixture junction timed out", unavailable);
            }
            if (junction.exitValue() != 0) {
                throw new IOException("Could not create fixture junction: "
                        + new String(junction.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8), unavailable);
            }
        }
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

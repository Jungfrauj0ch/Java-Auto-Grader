package grader;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

import grading.ResultStore;

/** Checks the process that Javelit uses to grade uploaded folders. */
public final class UploadedGradingJobTest {
    // AI-assisted with Codex: exercise the upload job with real compiler and tester processes.
    public static void main(String[] args) throws Exception {
        try (PipelineFixture fixture = new PipelineFixture()) {
            Path uploads = Files.createDirectory(fixture.root.resolve("uploaded submissions"));
            Path student = fixture.student("uploaded.student.2025");
            Files.move(student, uploads.resolve(student.getFileName()));
            Path results = fixture.root.resolve("uploaded results");
            Path config = fixture.root.resolve("app.properties");
            Files.writeString(config, Files.readString(config).replace("tester.folder=testers", "tester.folder=missing"));

            JobResult success = run(fixture.root, config.toString(), uploads.toString(),
                    fixture.testers.toString(), results.toString());
            PipelineFixture.require(success.exitCode() == 0, "uploaded grading failed: " + success.log());
            ResultStore store = new ResultStore(results);
            var run = store.load(store.latestRun().orElseThrow());
            PipelineFixture.require(run.students().size() == 1
                    && run.students().get(0).username().equals("uploaded.student.2025")
                    && run.students().get(0).total() == 1, "uploaded folders or results were not used");
            PipelineFixture.require(!Files.exists(fixture.root.resolve("results")),
                    "job used the configured results folder instead of the upload results folder");

            JobResult missingTester = run(fixture.root, config.toString(), uploads.toString(),
                    fixture.root.resolve("absent testers").toString(), results.toString());
            PipelineFixture.require(missingTester.exitCode() == 1
                    && missingTester.log().contains("Tester folder or ZIP not found"),
                    "invalid tester upload was not reported");
            JobResult missingArguments = run(fixture.root);
            PipelineFixture.require(missingArguments.exitCode() == 1
                    && missingArguments.log().contains("requires config"), "incomplete upload job was accepted");
        }
        System.out.println("UploadedGradingJobTest: 5 checks passed.");
    }

    private static JobResult run(Path root, String... paths) throws Exception {
        Path log = Files.createTempFile(root, "upload-job-", ".log");
        String java = ProcessHandle.current().info().command().orElse("java");
        List<String> command = new ArrayList<>(List.of(java, "-cp", System.getProperty("java.class.path"),
                UploadedGradingJob.class.getName()));
        command.addAll(List.of(paths));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            if (!process.waitFor(45, TimeUnit.SECONDS)) {
                throw new AssertionError("Uploaded grading job timed out");
            }
            return new JobResult(process.exitValue(), Files.readString(log));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly().onExit().join();
            }
        }
    }

    private record JobResult(int exitCode, String log) {}
}

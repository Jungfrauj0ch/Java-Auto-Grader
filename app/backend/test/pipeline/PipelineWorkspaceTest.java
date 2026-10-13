package pipeline;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** AI-assisted with Codex: overlapping batches must never arrange or delete each other's inputs. */
public final class PipelineWorkspaceTest {
    private static int checks;
    public static void main(String[] args) throws Exception {
        try (PipelineFixture f = new PipelineFixture()) {
            Path input = f.student("student.example.2025");
            byte[] original = Files.readAllBytes(input);
            Path stale = Files.createDirectories(f.root.resolve("arranged/prior-student")).resolve("keep.txt");
            Files.writeString(stale, "previous arrangement");
            Path report = Files.writeString(f.root.resolve("report.csv"), "previous report");
            var questionFolders = ConcurrentHashMap.<Path>newKeySet();
            var barrier = new CyclicBarrier(2);
            var workers = Executors.newFixedThreadPool(2);
            Files.createDirectory(f.root.resolve("published"));
            try {
                java.util.concurrent.Callable<GradingPipeline.Result> grade = () -> new GradingPipeline(f.config, null,
                        (user, question, tester) -> {
                            questionFolders.add(question);
                            try { barrier.await(5, TimeUnit.SECONDS); }
                            catch (Exception e) { throw new IllegalStateException(e); }
                            PipelineFixture.require(Files.isRegularFile(question.resolve("Q1a.java")), "other batch deleted source");
                            return PipelineFixture.passed(user, question, tester);
                        }, (run, diagnostic) -> {
                            PipelineFixture.require(Files.isRegularFile(diagnostic), "missing batch diagnostic");
                            return Files.createTempDirectory(f.root.resolve("published"), "batch-");
                        }).run(PipelineListener.NONE);
                var first = workers.submit(grade);
                var second = workers.submit(grade);
                PipelineFixture.require(first.get(10, TimeUnit.SECONDS).run().students().size() == 1, "first batch result"); checks++;
                PipelineFixture.require(second.get(10, TimeUnit.SECONDS).run().students().size() == 1, "second batch result"); checks++;
                PipelineFixture.require(questionFolders.size() == 2, "batches shared an arranged directory"); checks++;
            } finally { workers.shutdownNow(); workers.awaitTermination(10, TimeUnit.SECONDS); }
            PipelineFixture.require(Files.readString(stale).equals("previous arrangement"), "stale arrangement changed"); checks++;
            PipelineFixture.require(Files.readString(report).equals("previous report"), "global report overwritten"); checks++;
            PipelineFixture.require(java.util.Arrays.equals(original, Files.readAllBytes(input)), "source archive changed"); checks++;
            Path outer = f.root.resolve("outer.zip");
            try (var zip = new ZipOutputStream(Files.newOutputStream(outer))) {
                for (String name : List.of("one/student.example.2025.zip", "two/student.example.2025.zip")) {
                    zip.putNextEntry(new ZipEntry(name)); zip.write(original); zip.closeEntry();
                }
            }
            try {
                new GradingPipeline(f.config.with("submissions.dir", PipelineFixture.path(outer)), null,
                        PipelineFixture::passed, (run, diagnostic) -> { throw new AssertionError("ambiguous batch saved"); })
                        .run(PipelineListener.NONE);
                throw new AssertionError("duplicate identity accepted");
            } catch (IOException expected) {
                PipelineFixture.require(expected.getMessage().contains("Ambiguous submissions"), expected.toString()); checks++;
            }
            try {
                RunWorkspace.validateIdentities(List.of(Path.of("Amy.zip"), Path.of("amy.zip")));
                throw new AssertionError("case collision accepted");
            } catch (IOException expected) { checks++; }
            try {
                RunWorkspace.validateIdentities(List.of(Path.of("2023-2024-amy.2025.zip"), Path.of("amy.2025.zip")));
                throw new AssertionError("term prefix collision accepted");
            } catch (IOException expected) { checks++; }
            try {
                RunWorkspace.validateIdentities(List.of(Path.of(" 2023-2024-Amy.2025.zip"), Path.of("amy.2025.zip")));
                throw new AssertionError("trimmed term prefix collision accepted");
            } catch (IOException expected) { checks++; }
        }
        try (PipelineFixture f = new PipelineFixture()) {
            f.student("student.example.2025");
            try {
                new GradingPipeline(f.config, null, (user, question, tester) -> { throw new IllegalStateException("injected execution failure"); },
                        (run, diagnostic) -> { throw new AssertionError("failed batch saved"); }).run(PipelineListener.NONE);
                throw new AssertionError("failed batch returned success");
            } catch (IOException expected) { checks++; }
            for (String folder : List.of("work", "arranged")) {
                try (var children = Files.list(f.root.resolve(folder))) {
                    PipelineFixture.require(children.findAny().isEmpty(), "failed batch workspace retained"); checks++;
                }
            }
        }
        System.out.println("PipelineWorkspaceTest: " + checks + " checks passed.");
    }
}

package pipeline;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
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
        mixedDirectoryInputs();
        mixedOuterZipInputs();
        System.out.println("PipelineWorkspaceTest: " + checks + " checks passed.");
    }

    // AI-assisted with Codex: mixed uploads must retain unsupported inputs without treating student resources as submissions.
    private static void mixedDirectoryInputs() throws Exception {
        try (PipelineFixture f = new PipelineFixture()) {
            Path direct = f.student("direct.student.2025");
            byte[] original = Files.readAllBytes(direct);
            Path nested = Files.createDirectories(f.submissions.resolve("batch/deeper"));
            Files.write(nested.resolve("nested.student.2025.zip"), original);
            Files.writeString(nested.resolve("notes.txt"), "batch resource");
            Files.writeString(f.submissions.resolve("unsupported.txt"), "unsupported upload");
            Files.writeString(f.submissions.resolve(".hidden.txt"), "hidden resource");
            Files.writeString(f.submissions.resolve(".hidden.zip"), "not an uploaded submission");
            Path question = Files.createDirectories(f.submissions.resolve("extracted.student.2025/Q1"));
            Path source = Files.writeString(question.resolve("Q1a.java"), "public class Q1a {}\n");
            Files.writeString(question.resolve("input.txt"), "student resource");
            Files.write(question.resolve("resource.zip"), original);
            Path packaged;
            try (PreparedInputs prepared = PreparedInputs.prepare(f.config, GraderSettings.from(f.config), null,
                    PipelineListener.NONE)) {
                Set<String> names = prepared.archives.stream().map(p -> p.getFileName().toString())
                        .collect(java.util.stream.Collectors.toSet());
                check(names.equals(Set.of("direct.student.2025.zip", "nested.student.2025.zip",
                        "extracted.student.2025.zip", "unsupported.txt")), "mixed directory input identities");
                packaged = prepared.archives.stream().filter(p -> p.getFileName().toString().equals("extracted.student.2025.zip"))
                        .findFirst().orElseThrow();
                try (ZipFile zip = new ZipFile(packaged.toFile())) {
                    check(zip.getEntry("Q1/Q1a.java") != null, "extracted Java source packaged");
                    check(zip.getEntry("Q1/input.txt") != null && zip.getEntry("Q1/resource.zip") != null,
                            "student resources stay inside their submission");
                }
            }
            check(!Files.exists(packaged), "temporary normalized archive cleaned");
            var result = new GradingPipeline(f.config, null, PipelineFixture::passed,
                    (run, report) -> Path.of("20261020-100000")).run(PipelineListener.NONE);
            check(result.run().students().size() == 4, "mixed batch includes exactly one unsupported result");
            check(result.diagnostics().entries().stream().anyMatch(e -> e.student().equals("unsupported.txt")
                    && e.code().equals("UNSUPPORTED_ARCHIVE")), "unsupported input is diagnosed");
            check(result.run().students().stream().filter(s -> !s.username().equals("unsupported.txt"))
                    .allMatch(s -> s.total() == 1), "nested and extracted inputs still grade");
            check(java.util.Arrays.equals(original, Files.readAllBytes(direct)), "original archive unchanged");
            check(Files.readString(source).equals("public class Q1a {}\n"), "extracted source unchanged");
        }
    }

    // AI-assisted with Codex: outer upload metadata remains excluded while nested archives and extracted submissions survive.
    private static void mixedOuterZipInputs() throws Exception {
        try (PipelineFixture f = new PipelineFixture()) {
            byte[] student = Files.readAllBytes(f.student("inner.student.2025"));
            Path outer = f.root.resolve("outer.zip");
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(outer))) {
                zipEntry(zip, "batch/inner.student.2025.zip", student);
                zipEntry(zip, "batch/extracted.student.2025/Q1/Q1a.java", "public class Q1a {}\n".getBytes(StandardCharsets.UTF_8));
                zipEntry(zip, "notes.txt", "outer upload metadata".getBytes(StandardCharsets.UTF_8));
                zipEntry(zip, "batch/notes.txt", "nested metadata".getBytes(StandardCharsets.UTF_8));
                zipEntry(zip, ".hidden.zip", student);
            }
            var config = f.config.with("submissions.dir", PipelineFixture.path(outer));
            try (PreparedInputs prepared = PreparedInputs.prepare(config, GraderSettings.from(config), null,
                    PipelineListener.NONE)) {
                Set<String> names = prepared.archives.stream().map(p -> p.getFileName().toString())
                        .collect(java.util.stream.Collectors.toSet());
                check(names.equals(Set.of("inner.student.2025.zip", "extracted.student.2025.zip")),
                        "outer upload includes only archive and extracted student");
            }
        }
    }

    private static void zipEntry(ZipOutputStream zip, String name, byte[] content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content);
        zip.closeEntry();
    }

    private static void check(boolean valid, String message) {
        PipelineFixture.require(valid, message);
        checks++;
    }
}

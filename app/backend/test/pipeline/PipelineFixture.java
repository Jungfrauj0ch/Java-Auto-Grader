package pipeline;

import config.AppConfig;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import model.ExecutionResult;
import model.ExecutionStatus;

/** AI-assisted with Codex: synthetic controller inputs, isolated from course submissions. */
public final class PipelineFixture implements AutoCloseable {
    public final Path root = Files.createTempDirectory("controller-test-");
    public final Path submissions = Files.createDirectory(root.resolve("submissions"));
    public final Path testers = Files.createDirectory(root.resolve("testers"));
    public final AppConfig config;

    public PipelineFixture() throws IOException {
        Files.writeString(testers.resolve("Q1aTester.java"), """
                public class Q1aTester extends Q1a {
                    public static void main(String[] args) {
                        double score = 0;
                        System.out.println("Test 1: sample");
                        System.out.println("Passed");
                        score += 1;
                        System.out.println("Score: " + score);
                    }
                }
                """);
        Path properties = root.resolve("app.properties");
        Files.writeString(properties, """
                submissions.dir=%s/submissions
                tester.search.dir=%s
                tester.folder=testers
                tester.suffix=Tester.java
                work.dir=%s/work
                arranged.dir=%s/arranged
                report.file=%s/report.csv
                results.dir=%s/results
                questions=Q1
                question.Q1=Q1a.java
                placeholder.folder=RenameToYourUsername
                username.pattern=.*
                email.domain=example.test
                header.scan.lines=10
                tester.timeout.seconds=1
                compile.timeout.seconds=15
                execution.threads=2
                """.formatted(path(root), path(root), path(root), path(root), path(root), path(root)));
        config = AppConfig.load(properties);
    }

    public Path student(String username) throws IOException {
        return zip(submissions.resolve(username + ".zip"), username + "/Q1/Q1a.java", "public class Q1a {}\n");
    }

    public static Path zip(Path file, String entry, String content) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry(entry));
            zip.write(content.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return file;
    }

    public static ExecutionResult passed(String username, Path question, Path tester) {
        return new ExecutionResult(username, "Q1aTester", ExecutionStatus.COMPLETED, 0,
                "Test 1: sample\nPassed\nScore: 1\n", "", "", 1, false);
    }

    public static void require(boolean ok, String message) {
        if (!ok) { throw new AssertionError(message); }
    }

    public static String path(Path file) { return file.toAbsolutePath().toString().replace('\\', '/'); }

    @Override public void close() throws IOException {
        try (var paths = Files.walk(root)) {
            for (Path file : paths.sorted(Comparator.reverseOrder()).toList()) { Files.deleteIfExists(file); }
        }
    }
}

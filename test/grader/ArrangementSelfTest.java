package grader;

import grader.arrange.ArrangementPipeline;
import grader.config.AppConfig;
import grader.model.Anomaly;
import grader.model.AnomalyType;
import grader.model.Submission;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class ArrangementSelfTest {

    private static int failures = 0;

    public static void main(String[] args) throws IOException {
        Path temp = Files.createTempDirectory("grader-test");
        Path submissions = args.length > 0 ? Path.of(args[0]) : temp.resolve("submissions");
        Files.createDirectories(submissions);
        createDummySubmissions(submissions);

        ArrangementPipeline pipeline = new ArrangementPipeline(AppConfig.load(writeConfig(temp)));
        Path arranged = temp.resolve("arranged");

        expect(pipeline, submissions, "jiagu.wen.2025.zip", Set.of());
        expect(pipeline, submissions, "amy.tan.2025.zip", Set.of(AnomalyType.PLACEHOLDER_FOLDER_NAME));
        expect(pipeline, submissions, "jing.lim.2021.zip",
                Set.of(AnomalyType.MISSING_USERNAME_FOLDER, AnomalyType.MISSING_HEADER));
        expect(pipeline, submissions, "bob.lee.2025.zip",
                Set.of(AnomalyType.MISSING_QUESTION_FOLDER, AnomalyType.MISSING_FILE));
        expect(pipeline, submissions, "john.doe.2025.zip",
                Set.of(AnomalyType.EXTRA_NESTING, AnomalyType.MISPLACED_FILE, AnomalyType.WRONG_QUESTION_FOLDER_CASE));
        expect(pipeline, submissions, "sam.ng.2025.zip",
                Set.of(AnomalyType.WRONG_FOLDER_NAME, AnomalyType.HEADER_MISMATCH));
        expect(pipeline, submissions, "broken.user.2025.zip", Set.of(AnomalyType.INVALID_ZIP));
        expect(pipeline, submissions, "rar.user.2025.rar", Set.of(AnomalyType.UNSUPPORTED_ARCHIVE));

        String fixedHeader = Files.readString(arranged.resolve("jing.lim.2021/Q2/Q2.java"));
        check(fixedHeader.startsWith("/*\n * Name: jing.lim.2021"), "header inserted for jing.lim.2021");
        check(Files.exists(arranged.resolve("john.doe.2025/Q3/Q3.java")), "misplaced Q3.java recovered");
        check(Files.exists(arranged.resolve("john.doe.2025/Q1/Q1a.java")), "lower-case q1 renamed to Q1");
        check(!Files.exists(arranged.resolve("jiagu.wen.2025/__MACOSX")), "__MACOSX ignored");

        System.out.println(failures == 0 ? "\nALL CHECKS PASSED" : "\n" + failures + " CHECK(S) FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void expect(ArrangementPipeline pipeline, Path dir, String file, Set<AnomalyType> expected) {
        Submission s = pipeline.process(dir.resolve(file));
        Set<AnomalyType> actual = s.getAnomalies().stream().map(Anomaly::type).collect(Collectors.toSet());
        check(actual.equals(expected), file + " -> expected " + expected + " got " + actual);
    }

    private static void check(boolean condition, String message) {
        System.out.println((condition ? "PASS  " : "FAIL  ") + message);
        if (!condition) {
            failures++;
        }
    }

    private static void createDummySubmissions(Path dir) throws IOException {
        zip(dir.resolve("jiagu.wen.2025.zip"), Map.of(
                "jiagu.wen.2025/Q1/Q1a.java", javaFile("Q1a", "jiagu.wen.2025"),
                "jiagu.wen.2025/Q1/Q1b.java", javaFile("Q1b", "jiagu.wen.2025"),
                "jiagu.wen.2025/Q2/Q2.java", javaFile("Q2", "jiagu.wen.2025"),
                "jiagu.wen.2025/Q3/Q3.java", javaFile("Q3", "jiagu.wen.2025"),
                "__MACOSX/jiagu.wen.2025/._Q1", "junk"));
        zip(dir.resolve("amy.tan.2025.zip"), allFiles("RenameToYourUsername/", "amy.tan.2025"));
        zip(dir.resolve("jing.lim.2021.zip"), allFiles("", null));
        zip(dir.resolve("bob.lee.2025.zip"), Map.of(
                "bob.lee.2025/Q1/Q1a.java", javaFile("Q1a", "bob.lee.2025"),
                "bob.lee.2025/Q2/Q2.java", javaFile("Q2", "bob.lee.2025")));
        zip(dir.resolve("john.doe.2025.zip"), Map.of(
                "submission/john.doe.2025/q1/Q1a.java", javaFile("Q1a", "john.doe.2025"),
                "submission/john.doe.2025/q1/Q1b.java", javaFile("Q1b", "john.doe.2025"),
                "submission/john.doe.2025/Q2/Q2.java", javaFile("Q2", "john.doe.2025"),
                "submission/john.doe.2025/Q3.java", javaFile("Q3", "john.doe.2025")));
        Map<String, String> sam = new LinkedHashMap<>(allFiles("samng/", "sam.ng.2025"));
        sam.put("samng/Q3/Q3.java", "// Name: Someone Else\n// Email: someone.else.2025@smu.edu.sg\npublic class Q3 {}\n");
        zip(dir.resolve("sam.ng.2025.zip"), sam);
        Files.writeString(dir.resolve("broken.user.2025.zip"), "this is not a zip file");
        Files.writeString(dir.resolve("rar.user.2025.rar"), "pretend rar");
    }

    private static Map<String, String> allFiles(String prefix, String author) {
        Map<String, String> files = new LinkedHashMap<>();
        for (String name : List.of("Q1/Q1a", "Q1/Q1b", "Q2/Q2", "Q3/Q3")) {
            String className = name.substring(name.indexOf('/') + 1);
            files.put(prefix + name + ".java", javaFile(className, author));
        }
        return files;
    }

    private static String javaFile(String className, String author) {
        String header = author == null ? "" : "// Name: " + author + "\n// Email: " + author + "@smu.edu.sg\n";
        return header + "public class " + className + " {\n}\n";
    }

    private static void zip(Path target, Map<String, String> entries) throws IOException {
        try (OutputStream out = Files.newOutputStream(target); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, String> e : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getKey()));
                zip.write(e.getValue().getBytes());
                zip.closeEntry();
            }
        }
    }

    private static Path writeConfig(Path temp) throws IOException {
        Path config = temp.resolve("test.properties");
        String base = temp.toString().replace('\\', '/');
        Files.writeString(config, String.join("\n",
                "submissions.dir=" + base + "/submissions",
                "work.dir=" + base + "/work",
                "arranged.dir=" + base + "/arranged",
                "report.file=" + base + "/report.csv",
                "placeholder.folder=RenameToYourUsername",
                "username.pattern=[a-z]+(\\\\.[a-z]+)*\\\\.\\\\d{4}",
                "email.domain=smu.edu.sg",
                "header.scan.lines=10",
                "questions=Q1,Q2,Q3",
                "question.Q1=Q1a.java,Q1b.java",
                "question.Q2=Q2.java",
                "question.Q3=Q3.java"));
        return config;
    }
}

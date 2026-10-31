package validation;

import java.util.*;
import config.AppConfig;
import model.*;

import java.io.*;
import java.nio.file.*;
import java.util.stream.Collectors;
import java.util.zip.*;

/**
 * Dummy submissions are built from the question folders/files in app/backend/config/app.properties,
 * so the test follows whatever questions the config lists instead of hardcoding Q1/Q2/Q3.
 */
public class ArrangementSelfTest {

    private static final Path REAL_CONFIG = Path.of("app/backend/config/app.properties");

    private static int failures = 0;
    private static Map<String, List<String>> expected;
    private static String placeholder;

    public static void main(String[] args) throws IOException {
        Path temp = Files.createTempDirectory("grader-test");
        Path submissions = args.length > 0 ? Path.of(args[0]) : temp.resolve("submissions");
        Files.createDirectories(submissions);

        AppConfig config = AppConfig.load(writeConfig(temp, AppConfig.load(REAL_CONFIG)));
        expected = config.expectedFiles();
        placeholder = config.placeholderFolder();
        if (expected.size() < 2) {
            throw new IllegalStateException("Self-test needs at least 2 questions, found " + expected.keySet());
        }
        createDummySubmissions(submissions);

        ArrangementPipeline pipeline = new ArrangementPipeline(config);
        Path arranged = temp.resolve("arranged");

        expect(pipeline, submissions, "jiagu.wen.2025.zip", Set.of());
        expect(pipeline, submissions, "amy.tan.2025.zip", Set.of(AnomalyType.PLACEHOLDER_FOLDER_NAME));
        expect(pipeline, submissions, "jing.lim.2021.zip",
                Set.of(AnomalyType.MISSING_USERNAME_FOLDER, AnomalyType.MISSING_HEADER));
        expect(pipeline, submissions, "bob.lee.2025.zip",
                Set.of(AnomalyType.MISSING_QUESTION_FOLDER, AnomalyType.EMPTY_QUESTION_FOLDER));
        expect(pipeline, submissions, "john.doe.2025.zip",
                Set.of(AnomalyType.EXTRA_NESTING, AnomalyType.MISPLACED_FILE, AnomalyType.WRONG_QUESTION_FOLDER_CASE));
        expect(pipeline, submissions, "sam.ng.2025.zip",
                Set.of(AnomalyType.WRONG_FOLDER_NAME, AnomalyType.HEADER_MISMATCH));
        expect(pipeline, submissions, "broken.user.2025.zip", Set.of(AnomalyType.INVALID_ZIP));
        expect(pipeline, submissions, "rar.user.2025.rar", Set.of(AnomalyType.UNSUPPORTED_ARCHIVE));

        Submission pei = expect(pipeline, submissions, "T2.zip", Set.of(AnomalyType.INVALID_USERNAME));
        check(pei.getUsername().equals("pei.koh.2024") && !pei.needsAttention(),
                "T2.zip renamed to pei.koh.2024 from header email");
        Submission ken = expect(pipeline, submissions, "Ken submission.zip",
                Set.of(AnomalyType.INVALID_USERNAME, AnomalyType.WRONG_FOLDER_NAME));
        check(ken.getUsername().equals("ken.ong.2022"), "'Email ID:' without @ renames to ken.ong.2022");
        check(Files.exists(arranged.resolve("ken.ong.2022/" + firstFile())), "renamed submission arranged under new name");
        Submission unknown = expect(pipeline, submissions, "Lab Test.zip",
                Set.of(AnomalyType.INVALID_USERNAME, AnomalyType.MISSING_USERNAME_FOLDER, AnomalyType.MISSING_HEADER));
        check(unknown.getUsername().equals("unknown") && unknown.needsAttention(), "no header email renames to unknown");
        check(Files.readString(arranged.resolve("unknown/" + firstFile()))
                .startsWith("/*\n * Name: unknown\n * Email: unknown\n"), "inserted header labels unknown student");
        Submission unknown2 = expect(pipeline, submissions, "Lab Test 2.zip",
                Set.of(AnomalyType.INVALID_USERNAME, AnomalyType.MISSING_USERNAME_FOLDER, AnomalyType.MISSING_HEADER));
        check(unknown2.getUsername().equals("unknown-2"), "second unknown does not overwrite the first");
        Submission dup = expect(pipeline, submissions, "2023-2024-jiagu.wen.2025.zip",
                Set.of(AnomalyType.DUPLICATE_USERNAME));
        check(dup.getUsername().equals("jiagu.wen.2025-2"), "term-prefixed duplicate keeps the original submission");

        String fixedHeader = Files.readString(arranged.resolve("jing.lim.2021/" + firstFile()));
        check(fixedHeader.startsWith("/*\n * Name: jing.lim.2021"), "header inserted for jing.lim.2021");
        check(Files.exists(arranged.resolve("john.doe.2025/" + lastFile())), "misplaced " + lastFile() + " recovered");
        check(Files.exists(arranged.resolve("john.doe.2025/" + firstFile())),
                "lower-case " + firstQuestion().toLowerCase() + " renamed to " + firstQuestion());
        check(!Files.exists(arranged.resolve("jiagu.wen.2025/__MACOSX")), "__MACOSX ignored");

        Path incompleteSource = temp.resolve("incomplete-source");
        Path incompleteQuestion = Files.createDirectories(incompleteSource.resolve(firstQuestion()));
        Files.writeString(incompleteQuestion.resolve("notes.txt"), "A nonempty folder with no required source file");
        Submission incomplete = new Submission("incomplete.student.2025", incompleteSource);
        new FolderArranger(expected, placeholder).arrange(incompleteSource, temp.resolve("incomplete-arranged"), incomplete);
        boolean missingFileReported = false;
        for (Anomaly anomaly : incomplete.getAnomalies()) {
            if (anomaly.type() == AnomalyType.MISSING_FILE && anomaly.detail().equals(firstFile())
                    && !anomaly.autoFixed()) {
                missingFileReported = true;
                break;
            }
        }
        check(missingFileReported, "arrangement reports required files missing from a nonempty question folder");

        System.out.println(failures == 0 ? "\nALL CHECKS PASSED" : "\n" + failures + " CHECK(S) FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static Submission expect(ArrangementPipeline pipeline, Path dir, String file, Set<AnomalyType> expected) {
        Submission s = pipeline.process(dir.resolve(file));
        Set<AnomalyType> actual = s.getAnomalies().stream().map(Anomaly::type).collect(Collectors.toSet());
        check(actual.equals(expected), file + " -> expected " + expected + " got " + actual);
        return s;
    }

    private static void check(boolean condition, String message) {
        System.out.println((condition ? "PASS  " : "FAIL  ") + message);
        if (!condition) {
            failures++;
        }
    }

    private static void createDummySubmissions(Path dir) throws IOException {
        Map<String, String> jiagu = allFiles("jiagu.wen.2025/", "jiagu.wen.2025");
        jiagu.put("__MACOSX/jiagu.wen.2025/._" + firstQuestion(), "junk");
        zip(dir.resolve("jiagu.wen.2025.zip"), jiagu);
        zip(dir.resolve("amy.tan.2025.zip"), allFiles(placeholder + "/", "amy.tan.2025"));
        zip(dir.resolve("jing.lim.2021.zip"), allFiles("", null));

        // first question folder present but empty, last question folder missing
        Map<String, String> bob = new LinkedHashMap<>();
        bob.put("bob.lee.2025/" + firstQuestion() + "/", "");
        expected.keySet().stream().skip(1).limit(expected.size() - 2L)
                .forEach(q -> bob.putAll(questionFiles("bob.lee.2025/", q, "bob.lee.2025")));
        zip(dir.resolve("bob.lee.2025.zip"), bob);

        // nested one level too deep, first question folder lower-cased, last question's files loose in the root
        String john = "submission/john.doe.2025/";
        Map<String, String> johnFiles = new LinkedHashMap<>();
        for (String q : expected.keySet()) {
            String folder = q.equals(firstQuestion()) ? q.toLowerCase() + "/" : q.equals(lastQuestion()) ? "" : q + "/";
            expected.get(q).forEach(f -> johnFiles.put(john + folder + f, javaFile(f, "john.doe.2025")));
        }
        zip(dir.resolve("john.doe.2025.zip"), johnFiles);

        Map<String, String> sam = allFiles("samng/", "sam.ng.2025");
        sam.put("samng/" + lastFile(), "// Name: Someone Else\n// Email: someone.else.2025@smu.edu.sg\n"
                + "public class " + className(expected.get(lastQuestion()).get(0)) + " {}\n");
        zip(dir.resolve("sam.ng.2025.zip"), sam);
        // wrong zip names: the username has to come from the email in the file headers
        zip(dir.resolve("T2.zip"), allFiles("pei.koh.2024/", "pei.koh.2024"));
        Map<String, String> ken = new LinkedHashMap<>();
        for (String q : expected.keySet()) {
            expected.get(q).forEach(f -> ken.put("01400003/" + q + "/" + f,
                    "/*\n * Name: Ken\n * Email ID:ken.ong.2022\n */\npublic class " + className(f) + " {}\n"));
        }
        zip(dir.resolve("Ken submission.zip"), ken);
        zip(dir.resolve("Lab Test.zip"), allFiles("", null));
        zip(dir.resolve("Lab Test 2.zip"), allFiles("", null));
        zip(dir.resolve("2023-2024-jiagu.wen.2025.zip"), allFiles("jiagu.wen.2025/", "jiagu.wen.2025"));
        Files.writeString(dir.resolve("broken.user.2025.zip"), "this is not a zip file");
        Files.writeString(dir.resolve("rar.user.2025.rar"), "pretend rar");
    }

    private static Map<String, String> allFiles(String prefix, String author) {
        Map<String, String> files = new LinkedHashMap<>();
        expected.keySet().forEach(q -> files.putAll(questionFiles(prefix, q, author)));
        return files;
    }

    private static Map<String, String> questionFiles(String prefix, String question, String author) {
        Map<String, String> files = new LinkedHashMap<>();
        expected.get(question).forEach(f -> files.put(prefix + question + "/" + f, javaFile(f, author)));
        return files;
    }

    private static String firstQuestion() {
        return expected.keySet().iterator().next();
    }

    private static String lastQuestion() {
        return List.copyOf(expected.keySet()).get(expected.size() - 1);
    }

    private static String firstFile() {
        return firstQuestion() + "/" + expected.get(firstQuestion()).get(0);
    }

    private static String lastFile() {
        return lastQuestion() + "/" + expected.get(lastQuestion()).get(0);
    }

    private static String className(String fileName) {
        return fileName.substring(0, fileName.length() - ".java".length());
    }

    private static String javaFile(String fileName, String author) {
        String header = author == null ? "" : "// Name: " + author + "\n// Email: " + author + "@smu.edu.sg\n";
        return header + "public class " + className(fileName) + " {\n}\n";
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

    private static Path writeConfig(Path temp, AppConfig real) throws IOException {
        Path config = temp.resolve("test.properties");
        String base = temp.toString().replace('\\', '/');
        Files.writeString(config, String.join("\n",
                "submissions.dir=" + base + "/submissions",
                "work.dir=" + base + "/work",
                "arranged.dir=" + base + "/arranged",
                "report.file=" + base + "/report.csv",
                "placeholder.folder=" + real.placeholderFolder(),
                "username.pattern=[a-z]+(\\\\.[a-z]+)*\\\\.\\\\d{4}",
                "email.domain=smu.edu.sg",
                "header.scan.lines=10",
                "questions=" + String.join(",", real.expectedFiles().keySet()),
                real.expectedFiles().entrySet().stream()
                        .map(e -> "question." + e.getKey() + "=" + String.join(",", e.getValue()))
                        .collect(Collectors.joining("\n"))));
        return config;
    }
}

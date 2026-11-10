package validation;

import static testsupport.Check.*;

import config.AppConfig;
import java.nio.file.*;
import java.util.*;
import model.*;
import testsupport.Check;

/**
 * Unit tests for submission arrangement, mapped to the exam's submission instructions:
 * rule 8   - root folder renamed to the Email ID (e.g. jiagu.wen.2025)
 * rule 9   - name / Email ID header comment in every source file
 * rule 10b - Java file names must not change
 * "Ensure Q1a.java, Q1b.java are in the folder <email ID>/Q1" - question folder layout
 */
public final class ArrangementPipelineTest {
    private static final String GOOD_Q1A = """
            /*
             * Name    : Jia Gu Wen
             * Email ID: jiagu.wen.2025
             */
            public class Q1a { }
            """;
    private static final String GOOD_Q1B = GOOD_Q1A.replace("Q1a", "Q1b");

    public static void main(String[] args) throws Exception {
        correctSubmission();
        placeholderFolderNotRenamed();
        wrongFolderName();
        noUsernameFolder();
        extraNesting();
        wrongQuestionFolderCase();
        misplacedFile();
        missingFile();
        missingHeaderIsInserted();
        headerNamesSomeoneElse();
        zipNameNotAUsername();
        duplicateUsernames();
        notAZip();
        corruptZip();
        done("ArrangementPipelineTest");
    }

    private static Path root;

    private static ArrangementPipeline pipeline() throws Exception {
        root = Check.tempDir("arrange-test-");
        AppConfig config = AppConfig.load(Check.projectRoot().resolve("app/backend/config/app.properties"))
                .with(Map.of("work.dir", root.resolve("work").toString(),
                        "arranged.dir", root.resolve("arranged").toString()))
                .withExpectedFiles(Map.of("Q1", List.of("Q1a.java", "Q1b.java")));
        return new ArrangementPipeline(config);
    }

    private static Path zip(String name, Map<String, String> entries) throws Exception {
        return Check.zipEntries(root.resolve(name), entries);
    }

    private static Set<AnomalyType> types(Submission s) {
        Set<AnomalyType> types = EnumSet.noneOf(AnomalyType.class);
        s.getAnomalies().forEach(a -> types.add(a.type()));
        return types;
    }

    private static Optional<Anomaly> anomaly(Submission s, AnomalyType type) {
        return s.getAnomalies().stream().filter(a -> a.type() == type).findFirst();
    }

    private static void arrangedHas(Submission s, String relative) {
        that(s.getArrangedDir() != null && Files.isRegularFile(s.getArrangedDir().resolve(relative)),
                s.getUsername() + " arranged folder has " + relative);
    }

    private static void correctSubmission() throws Exception {
        section("correctly named and laid out submission has no anomalies");
        ArrangementPipeline p = pipeline();
        Submission s = p.process(zip("jiagu.wen.2025.zip", Map.of(
                "jiagu.wen.2025/Q1/Q1a.java", GOOD_Q1A, "jiagu.wen.2025/Q1/Q1b.java", GOOD_Q1B)));
        equal("jiagu.wen.2025", s.getUsername(), "username from zip name");
        that(s.getAnomalies().isEmpty(), "no anomalies, got " + types(s));
        arrangedHas(s, "Q1/Q1a.java");
        arrangedHas(s, "Q1/Q1b.java");
        equal("Jia Gu Wen", s.getStudentName(), "student name read from header");
    }

    private static void placeholderFolderNotRenamed() throws Exception {
        section("rule 8: root folder left as RenameToYourUsername is detected and recovered");
        ArrangementPipeline p = pipeline();
        Submission s = p.process(zip("jiagu.wen.2025.zip", Map.of(
                "RenameToYourUsername/Q1/Q1a.java", GOOD_Q1A, "RenameToYourUsername/Q1/Q1b.java", GOOD_Q1B)));
        that(types(s).contains(AnomalyType.PLACEHOLDER_FOLDER_NAME), "placeholder folder anomaly, got " + types(s));
        arrangedHas(s, "Q1/Q1a.java");
    }

    private static void wrongFolderName() throws Exception {
        section("rule 8: root folder named something else (e.g. student number)");
        ArrangementPipeline p = pipeline();
        Submission s = p.process(zip("jiagu.wen.2025.zip", Map.of(
                "01400003/Q1/Q1a.java", GOOD_Q1A, "01400003/Q1/Q1b.java", GOOD_Q1B)));
        that(types(s).contains(AnomalyType.WRONG_FOLDER_NAME), "wrong folder anomaly, got " + types(s));
        arrangedHas(s, "Q1/Q1b.java");
    }

    private static void noUsernameFolder() throws Exception {
        section("question folders directly at the zip root");
        ArrangementPipeline p = pipeline();
        Submission s = p.process(zip("jiagu.wen.2025.zip", Map.of("Q1/Q1a.java", GOOD_Q1A, "Q1/Q1b.java", GOOD_Q1B)));
        that(types(s).contains(AnomalyType.MISSING_USERNAME_FOLDER), "missing username folder, got " + types(s));
        arrangedHas(s, "Q1/Q1a.java");
    }

    private static void extraNesting() throws Exception {
        section("question folders nested an extra level deep");
        ArrangementPipeline p = pipeline();
        Submission s = p.process(zip("jiagu.wen.2025.zip", Map.of(
                "jiagu.wen.2025/jiagu.wen.2025/Q1/Q1a.java", GOOD_Q1A,
                "jiagu.wen.2025/jiagu.wen.2025/Q1/Q1b.java", GOOD_Q1B)));
        that(types(s).contains(AnomalyType.EXTRA_NESTING), "extra nesting, got " + types(s));
        arrangedHas(s, "Q1/Q1a.java");
    }

    private static void wrongQuestionFolderCase() throws Exception {
        section("question folder 'q1' instead of 'Q1'");
        ArrangementPipeline p = pipeline();
        Submission s = p.process(zip("jiagu.wen.2025.zip", Map.of(
                "jiagu.wen.2025/q1/Q1a.java", GOOD_Q1A, "jiagu.wen.2025/q1/Q1b.java", GOOD_Q1B)));
        that(types(s).contains(AnomalyType.WRONG_QUESTION_FOLDER_CASE), "folder case anomaly, got " + types(s));
        arrangedHas(s, "Q1/Q1a.java");
    }

    private static void misplacedFile() throws Exception {
        section("answer file outside its question folder is moved back");
        ArrangementPipeline p = pipeline();
        Submission s = p.process(zip("jiagu.wen.2025.zip", Map.of(
                "jiagu.wen.2025/Q1/Q1a.java", GOOD_Q1A, "jiagu.wen.2025/Q1b.java", GOOD_Q1B)));
        that(types(s).contains(AnomalyType.MISPLACED_FILE), "misplaced file, got " + types(s));
        arrangedHas(s, "Q1/Q1b.java");
    }

    private static void missingFile() throws Exception {
        section("rule 10b: renamed / missing Java file is reported");
        ArrangementPipeline p = pipeline();
        Submission s = p.process(zip("jiagu.wen.2025.zip", Map.of(
                "jiagu.wen.2025/Q1/Q1a.java", GOOD_Q1A, "jiagu.wen.2025/Q1/q1b_final.java", GOOD_Q1B)));
        Optional<Anomaly> missing = anomaly(s, AnomalyType.MISSING_FILE);
        that(missing.isPresent(), "missing file anomaly, got " + types(s));
        missing.ifPresent(a -> contains(a.detail(), "Q1b.java", "detail names Q1/Q1b.java"));
    }

    private static void missingHeaderIsInserted() throws Exception {
        section("rule 9: file without the name/email header gets one inserted and is flagged");
        ArrangementPipeline p = pipeline();
        Submission s = p.process(zip("jiagu.wen.2025.zip", Map.of(
                "jiagu.wen.2025/Q1/Q1a.java", "public class Q1a { }\n",
                "jiagu.wen.2025/Q1/Q1b.java", GOOD_Q1B)));
        Optional<Anomaly> header = anomaly(s, AnomalyType.MISSING_HEADER);
        that(header.isPresent(), "missing header anomaly, got " + types(s));
        header.ifPresent(a -> {
            that(a.autoFixed(), "header is auto-fixed");
            contains(a.detail(), "Q1a.java", "detail names the file");
        });
        String fixed = Files.readString(s.getArrangedDir().resolve("Q1/Q1a.java"));
        contains(fixed, "jiagu.wen.2025", "inserted header carries the username");
        contains(fixed, "public class Q1a", "original code kept after the header");
    }

    private static void headerNamesSomeoneElse() throws Exception {
        section("header naming a different student is flagged (possible copied file)");
        ArrangementPipeline p = pipeline();
        Submission s = p.process(zip("jiagu.wen.2025.zip", Map.of(
                "jiagu.wen.2025/Q1/Q1a.java", "// Name: Amy Tan\n// Email: amy.tan.2025@smu.edu.sg\npublic class Q1a {}\n",
                "jiagu.wen.2025/Q1/Q1b.java", GOOD_Q1B)));
        Optional<Anomaly> mismatch = anomaly(s, AnomalyType.HEADER_MISMATCH);
        that(mismatch.isPresent(), "header mismatch, got " + types(s));
        mismatch.ifPresent(a -> that(!a.autoFixed(), "mismatch is left for a person to review"));
    }

    private static void zipNameNotAUsername() throws Exception {
        section("zip named 'submission.zip' is renamed from the header email");
        ArrangementPipeline p = pipeline();
        Submission s = p.process(zip("submission.zip", Map.of(
                "x/Q1/Q1a.java", GOOD_Q1A, "x/Q1/Q1b.java", GOOD_Q1B)));
        equal("jiagu.wen.2025", s.getUsername(), "username recovered from Email ID header");
        that(types(s).contains(AnomalyType.INVALID_USERNAME), "invalid username recorded, got " + types(s));
    }

    private static void duplicateUsernames() throws Exception {
        section("two zips for the same student do not overwrite each other");
        ArrangementPipeline p = pipeline();
        Map<String, String> files = Map.of("jiagu.wen.2025/Q1/Q1a.java", GOOD_Q1A, "jiagu.wen.2025/Q1/Q1b.java", GOOD_Q1B);
        Path dir = Files.createDirectories(root.resolve("second"));
        Submission first = p.process(zip("jiagu.wen.2025.zip", files));
        Submission second = p.process(Check.zipEntries(dir.resolve("2023-2024-jiagu.wen.2025.zip"), files));
        equal("jiagu.wen.2025", first.getUsername(), "first keeps the name");
        equal("jiagu.wen.2025-2", second.getUsername(), "second gets a suffix (course prefix stripped)");
        that(types(second).contains(AnomalyType.DUPLICATE_USERNAME), "duplicate flagged");
    }

    private static void notAZip() throws Exception {
        section("a .rar upload is reported, not crashed on");
        ArrangementPipeline p = pipeline();
        Submission s = p.process(Check.write(root.resolve("jiagu.wen.2025.rar"), "not a zip"));
        that(types(s).contains(AnomalyType.UNSUPPORTED_ARCHIVE), "unsupported archive");
        that(s.getArrangedDir() == null, "nothing arranged");
    }

    private static void corruptZip() throws Exception {
        section("a corrupt zip is reported, not crashed on");
        ArrangementPipeline p = pipeline();
        Submission s = p.process(Check.write(root.resolve("jiagu.wen.2025.zip"), "PK\u0003\u0004garbage"));
        that(types(s).contains(AnomalyType.INVALID_ZIP) || types(s).contains(AnomalyType.PROCESSING_ERROR)
                || types(s).contains(AnomalyType.NO_QUESTION_FOLDERS), "corrupt zip reported, got " + types(s));
    }
}

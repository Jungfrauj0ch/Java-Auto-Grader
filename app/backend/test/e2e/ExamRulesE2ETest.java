package e2e;

import static testsupport.Check.*;

import config.AppConfig;
import grader.GradingPipeline;
import grader.PipelineListener;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import marking.*;
import model.AnomalyType;
import testsupport.Check;

/**
 * End-to-end test of the IS442 exam instructions through the full GradingPipeline
 * (unzip -> arrange -> header check -> compile -> run official testers -> mark -> save).
 *
 * Every student starts from a real full-marks submission (ping.lee.2023, 20/20) with one
 * instruction broken, so each mark difference is caused by that rule alone:
 *
 *   good.student.2025       follows every rule                         -> 20
 *   compile.error.2025      rule 7: Q1a.java does not compile           -> Q1a 0, rest graded (17)
 *   infinite.loop.2025      Q2a hangs; batch must still finish          -> Q2a timeout (15)
 *   missing.comparator.2025 Q3 file missing ("Only these files marked") -> Q3 0 (16)
 *   place.holder.2025       rule 8: root folder not renamed             -> flagged, still 20
 *   no.header.2025          rule 9: no name/email header in Q1a.java    -> header inserted, -0.5 penalty (19.5)
 *   stale.class.2025        ShapeComparator.java deleted, .class kept    -> Q3 must score 0 (16)
 */
public final class ExamRulesE2ETest {

    public static void main(String[] args) throws Exception {
        Path project = Check.projectRoot();
        Path work = Check.tempDir("e2e-rules-");
        Path base = work.resolve("base");
        Check.unzip(project.resolve("data/student-submission/2023-2024-ping.lee.2023.zip"), base);
        Path reference = base.resolve("ping.lee.2023");
        Path submissions = Files.createDirectories(work.resolve("submissions"));

        variant(reference, work, submissions, "good.student.2025", "good.student.2025", folder -> { });
        variant(reference, work, submissions, "compile.error.2025", "compile.error.2025", folder ->
                edit(folder.resolve("Q1/Q1a.java"), "return ans;", "return ans"));
        variant(reference, work, submissions, "infinite.loop.2025", "infinite.loop.2025", folder ->
                edit(folder.resolve("Q2/Q2a.java"), "public static double getAverageAge(String filename, String surname) {",
                        "public static double getAverageAge(String filename, String surname) {\n"
                                + "        while (filename != null) { }"));
        variant(reference, work, submissions, "missing.comparator.2025", "missing.comparator.2025", folder -> {
            Files.delete(folder.resolve("Q3/ShapeComparator.java"));
            Files.deleteIfExists(folder.resolve("Q3/ShapeComparator.class"));
        });
        // Source removed but the student's own compiled ShapeComparator.class left behind.
        variant(reference, work, submissions, "stale.class.2025", "stale.class.2025", folder ->
                Files.delete(folder.resolve("Q3/ShapeComparator.java")));
        variant(reference, work, submissions, "place.holder.2025", "RenameToYourUsername", folder -> { });
        variant(reference, work, submissions, "no.header.2025", "no.header.2025", folder -> {
            Path q1a = folder.resolve("Q1/Q1a.java");
            String source = Files.readString(q1a);
            Files.writeString(q1a, source.substring(source.indexOf("*/") + 2));
        });

        AppConfig config = AppConfig.load(project.resolve("app/backend/config/app.properties")).with(Map.of(
                "submissions.dir", submissions.toString(),
                "work.dir", work.resolve("work").toString(),
                "arranged.dir", work.resolve("arranged").toString(),
                "report.file", work.resolve("issues-report.csv").toString(),
                "results.dir", work.resolve("results").toString(),
                "tester.timeout.seconds", "3",
                "grading.penalty.MISSING_HEADER", "0.5"));
        List<String> log = Collections.synchronizedList(new ArrayList<>());
        GradingPipeline.Result result = new GradingPipeline(config, project.resolve("data/Tester-Files"))
                .run(new PipelineListener() {
                    @Override
                    public void log(String message) {
                        log.add(message);
                    }
                });
        GradingRun run = result.run();

        section("batch completes and is saved even with broken submissions");
        equal(7, run.students().size(), "all seven graded");
        that(Files.isRegularFile(result.savedTo().resolve("scores.csv")), "scores.csv written");
        near(20.0, result.scheme().maxTotal(), "paper out of 20");

        section("a submission that follows every rule gets full marks");
        StudentResult good = student(run, "good.student.2025");
        near(20.0, good.total(), "good student 20/20");
        that(!good.needsReview(), "good student not flagged: " + good.flags());

        section("rule 7: only code that compiles is graded");
        StudentResult compile = student(run, "compile.error.2025");
        equal(GradeStatus.COMPILE_ERROR, part(compile, "Q1a").status(), "Q1a compile error");
        near(0.0, part(compile, "Q1a").awarded(), "Q1a scores 0");
        near(3.0, part(compile, "Q1b").awarded(), "Q1b in the same folder still graded");
        near(17.0, compile.total(), "loses only Q1a's 3 marks");
        that(compile.needsReview(), "flagged for review");

        section("an infinite loop is stopped and the rest of the paper is graded");
        StudentResult loop = student(run, "infinite.loop.2025");
        equal(GradeStatus.TIMEOUT, part(loop, "Q2a").status(), "Q2a timed out");
        near(0.0, part(loop, "Q2a").awarded(), "no tests passed before the hang");
        near(5.0, part(loop, "Q2b").awarded(), "Q2b unaffected");
        near(15.0, loop.total(), "loses only Q2a's 5 marks");

        section("required files: missing ShapeComparator.java");
        StudentResult missing = student(run, "missing.comparator.2025");
        near(0.0, part(missing, "Q3").awarded(), "Q3 scores 0");
        that(part(missing, "Q3").status().isProblem(), "Q3 status is a problem: " + part(missing, "Q3").status());
        near(16.0, missing.total(), "loses only Q3's 4 marks");
        that(missing.flags().stream().anyMatch(f -> f.startsWith("Q3:")), "Q3 flagged: " + missing.flags());

        section("only submitted .java source is marked, not a compiled .class left in the folder");
        StudentResult stale = student(run, "stale.class.2025");
        near(0.0, part(stale, "Q3").awarded(),
                "Q3 without ShapeComparator.java scores 0 even though ShapeComparator.class is present");
        near(16.0, stale.total(), "stale class does not earn Q3's marks");

        section("rule 8: root folder not renamed to the Email ID");
        StudentResult placeholder = student(run, "place.holder.2025");
        near(20.0, placeholder.total(), "code is still graded");
        that(hasAnomalyFlagOrFix(result, "place.holder.2025", AnomalyType.PLACEHOLDER_FOLDER_NAME),
                "placeholder folder recorded in the issues report");

        section("rule 9: missing name/email header");
        StudentResult noHeader = student(run, "no.header.2025");
        near(0.5, noHeader.penalty(), "0.5 penalty for the missing header");
        near(19.5, noHeader.total(), "20 - 0.5");
        that(noHeader.penaltyReasons().stream().anyMatch(r -> r.contains("Q1a.java")), "penalty names Q1a.java");
        that(!noHeader.needsReview() || noHeader.flags().stream().noneMatch(f -> f.contains("header")),
                "auto-fixed header is a penalty, not a review flag");

        section("issues-report.csv lists the submission problems");
        String issues = Files.readString(result.savedTo().resolve("issues-report.csv"));
        contains(issues, "no.header.2025", "header problem in the report");
        contains(issues, "place.holder.2025", "folder name problem in the report");
        done("ExamRulesE2ETest");
    }

    private static boolean hasAnomalyFlagOrFix(GradingPipeline.Result result, String username, AnomalyType type)
            throws Exception {
        String issues = Files.readString(result.savedTo().resolve("issues-report.csv"));
        return issues.lines().anyMatch(line -> line.contains(username) && line.contains(type.name()))
                || issues.lines().anyMatch(line -> line.contains(username) && line.contains(type.description()));
    }

    private static StudentResult student(GradingRun run, String username) {
        Optional<StudentResult> s = run.student(username);
        that(s.isPresent(), username + " in results");
        return s.orElseThrow();
    }

    private static PartResult part(StudentResult student, String part) {
        return student.part(part).orElseThrow();
    }

    interface Mutation {
        void apply(Path folder) throws Exception;
    }

    /** Copies the reference answer as {@code username}, writes their header, applies one rule break and zips it. */
    private static void variant(Path reference, Path work, Path submissions, String username, String rootFolder,
            Mutation mutation) throws Exception {
        Path folder = work.resolve("variants").resolve(username).resolve(rootFolder);
        Check.copyTree(reference, folder);
        try (var files = Files.walk(folder)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                Files.writeString(file, Files.readString(file).replace("ping.lee.2023", username));
            }
        }
        mutation.apply(folder);
        Check.zipFolder(folder, submissions.resolve(username + ".zip"), true);
    }

    private static void edit(Path file, String from, String to) throws Exception {
        String source = Files.readString(file);
        if (!source.contains(from)) {
            throw new IllegalStateException("Fixture edit not found in " + file + ": " + from);
        }
        Files.writeString(file, source.replace(from, to));
    }
}

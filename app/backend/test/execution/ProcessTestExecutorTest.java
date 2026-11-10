package execution;

import static testsupport.Check.*;

import java.nio.file.*;
import java.time.Duration;
import java.util.List;
import marking.TesterInfo;
import model.*;
import testsupport.Check;

/**
 * Unit tests for compiling and running one tester against one student's question folder.
 * rule 7  - code must compile with the provided test class; a compile error is reported, not thrown
 * rule 5  - grading is automated with different test data, so the official tester replaces any
 *           tester the student left in their folder
 * Infinite loops and crashes must not stop the batch.
 */
public final class ProcessTestExecutorTest {
    private static final String TESTER = """
            public class Q1aTester extends Q1a {
                public static void main(String[] args) {
                    double score = 0;
                    System.out.println("Test 1: twice(2)");
                    if (twice(2) == 4) { score += 1; System.out.println("Passed"); } else { System.out.println("Failed"); }
                    System.out.println(score);
                }
            }
            """;
    private static final ProcessTestExecutor EXECUTOR =
            new ProcessTestExecutor(Duration.ofSeconds(2), Duration.ofSeconds(30));

    public static void main(String[] args) throws Exception {
        passes();
        compileError();
        infiniteLoopTimesOut();
        runtimeCrash();
        missingQuestionFolder();
        missingAnswerFile();
        studentTesterIsReplaced();
        staleStudentClassIsNotGraded();
        done("ProcessTestExecutorTest");
    }

    /**
     * "Only these files will be marked": a student-written class (here Doubler, like ShapeComparator in Q3)
     * whose .java is missing must not run from a .class the student compiled earlier. A course-provided
     * binary with no source (Official, like Shape.class) must still be usable.
     */
    private static void staleStudentClassIsNotGraded() throws Exception {
        section("stale student .class is dropped; course-provided .class is kept");
        Path build = root.resolve("stale-build");
        Check.write(build.resolve("Official.java"), "public class Official { public static int two() { return 2; } }");
        Check.write(build.resolve("Doubler.java"), "public class Doubler { public static int twice(int x) { return x * Official.two(); } }");
        int javac = javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-d", build.toString(), build.resolve("Official.java").toString(), build.resolve("Doubler.java").toString());
        equal(0, javac, "fixture classes compiled");

        Path base = root.resolve("stale");
        Path tester = Check.write(base.resolve("testers/Q1aTester.java"), TESTER);
        Path question = Files.createDirectories(base.resolve("student/Q1"));
        Check.write(question.resolve("Q1a.java"), "public class Q1a { static int twice(int x) { return Doubler.twice(x); } }");
        Files.copy(build.resolve("Official.class"), question.resolve("Official.class"));
        Files.copy(build.resolve("Doubler.class"), question.resolve("Doubler.class")); // Doubler.java not submitted
        TesterInfo info = new TesterInfo("Q1aTester", "Q1a", "Q1", tester, 1, 1, List.of("Q1a.java"));

        ExecutionResult guarded = EXECUTOR.executeTester("s", question, info, List.of("Q1a.java", "Doubler.java"));
        equal(ExecutionStatus.COMPILE_ERROR, guarded.status(), "Doubler is student-written, so its .class is ignored");
        contains(guarded.compilerOutput(), "Doubler", "compile error names the missing class");

        Check.write(question.resolve("Doubler.java"),
                "public class Doubler { public static int twice(int x) { return x * Official.two(); } }");
        ExecutionResult submitted = EXECUTOR.executeTester("s", question, info, List.of("Q1a.java", "Doubler.java"));
        equal(ExecutionStatus.COMPLETED, submitted.status(), "with Doubler.java submitted it compiles against Official.class");
        contains(submitted.stdout(), "Passed", "and passes");
    }

    private static Path root = Check.tempDir("executor-test-");
    private static int n;

    private static ExecutionResult run(String q1a) throws Exception {
        Path base = root.resolve("case" + (n++));
        Path tester = Check.write(base.resolve("testers/Q1aTester.java"), TESTER);
        Path question = Files.createDirectories(base.resolve("student/Q1"));
        if (q1a != null) {
            Check.write(question.resolve("Q1a.java"), q1a);
        }
        TesterInfo info = new TesterInfo("Q1aTester", "Q1a", "Q1", tester, 1, 1, List.of("Q1a.java"));
        return EXECUTOR.executeTester("s", question, info, List.of("Q1a.java"));
    }

    private static void passes() throws Exception {
        section("correct answer compiles, runs and prints the score");
        ExecutionResult r = run("public class Q1a { static int twice(int x) { return 2 * x; } }");
        equal(ExecutionStatus.COMPLETED, r.status(), "completed");
        equal(0, r.exitCode(), "exit code 0");
        contains(r.stdout(), "Passed", "tester verdict captured");
        that(r.stdout().trim().endsWith("1.0"), "score is the last line");
        that(r.compilerOutput().isEmpty(), "no compiler output");
    }

    private static void compileError() throws Exception {
        section("rule 7: compile error is reported with javac diagnostics");
        ExecutionResult r = run("public class Q1a { static int twice(int x) { return 2 * x } }");
        equal(ExecutionStatus.COMPILE_ERROR, r.status(), "compile error status");
        contains(r.compilerOutput(), "Q1a.java", "diagnostic names the student file");
        that(r.stdout().isEmpty(), "tester never ran");
    }

    private static void infiniteLoopTimesOut() throws Exception {
        section("infinite loop is stopped at the time limit");
        long start = System.nanoTime();
        ExecutionResult r = run("public class Q1a { static int twice(int x) { while (true) { } } }");
        long seconds = Duration.ofNanos(System.nanoTime() - start).toSeconds();
        equal(ExecutionStatus.TIMEOUT, r.status(), "timeout status");
        that(seconds < 20, "returned soon after the 2s limit (took " + seconds + "s)");
        contains(r.stdout(), "Test 1", "output before the hang is kept");
    }

    private static void runtimeCrash() throws Exception {
        section("uncaught exception outside the tester's try/catch is a runtime error");
        ExecutionResult r = run("public class Q1a { static { if (true) throw new RuntimeException(\"boom\"); } "
                + "static int twice(int x) { return 2 * x; } }");
        equal(ExecutionStatus.RUNTIME_ERROR, r.status(), "runtime error");
        contains(r.stderr(), "boom", "exception text captured");
    }

    private static void missingQuestionFolder() throws Exception {
        section("missing question folder");
        Path tester = Check.write(root.resolve("mq/Q1aTester.java"), TESTER);
        TesterInfo info = new TesterInfo("Q1aTester", "Q1a", "Q1", tester, 1, 1, List.of("Q1a.java"));
        ExecutionResult r = EXECUTOR.executeTester("s", root.resolve("mq/nope"), info, List.of("Q1a.java"));
        equal(ExecutionStatus.MISSING_SOURCE, r.status(), "missing source");
    }

    private static void missingAnswerFile() throws Exception {
        section("rule 10b: answer file not present under the expected name");
        ExecutionResult r = run(null);
        equal(ExecutionStatus.MISSING_SOURCE, r.status(), "missing source");
        contains(r.stderr(), "Q1a.java", "reason names the file");
    }

    private static void studentTesterIsReplaced() throws Exception {
        section("a tester left in the student folder cannot fake a full score");
        Path base = root.resolve("cheat");
        Path tester = Check.write(base.resolve("testers/Q1aTester.java"), TESTER);
        Path question = Files.createDirectories(base.resolve("student/Q1"));
        Check.write(question.resolve("Q1a.java"), "public class Q1a { static int twice(int x) { return 0; } }");
        Check.write(question.resolve("Q1aTester.java"), """
                public class Q1aTester extends Q1a {
                    public static void main(String[] a) { System.out.println("Test 1: x"); System.out.println("Passed"); System.out.println(1.0); }
                }
                """);
        TesterInfo info = new TesterInfo("Q1aTester", "Q1a", "Q1", tester, 1, 1, List.of("Q1a.java"));
        ExecutionResult r = EXECUTOR.executeTester("s", question, info, List.of("Q1a.java"));
        contains(r.stdout(), "Failed", "official tester ran and failed the wrong answer");
    }
}

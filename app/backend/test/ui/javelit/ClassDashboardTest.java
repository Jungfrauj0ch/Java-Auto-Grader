package ui.javelit;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import marking.GradeStatus;
import marking.GradingRun;
import marking.PartResult;
import marking.QuestionResult;
import marking.ResultStore;
import marking.StudentResult;
import marking.TestCaseResult;
import marking.TestOutcome;

/* The frontend dashboard's figures, read back from a run saved by the real ResultStore. */
public final class ClassDashboardTest {
    private static int checks;

    private ClassDashboardTest() {
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("class-dashboard-");
        try {
            Path saved = new ResultStore(root.resolve("results")).save(new GradingRun("20261030-090000",
                    LocalDateTime.of(2026, 10, 30, 9, 0), "synthetic fixture", List.of(
                            student("amy.top.2025", 10, 10, List.of()),
                            student("ben.mid.2025", 7, 7, List.of("Q1b: Timed out - Stopped at the time limit")),
                            student("cat.pass.2025", 5, 5, List.of()),
                            student("dan.near.2025", 5, 4, List.of()),
                            student("eve.zero.2025", 0, 0, List.of("Q1a: Compile error - missing semicolon")),
                            student("fay.low.2025", 3, 3, List.of()))));
            Path config = Files.writeString(root.resolve("app.properties"), "analytics.pass.percent=50\n",
                    StandardCharsets.UTF_8);

            ClassDashboard dashboard = ClassDashboard.load(saved, config);
            distribution(dashboard);
            followUps(dashboard);
            check(dashboard.analytics().size() == 6 && dashboard.passing() == 3,
                    "three of six students reach the 50% pass mark, counting exactly 50% as a pass");
            check(dashboard.analytics().parts().size() == 2 && dashboard.analytics().hardestTestCases(5).size() == 2,
                    "per-part analytics and test cases come from the saved run");

            Path lenient = Files.writeString(root.resolve("lenient.properties"), "analytics.pass.percent=40\n",
                    StandardCharsets.UTF_8);
            ClassDashboard lower = ClassDashboard.load(saved, lenient);
            check(lower.passing() == 4 && !lower.belowPassMark(lower.distribution().get(4))
                            && lower.belowPassMark(lower.distribution().get(3)),
                    "the pass mark comes from analytics.pass.percent in the config");

            Path notARun = Files.createDirectories(root.resolve("results").resolve("not-a-run"));
            try {
                ClassDashboard.load(notARun, config);
                throw new AssertionError("a folder without saved marks was loaded");
            } catch (IOException expected) {
                check(true, "a folder without saved marks is reported instead of shown as an empty class");
            }
            System.out.println("ClassDashboardTest: " + checks + " checks passed.");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private static void distribution(ClassDashboard dashboard) {
        List<ClassDashboard.Band> bands = dashboard.distribution();
        check(bands.size() == 10 && bands.get(0).label().equals("0-10") && bands.get(9).label().equals("90-100"),
                "ten labelled bands cover 0 to 100 percent");
        int[] expected = {1, 0, 0, 1, 1, 1, 0, 1, 0, 1};
        for (int i = 0; i < expected.length; i++) {
            check(bands.get(i).students() == expected[i], "band " + bands.get(i).label() + " holds "
                    + expected[i] + " student(s); 50% and 70% start their bands and 100% is in the top band");
        }
        check(dashboard.belowPassMark(bands.get(4)) && !dashboard.belowPassMark(bands.get(5)),
                "bands entirely below 50% are marked, the band starting at 50% is not");
    }

    private static void followUps(ClassDashboard dashboard) {
        List<String> order = new ArrayList<>();
        for (ClassDashboard.FollowUp followUp : dashboard.followUps()) {
            order.add(followUp.student().username());
        }
        check(order.equals(List.of("eve.zero.2025", "fay.low.2025", "dan.near.2025", "ben.mid.2025")),
                "students below the pass mark or flagged are listed lowest percentage first: " + order);
        ClassDashboard.FollowUp eve = dashboard.followUps().get(0);
        check(eve.reasons().equals(List.of(ClassDashboard.BELOW_PASS_MARK, "Q1a: Compile error - missing semicolon"))
                        && eve.rank() == 6, "the pass mark comes before review flags, with the student's class rank");
        ClassDashboard.FollowUp ben = dashboard.followUps().get(3);
        check(ben.reasons().equals(List.of("Q1b: Timed out - Stopped at the time limit")) && ben.rank() == 2,
                "a passing student appears only for their review flag");
    }

    // Two sub-questions of 10 marks each; every part has one test case.
    private static StudentResult student(String username, double q1a, double q1b, List<String> flags) {
        PartResult first = part("Q1a", q1a, flags.isEmpty() || !flags.get(0).startsWith("Q1a")
                ? status(q1a) : GradeStatus.COMPILE_ERROR);
        PartResult second = part("Q1b", q1b, flags.isEmpty() || !flags.get(0).startsWith("Q1b")
                ? status(q1b) : GradeStatus.TIMEOUT);
        return new StudentResult(username, StudentResult.UNASSIGNED_SECTION,
                List.of(new QuestionResult("Q1", 1, List.of(first, second))), 0, List.of(), flags);
    }

    private static PartResult part(String name, double awarded, GradeStatus status) {
        TestOutcome outcome = awarded >= 10 ? TestOutcome.PASSED : TestOutcome.FAILED;
        return new PartResult(name, "Q1", name + "Tester", 10, awarded, status,
                List.of(new TestCaseResult(1, name + "(sample)", "", "", outcome, "")), List.of(), "");
    }

    private static GradeStatus status(double awarded) {
        return awarded >= 10 ? GradeStatus.FULL_MARKS : awarded <= 0 ? GradeStatus.ZERO : GradeStatus.PARTIAL;
    }

    private static void check(boolean condition, String description) {
        if (!condition) {
            throw new AssertionError(description);
        }
        checks++;
    }
}

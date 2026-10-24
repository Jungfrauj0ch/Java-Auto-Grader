package ui.cli;

import java.util.*;
import java.io.PrintStream;
import java.nio.file.Path;

import analytics.*;
import grading.*;

/** Plain-text rendering of grading results and analytics for the console. ASCII only. */
final class ConsoleReport {

    private static final int BAR_WIDTH = 40;

    private final PrintStream out;

    ConsoleReport(PrintStream out) {
        this.out = out;
    }

    void heading(String title) {
        out.println();
        out.println("===== " + title + " =====");
    }

    /** One line per student as grading finishes. */
    void studentLine(StudentResult s, int done, int total, boolean verbose) {
        int digits = String.valueOf(total).length();
        String counter = String.format("[%" + digits + "d/%d]", done, total);
        out.printf("%s %-28s %6s / %-4s %6.1f%%  %s%n",
                counter, s.username(), MarkMath.format(s.total()),
                MarkMath.format(s.maxTotal()), s.percent(), s.needsReview() ? "REVIEW" : "");
        if (verbose) {
            for (PartResult p : s.parts()) {
                out.printf("        %-5s %5s / %-3s %-14s %s%n", p.part(), MarkMath.format(p.awarded()),
                        MarkMath.format(p.maxMarks()), p.status().label(),
                        p.remarks().isEmpty() ? "" : p.remarks().get(0));
            }
        }
    }

    void overview(ClassAnalytics a, GradingRun run) {
        heading("Class overview - " + a.section().map(s -> "section " + s).orElse("all sections")
                + " (run " + run.runId() + ")");
        if (a.size() == 0) {
            out.println("No students" + a.section().map(s -> " in section " + s).orElse("") + ".");
            return;
        }
        Statistics t = a.totals();
        Statistics p = a.percents();
        double max = a.maxTotal();
        row2("Students", String.valueOf(a.size()), "Max marks", MarkMath.format(max));
        row2("Mean", marksAndPercent(t.mean(), p.mean()), "Median", marksAndPercent(t.median(), p.median()));
        row2("Std dev", MarkMath.format(t.stdDev()), "Range", MarkMath.format(t.min()) + " - "
                + MarkMath.format(t.max()));
        row2("Q1 / Q3", MarkMath.format(t.q1()) + " / " + MarkMath.format(t.q3()), "Skewness",
                String.format("%.2f %s", t.skewness(), skewWord(t.skewness())));
        row2("Pass rate", pct(a.passRate()) + " (>= " + MarkMath.format(a.settings().passPercent()) + "%)",
                "Needs review", String.valueOf(a.needingReview().size()));
        List<Double> modes = t.modes();
        if (!modes.isEmpty()) {
            List<String> formatted = new ArrayList<>();
            for (double mode : modes) {
                formatted.add(MarkMath.format(mode));
            }
            out.printf("  %-14s %s%n", "Mode", formatted);
        }

        Map<GradeStatus, Integer> statuses = a.statusTotals();
        StringBuilder problems = new StringBuilder();
        for (GradeStatus s : GradeStatus.values()) {
            if (s.isProblem() && statuses.getOrDefault(s, 0) > 0) {
                problems.append(problems.length() == 0 ? "" : ", ").append(statuses.get(s)).append(' ')
                        .append(s.label().toLowerCase());
            }
        }
        if (problems.length() > 0) {
            out.printf("  %-14s %s (sub-questions)%n", "Problems", problems);
        }

        histogram(a.histogram());
        if (a.sections().size() > 1) {
            sections(a);
        }
    }

    void histogram(Histogram h) {
        out.println();
        out.println("  Score distribution (% of max)   # = students   * = bell curve (normal fit)");
        int peak = (int) Math.ceil(Math.max(h.maxCount(), h.maxExpected()));
        double scale = peak == 0 ? 0 : (double) BAR_WIDTH / peak;
        for (int i = 0; i < h.bins(); i++) {
            char[] bar = new char[BAR_WIDTH + 1];
            Arrays.fill(bar, ' ');
            int filled = (int) Math.round(h.count(i) * scale);
            for (int x = 0; x < filled && x < bar.length; x++) {
                bar[x] = '#';
            }
            int curve = (int) Math.round(h.expected(i) * scale);
            if (h.expected(i) > 0.05 && curve < bar.length) {
                bar[curve] = '*';
            }
            out.printf("  %9s |%s %d%n", h.label(i), new String(bar).replaceFirst("\\s+$", ""), h.count(i));
        }
    }

    void sections(ClassAnalytics a) {
        out.println();
        out.printf("  %-14s %8s %9s %9s %8s%n", "Section", "Students", "Mean %", "Median %", "SD %");
        a.sections().forEach((name, s) -> out.printf("  %-14s %8d %9.1f %9.1f %8.1f%n",
                name, s.count(), s.mean(), s.median(), s.stdDev()));
    }

    void questions(ClassAnalytics a) {
        heading("Question analytics - " + a.section().map(s -> "section " + s).orElse("all sections"));
        if (a.size() == 0) {
            out.println("No students.");
            return;
        }
        out.printf("  %-6s %5s %6s %6s %5s  %-9s %-10s %-9s %5s %5s  %s%n", "Item", "Max", "Mean", "Median",
                "SD", "Facility", "Difficulty", "Discrim.", "Full", "Zero", "Problems");
        for (ItemAnalytics q : a.questions()) {
            itemRow(q, "");
            for (ItemAnalytics part : a.parts()) {
                if (part.question().equals(q.name()) && !part.name().equals(q.name())) {
                    itemRow(part, "  ");
                }
            }
        }
        out.println("  Facility = mean / max (higher is easier). Discrimination = top 27% minus bottom 27%.");

        Optional<ItemAnalytics> hardest = a.hardestQuestion();
        Optional<ItemAnalytics> easiest = a.easiestQuestion();
        out.println();
        hardest.ifPresent(h -> out.printf("  Hardest question: %s (facility %s)%n", h.name(), pct(h.facility())));
        easiest.ifPresent(e -> out.printf("  Easiest question: %s (facility %s)%n", e.name(), pct(e.facility())));

        List<TestCaseStat> tests = a.hardestTestCases(5);
        if (!tests.isEmpty()) {
            out.println();
            out.println("  Hardest test cases:");
            for (TestCaseStat t : tests) {
                out.printf("    %-12s %2d/%-2d passed (%5s)  %s%n", t.label(), t.passed(), t.attempts(),
                        pct(t.passRate()), abbreviate(t.description(), 60));
            }
        }
    }

    private void itemRow(ItemAnalytics item, String indent) {
        StringBuilder problems = new StringBuilder();
        appendCount(problems, item.count(GradeStatus.COMPILE_ERROR), "CE");
        appendCount(problems, item.count(GradeStatus.TIMEOUT), "TO");
        appendCount(problems, item.count(GradeStatus.RUNTIME_ERROR), "RE");
        appendCount(problems, item.count(GradeStatus.MISSING), "missing");
        out.printf("  %-6s %5s %6s %6s %5s  %-9s %-10s %-9s %5s %5s  %s%n",
                indent + item.name(), MarkMath.format(item.maxMarks()), dp(item.stats().mean()),
                dp(item.stats().median()), dp(item.stats().stdDev()), pct(item.facility()), item.difficulty(),
                Double.isNaN(item.discrimination()) ? "-"
                        : String.format("%.2f %s", item.discrimination(), item.discriminationQuality()),
                pct(item.fullMarksRate()), pct(item.zeroRate()), problems);
    }

    void student(StudentResult s, Optional<StudentStanding> standing, int classSize) {
        heading(s.username() + " (section " + s.section() + ")");
        out.printf("  Total %s / %s (%.1f%%)", MarkMath.format(s.total()), MarkMath.format(s.maxTotal()), s.percent());
        standing.ifPresent(st -> out.printf("   rank %d of %d, percentile %.0f, z %.2f", st.rank(), classSize,
                st.percentileRank(), st.zScore()));
        out.println();

        for (QuestionResult q : s.questions()) {
            out.println();
            out.printf("  %-5s %5s / %s%s%n", q.question(), MarkMath.format(q.awarded()),
                    MarkMath.format(q.maxMarks()), q.weight() == 1 ? "" : "   (weight x" + MarkMath.format(q.weight()) + ")");
            for (PartResult p : q.parts()) {
                out.printf("    %-5s %5s / %-3s %-14s %s%n", p.part(), MarkMath.format(p.awarded()),
                        MarkMath.format(p.maxMarks()), p.status().label(),
                        p.remarks().isEmpty() ? "" : p.remarks().get(0));
                for (String remark : p.remarks().subList(Math.min(1, p.remarks().size()), p.remarks().size())) {
                    out.println("                               " + remark);
                }
                boolean allNotRun = true;
                for (TestCaseResult test : p.testCases()) {
                    if (test.outcome() != TestOutcome.NOT_RUN) {
                        allNotRun = false;
                        break;
                    }
                }
                if (p.status().isProblem() && allNotRun) {
                    if (p.status() == GradeStatus.COMPILE_ERROR) {
                        String[] lines = p.rawOutput().split("\\r\\n|\\r|\\n", -1);
                        int count = lines.length;
                        if (lines[count - 1].isEmpty()) {
                            count--;
                        }
                        for (int i = 0; i < Math.min(4, count); i++) {
                            out.println("          | " + abbreviate(lines[i], 90));
                        }
                    }
                    out.println("          (" + p.totalTests() + " test(s) not run)");
                    continue;
                }
                for (TestCaseResult t : p.testCases()) {
                    out.printf("          [%-4s] Test %d %s%n", tag(t), t.number(), abbreviate(t.description(), 70));
                    if (t.outcome() == TestOutcome.FAILED && !(t.expected().isEmpty() && t.actual().isEmpty())) {
                        out.println("                 expected " + abbreviate(t.expected(), 60));
                        out.println("                 actual   " + abbreviate(t.actual(), 60));
                    } else if (!t.detail().isEmpty() && !t.passed()) {
                        out.println("                 " + t.detail());
                    }
                }
            }
        }
        if (!s.penaltyReasons().isEmpty()) {
            out.println();
            out.println("  Penalties (-" + MarkMath.format(s.penalty()) + "):");
            s.penaltyReasons().forEach(r -> out.println("    " + r));
        }
        if (s.needsReview()) {
            out.println();
            out.println("  Needs review:");
            s.flags().forEach(f -> out.println("    - " + f));
        }
    }

    void standings(ClassAnalytics a) {
        heading("Ranking - " + a.section().map(s -> "section " + s).orElse("all sections"));
        out.printf("  %4s  %-28s %-10s %7s %7s %6s %6s%n", "Rank", "Student", "Section", "Total", "%", "Pctl", "z");
        for (StudentStanding st : a.standings()) {
            StudentResult s = st.student();
            out.printf("  %4d  %-28s %-10s %7s %6.1f%% %6.0f %6.2f%s%n", st.rank(), s.username(), s.section(),
                    MarkMath.format(s.total()), s.percent(), st.percentileRank(), st.zScore(),
                    s.needsReview() ? "  REVIEW" : "");
        }
        List<StudentStanding> atRisk = a.atRisk();
        if (!atRisk.isEmpty()) {
            out.println();
            List<String> names = new ArrayList<>();
            for (StudentStanding standing : atRisk) {
                names.add(standing.student().username());
            }
            out.println("  Below " + MarkMath.format(a.settings().passPercent()) + "%: " + names);
        }
    }

    void runs(List<Path> runs) {
        heading("Saved runs");
        if (runs.isEmpty()) {
            out.println("  None yet. Grade some submissions first.");
            return;
        }
        for (int i = 0; i < runs.size(); i++) {
            out.printf("  %s%s%n", runs.get(i).getFileName(), i == 0 ? "   (latest)" : "");
        }
    }

    private void row2(String k1, String v1, String k2, String v2) {
        out.printf("  %-14s %-24s %-14s %s%n", k1, v1, k2, v2);
    }

    private static void appendCount(StringBuilder sb, int n, String label) {
        if (n > 0) {
            sb.append(sb.length() == 0 ? "" : " ").append(n).append(' ').append(label);
        }
    }

    private static String tag(TestCaseResult t) {
        switch (t.outcome()) {
            case PASSED:
                return "PASS";
            case FAILED:
                return "FAIL";
            case EXCEPTION:
                return "EXC";
            default:
                return "--";
        }
    }

    private static String marksAndPercent(double marks, double percent) {
        return MarkMath.format(marks) + String.format(" (%.1f%%)", percent);
    }

    private static String skewWord(double skew) {
        if (Double.isNaN(skew) || Math.abs(skew) < 0.5) {
            return "(roughly symmetric)";
        }
        return skew < 0 ? "(tail of low scores)" : "(tail of high scores)";
    }

    static String pct(double fraction) {
        return Double.isNaN(fraction) ? "-" : String.format("%.0f%%", fraction * 100);
    }

    private static String dp(double v) {
        return Double.isNaN(v) ? "-" : String.format("%.2f", v);
    }

    static String abbreviate(String s, int max) {
        String oneLine = s.replace('\n', ' ').replace('\r', ' ');
        return oneLine.length() <= max ? oneLine : oneLine.substring(0, max - 3) + "...";
    }
}

package ui.gui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.GridLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.UIManager;

import analytics.ClassAnalytics;
import analytics.Statistics;
import grading.GradeStatus;
import grading.MarkMath;

/** Class-wide dashboard: headline numbers, score distribution, key findings, section comparison. */
final class OverviewPanel extends JPanel {

    private static final long serialVersionUID = 1L;

    private final JLabel[] values = new JLabel[8];
    private final JLabel[] notes = new JLabel[8];
    private final HistogramChart chart = new HistogramChart();
    private final JPanel findings = new JPanel();
    private final Ui.RowsModel sectionModel = new Ui.RowsModel(
            List.of("Section", "Students", "Mean %", "Median %", "Std dev %"),
            List.of(String.class, Integer.class, String.class, String.class, String.class));

    OverviewPanel() {
        super(new BorderLayout(12, 12));
        setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));

        String[] titles = {"Students", "Mean", "Median", "Std deviation", "Highest", "Lowest", "Pass rate",
            "Needs review"};
        JPanel cards = new JPanel(new GridLayout(2, 4, 10, 10));
        for (int i = 0; i < titles.length; i++) {
            cards.add(card(titles[i], i));
        }
        add(cards, BorderLayout.NORTH);

        JPanel chartBox = new JPanel(new BorderLayout());
        chartBox.add(Ui.caption("Score distribution with fitted normal curve (hover a bar for counts)"),
                BorderLayout.NORTH);
        chartBox.add(chart, BorderLayout.CENTER);
        add(chartBox, BorderLayout.CENTER);

        JPanel side = new JPanel(new BorderLayout(0, 8));
        findings.setLayout(new BoxLayout(findings, BoxLayout.Y_AXIS));
        JPanel findingsBox = new JPanel(new BorderLayout());
        findingsBox.add(Ui.caption("Key findings"), BorderLayout.NORTH);
        findingsBox.add(findings, BorderLayout.CENTER);
        side.add(findingsBox, BorderLayout.NORTH);

        JTable sections = new JTable(sectionModel);
        sections.setAutoCreateRowSorter(true);
        sections.setFillsViewportHeight(true);
        JPanel sectionBox = new JPanel(new BorderLayout());
        sectionBox.add(Ui.caption("Sections (whole class)"), BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(sections);
        scroll.setPreferredSize(new java.awt.Dimension(320, 140));
        sectionBox.add(scroll, BorderLayout.CENTER);
        side.add(sectionBox, BorderLayout.CENTER);
        side.setPreferredSize(new java.awt.Dimension(340, 300));
        add(side, BorderLayout.EAST);

        show(null);
    }

    private JPanel card(String title, int index) {
        JPanel card = new JPanel(new BorderLayout());
        Color line = UIManager.getColor("Separator.foreground");
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(line == null ? Color.LIGHT_GRAY : line),
                BorderFactory.createEmptyBorder(8, 10, 8, 10)));
        JLabel name = new JLabel(title);
        name.setForeground(Ui.MUTED);
        values[index] = new JLabel("-");
        values[index].setFont(Ui.bold(values[index].getFont(), 20f));
        notes[index] = new JLabel(" ");
        notes[index].setForeground(Ui.MUTED);
        card.add(name, BorderLayout.NORTH);
        card.add(values[index], BorderLayout.CENTER);
        card.add(notes[index], BorderLayout.SOUTH);
        return card;
    }

    void show(ClassAnalytics a) {
        findings.removeAll();
        if (a == null || a.size() == 0) {
            for (int i = 0; i < values.length; i++) {
                values[i].setText("-");
                notes[i].setText(" ");
            }
            chart.setData(null, null);
            sectionModel.setRows(List.of());
            findings.add(new JLabel(a == null ? "Grade submissions or open a saved run to see results."
                    : "No students in this section."));
            findings.revalidate();
            return;
        }
        Statistics t = a.totals();
        Statistics p = a.percents();
        String max = MarkMath.format(a.maxTotal());

        set(0, String.valueOf(a.size()), a.section().map(s -> "section " + s).orElse("all sections"), null);
        set(1, MarkMath.format(t.mean()), String.format("%.1f%% of %s", p.mean(), max), null);
        set(2, MarkMath.format(t.median()), String.format("%.1f%%  (Q1 %s, Q3 %s)", p.median(),
                MarkMath.format(t.q1()), MarkMath.format(t.q3())), null);
        set(3, Ui.dp(t.stdDev()), String.format("skewness %.2f", t.skewness()), null);
        set(4, MarkMath.format(t.max()), String.format("%.1f%%", p.max()), null);
        set(5, MarkMath.format(t.min()), String.format("%.1f%%", p.min()), null);
        set(6, Ui.pct(a.passRate()), "at or above " + MarkMath.format(a.settings().passPercent()) + "%",
                Ui.forFraction(a.passRate()));
        int review = a.needingReview().size();
        set(7, String.valueOf(review), "see the Students tab", review > 0 ? Ui.WARN : Ui.GOOD);

        chart.setData(a.histogram(), p);

        for (String line : findingsFor(a)) {
            // A fixed body width makes the HTML label wrap instead of overlapping the next line.
            JLabel label = new JLabel("<html><body style='width: 250px'>" + line + "</body></html>");
            label.setBorder(BorderFactory.createEmptyBorder(2, 2, 4, 2));
            findings.add(label);
        }
        findings.revalidate();
        findings.repaint();

        List<Object[]> rows = new ArrayList<>();
        a.sections().forEach((name, s) -> rows.add(new Object[] {name, s.count(),
            String.format("%.1f", s.mean()), String.format("%.1f", s.median()), String.format("%.1f", s.stdDev())}));
        sectionModel.setRows(rows);
    }

    private void set(int index, String value, String note, Color colour) {
        values[index].setText(value);
        values[index].setForeground(colour == null ? UIManager.getColor("Label.foreground") : colour);
        notes[index].setText(note);
    }

    private static List<String> findingsFor(ClassAnalytics a) {
        List<String> lines = new ArrayList<>();
        a.hardestQuestion().ifPresent(q -> lines.add("Hardest question: <b>" + q.name() + "</b> (class averaged "
                + Ui.pct(q.facility()) + ")"));
        a.easiestQuestion().ifPresent(q -> lines.add("Easiest question: <b>" + q.name() + "</b> ("
                + Ui.pct(q.facility()) + ")"));
        a.hardestTestCases(1).forEach(tc -> lines.add("Hardest test: <b>" + tc.label() + "</b>, " + tc.passed()
                + " of " + tc.attempts() + " passed"));

        double skew = a.totals().skewness();
        if (!Double.isNaN(skew) && Math.abs(skew) >= 0.5) {
            lines.add(skew < 0 ? "Scores bunch at the top; a few low scores pull the mean down."
                    : "Scores bunch at the bottom; a few high scores pull the mean up.");
        }
        List<String> problems = new ArrayList<>();
        for (Map.Entry<GradeStatus, Integer> e : a.statusTotals().entrySet()) {
            if (e.getKey().isProblem() && e.getValue() > 0) {
                problems.add(e.getValue() + " " + e.getKey().label().toLowerCase());
            }
        }
        if (!problems.isEmpty()) {
            lines.add("Sub-questions not graded normally: " + String.join(", ", problems) + ".");
        }
        int atRisk = a.atRisk().size();
        if (atRisk > 0) {
            lines.add("<b>" + atRisk + "</b> student(s) below " + MarkMath.format(a.settings().passPercent()) + "%.");
        }
        if (!a.outliers().isEmpty()) {
            lines.add("Outliers (more than 2 SD from the mean): "
                    + a.outliers().stream().map(s -> s.student().username()).toList());
        }
        return lines;
    }
}

package ui.gui;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.util.ArrayList;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;

import analytics.ClassAnalytics;
import analytics.ItemAnalytics;
import analytics.TestCaseStat;
import grading.GradeStatus;

/** Per-question analytics: difficulty and discrimination table, facility chart, and test-case pass rates. */
final class QuestionsPanel extends JPanel {

    private static final long serialVersionUID = 1L;

    private final Ui.RowsModel itemModel = new Ui.RowsModel(
            List.of("Item", "Max", "Mean", "Median", "Std dev", "Facility", "Difficulty", "Discrimination",
                "Full marks", "Zero", "Compile err", "Timeout", "Crash", "Missing"),
            List.of(String.class, Double.class, String.class, String.class, String.class, String.class,
                String.class, String.class, String.class, String.class, Integer.class, Integer.class,
                Integer.class, Integer.class));
    private final JTable itemTable = new JTable(itemModel);
    private final BarChart facilityChart = new BarChart("Facility by sub-question (share of marks the class earned)");
    private final Ui.RowsModel testModel = new Ui.RowsModel(
            List.of("Test", "Passed", "Reached", "Pass rate", "Call"),
            List.of(String.class, Integer.class, Integer.class, String.class, String.class));
    private final JTable testTable = new JTable(testModel);
    private final javax.swing.JLabel testCaption = Ui.caption("Hardest test cases");

    private transient List<ItemAnalytics> items = List.of();
    private transient ClassAnalytics analytics;
    private transient List<TestCaseStat> shownTests = List.of();

    QuestionsPanel() {
        super(new BorderLayout(8, 8));
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        itemTable.setFillsViewportHeight(true);
        itemTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        itemTable.setDefaultRenderer(Double.class, new Ui.NumberRenderer(null));
        itemTable.setDefaultRenderer(String.class, new Ui.ColourRenderer(row -> null));
        itemTable.getColumnModel().getColumn(5).setCellRenderer(new Ui.ColourRenderer(
                row -> row < items.size() ? Ui.forFraction(items.get(row).facility()) : null));
        itemTable.getColumnModel().getColumn(6).setCellRenderer(new Ui.ColourRenderer(
                row -> row < items.size() ? Ui.forFraction(items.get(row).facility()) : null));
        itemTable.getColumnModel().getColumn(0).setPreferredWidth(70);
        itemTable.getColumnModel().getColumn(7).setPreferredWidth(110);
        itemTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                showTestsForSelection();
            }
        });
        itemTable.setToolTipText("Facility = mean / max (higher is easier). "
                + "Discrimination = top 27% facility minus bottom 27% facility.");

        testTable.setFillsViewportHeight(true);
        testTable.setAutoCreateRowSorter(true);
        testTable.setDefaultRenderer(String.class, new Ui.ColourRenderer(row ->
                row < shownTests.size() ? Ui.forFraction(shownTests.get(row).passRate()) : null));
        testTable.getColumnModel().getColumn(4).setPreferredWidth(320);

        JScrollPane itemScroll = new JScrollPane(itemTable);
        itemScroll.setPreferredSize(new Dimension(700, 200));
        JPanel itemsBox = new JPanel(new BorderLayout());
        itemsBox.add(Ui.caption("Questions and sub-questions - select one to see its test cases"), BorderLayout.NORTH);
        itemsBox.add(itemScroll, BorderLayout.CENTER);

        JPanel testsBox = new JPanel(new BorderLayout());
        testsBox.add(testCaption, BorderLayout.NORTH);
        testsBox.add(new JScrollPane(testTable), BorderLayout.CENTER);

        JSplitPane bottom = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, new JScrollPane(facilityChart), testsBox);
        bottom.setResizeWeight(0.4);
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, itemsBox, bottom);
        split.setResizeWeight(0.45);
        add(split, BorderLayout.CENTER);
    }

    void show(ClassAnalytics a) {
        analytics = a;
        items = new ArrayList<>();
        List<Object[]> rows = new ArrayList<>();
        List<BarChart.Bar> bars = new ArrayList<>();
        if (a != null && a.size() > 0) {
            for (ItemAnalytics q : a.questions()) {
                items.add(q);
                for (ItemAnalytics p : a.parts()) {
                    if (p.question().equals(q.name()) && !p.name().equals(q.name())) {
                        items.add(p);
                    }
                }
            }
            for (ItemAnalytics item : items) {
                boolean sub = item.isPart() && !item.name().equals(item.question());
                rows.add(new Object[] {(sub ? "    " : "") + item.name(), item.maxMarks(), Ui.dp(item.stats().mean()),
                    Ui.dp(item.stats().median()), Ui.dp(item.stats().stdDev()), Ui.pct(item.facility()),
                    item.difficulty(), Double.isNaN(item.discrimination()) ? "-"
                        : String.format("%.2f (%s)", item.discrimination(), item.discriminationQuality()),
                    Ui.pct(item.fullMarksRate()), Ui.pct(item.zeroRate()),
                    item.count(GradeStatus.COMPILE_ERROR), item.count(GradeStatus.TIMEOUT),
                    item.count(GradeStatus.RUNTIME_ERROR), item.count(GradeStatus.MISSING)});
            }
            for (ItemAnalytics p : a.parts()) {
                bars.add(new BarChart.Bar(p.name(), p.facility(), Ui.pct(p.facility()) + "  " + p.difficulty()));
            }
        }
        itemModel.setRows(rows);
        facilityChart.setBars(bars);
        showTestsForSelection();
    }

    private void showTestsForSelection() {
        int row = itemTable.getSelectedRow();
        if (analytics == null) {
            setTests(List.of(), "Hardest test cases");
            return;
        }
        if (row < 0 || row >= items.size()) {
            setTests(analytics.hardestTestCases(10), "Hardest test cases across all questions");
            return;
        }
        ItemAnalytics item = items.get(row);
        List<TestCaseStat> tests = analytics.parts().stream()
                .filter(p -> item.isPart() ? p.name().equals(item.name()) : p.question().equals(item.name()))
                .flatMap(p -> p.testCases().stream())
                .toList();
        setTests(tests, "Test cases in " + item.name());
    }

    private void setTests(List<TestCaseStat> tests, String caption) {
        shownTests = tests;
        testCaption.setText(caption);
        List<Object[]> rows = new ArrayList<>();
        for (TestCaseStat t : tests) {
            rows.add(new Object[] {t.label(), t.passed(), t.attempts(), Ui.pct(t.passRate()), t.description()});
        }
        testModel.setRows(rows);
    }
}

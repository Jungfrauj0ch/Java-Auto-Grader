package ui.gui;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.RowFilter;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.TableCellRenderer;
import javax.swing.table.TableColumn;
import javax.swing.table.TableColumnModel;
import javax.swing.table.TableRowSorter;

import analytics.ClassAnalytics;
import analytics.StudentStanding;
import grading.GradingRun;
import grading.MarkMath;
import grading.PartResult;
import grading.StudentResult;
import grading.TestCaseResult;

/**
 * Per-student results: a sortable, searchable class list with a drill-down to every test case.
 * Test descriptions, values and remarks come from student code, so every cell renders as plain text.
 */
final class StudentsPanel extends JPanel {

    private static final long serialVersionUID = 1L;
    private static final String HTML_DISABLE = "html.disable";
    /** Model indexes of the answer-revealing test columns. */
    private static final int EXPECTED_COLUMN = 3;
    private static final int ACTUAL_COLUMN = 4;

    private Ui.RowsModel studentModel = new Ui.RowsModel(List.of(), List.of());
    private final JTable studentTable = new JTable();
    private final JTextField search = new JTextField(18);
    private final JLabel heading = new JLabel(" ");
    private final JTextArea flags = new JTextArea(3, 40);
    private final Ui.RowsModel partModel = new Ui.RowsModel(
            List.of("Part", "Marks", "Max", "Status", "Tests passed", "Remark"),
            List.of(String.class, Double.class, Double.class, String.class, String.class, String.class));
    private final JTable partTable = new JTable(partModel);
    private final Ui.RowsModel testModel = new Ui.RowsModel(
            List.of("Test", "Outcome", "Call", "Expected", "Actual", "Note"),
            List.of(Integer.class, String.class, String.class, String.class, String.class, String.class));
    private final JTable testTable = new JTable(testModel);
    private final transient List<TableColumn> detailColumns = new ArrayList<>();
    private final JButton rawButton = new JButton("Show tester output...");

    private transient GradingRun run;
    private transient ClassAnalytics classAnalytics;
    private transient List<StudentResult> rows = List.of();
    private transient StudentResult selected;
    private transient List<PartResult> selectedParts = List.of();
    private String sectionFilter;
    private boolean rawOutputAllowed = true;

    StudentsPanel() {
        super(new BorderLayout(8, 8));
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        top.add(new JLabel("Find student:"));
        top.add(search);
        top.add(Ui.caption("Click a column to sort; select a student for the full breakdown."));
        search.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                applyFilter();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                applyFilter();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                applyFilter();
            }
        });
        add(top, BorderLayout.NORTH);

        studentTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        studentTable.setFillsViewportHeight(true);
        studentTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                int view = studentTable.getSelectedRow();
                showStudent(view < 0 ? null : rows.get(studentTable.convertRowIndexToModel(view)));
            }
        });

        partTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        partTable.setFillsViewportHeight(true);
        partTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                showTests();
            }
        });
        partTable.setDefaultRenderer(String.class, new Ui.ColourRenderer(row ->
                row < selectedParts.size() ? Ui.forStatus(selectedParts.get(row).status()) : null));
        partTable.setDefaultRenderer(Double.class, new Ui.NumberRenderer(null));
        testTable.setFillsViewportHeight(true);
        testTable.setDefaultRenderer(String.class, new Ui.ColourRenderer(row -> {
            int part = partTable.getSelectedRow();
            if (part < 0 || part >= selectedParts.size()) {
                return null;
            }
            List<TestCaseResult> cases = selectedParts.get(part).testCases();
            return row < cases.size() ? Ui.forOutcome(cases.get(row).outcome()) : null;
        }));
        plainText(studentTable);
        plainText(partTable);
        plainText(testTable);

        rawButton.setEnabled(false);
        rawButton.addActionListener(e -> showRawOutput());

        heading.setFont(Ui.bold(heading.getFont(), 14f));
        heading.putClientProperty(HTML_DISABLE, Boolean.TRUE);
        flags.setEditable(false);
        flags.setLineWrap(true);
        flags.setWrapStyleWord(true);
        flags.setForeground(Ui.WARN);
        flags.setBackground(getBackground());

        JPanel detailTop = new JPanel(new BorderLayout(6, 6));
        JPanel headingRow = new JPanel(new BorderLayout());
        headingRow.add(heading, BorderLayout.CENTER);
        headingRow.add(rawButton, BorderLayout.EAST);
        detailTop.add(headingRow, BorderLayout.NORTH);
        detailTop.add(flags, BorderLayout.CENTER);

        JSplitPane partsAndTests = new JSplitPane(JSplitPane.VERTICAL_SPLIT,
                new JScrollPane(partTable), new JScrollPane(testTable));
        partsAndTests.setResizeWeight(0.4);

        JPanel detail = new JPanel(new BorderLayout(6, 6));
        detail.add(detailTop, BorderLayout.NORTH);
        detail.add(partsAndTests, BorderLayout.CENTER);

        JScrollPane listScroll = new JScrollPane(studentTable);
        listScroll.setPreferredSize(new Dimension(600, 220));
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, listScroll, detail);
        split.setResizeWeight(0.45);
        add(split, BorderLayout.CENTER);
        showStudent(null);
    }

    void setRun(GradingRun newRun, ClassAnalytics analytics, String section) {
        this.run = newRun;
        this.classAnalytics = analytics;
        this.sectionFilter = section;
        rebuildTable();
    }

    /**
     * Whether expected/actual values and the raw tester output may be shown. They reveal the
     * answer key, so without permission the columns are removed and the values never reach the
     * table model.
     */
    void setRawOutputAllowed(boolean allowed) {
        if (allowed == rawOutputAllowed) {
            return;
        }
        rawOutputAllowed = allowed;
        if (allowed) {
            for (TableColumn column : detailColumns) {
                testTable.addColumn(column);
                int last = testTable.getColumnCount() - 1;
                testTable.moveColumn(last, Math.min(column.getModelIndex(), last));
            }
            detailColumns.clear();
        } else {
            TableColumnModel columns = testTable.getColumnModel();
            for (int i = columns.getColumnCount() - 1; i >= 0; i--) {
                TableColumn column = columns.getColumn(i);
                if (column.getModelIndex() == EXPECTED_COLUMN || column.getModelIndex() == ACTUAL_COLUMN) {
                    detailColumns.add(column);
                    testTable.removeColumn(column);
                }
            }
            detailColumns.sort(Comparator.comparingInt(TableColumn::getModelIndex));
        }
        rawButton.setVisible(allowed);
        showTests();
    }

    private void rebuildTable() {
        List<String> columns = new ArrayList<>(List.of("Student", "Section"));
        List<Class<?>> types = new ArrayList<>(List.of(String.class, String.class));
        List<String> questions = run == null ? List.of() : run.questions();
        for (String q : questions) {
            columns.add(q);
            types.add(Double.class);
        }
        columns.addAll(List.of("Penalty", "Total", "%", "Rank", "Status"));
        types.addAll(List.of(Double.class, Double.class, Double.class, Integer.class, String.class));

        rows = run == null ? List.of() : run.students().stream()
                .filter(s -> sectionFilter == null || s.section().equalsIgnoreCase(sectionFilter))
                .toList();
        List<Object[]> data = new ArrayList<>();
        for (StudentResult s : rows) {
            List<Object> row = new ArrayList<>(List.of(s.username(), s.section()));
            questions.forEach(q -> row.add(s.question(q).map(r -> r.awarded()).orElse(0.0)));
            row.add(s.penalty());
            row.add(s.total());
            row.add(MarkMath.round(s.percent()));
            row.add(standing(s).map(StudentStanding::rank).orElse(0));
            row.add(s.needsReview() ? "Review (" + s.flags().size() + ")" : "OK");
            data.add(row.toArray());
        }
        studentModel = new Ui.RowsModel(columns, types);
        studentModel.setRows(data);
        studentTable.setModel(studentModel);
        TableRowSorter<Ui.RowsModel> sorter = new TableRowSorter<>(studentModel);
        studentTable.setRowSorter(sorter);

        int firstQuestion = 2;
        for (int i = 0; i < questions.size(); i++) {
            String q = questions.get(i);
            studentTable.getColumnModel().getColumn(firstQuestion + i).setCellRenderer(new Ui.NumberRenderer(v -> {
                double max = run.students().isEmpty() ? 0
                        : run.students().get(0).question(q).map(r -> r.maxMarks()).orElse(0.0);
                return v instanceof Double d && max > 0 ? Ui.forFraction(d / max) : null;
            }));
        }
        int pctColumn = firstQuestion + questions.size() + 2;
        studentTable.getColumnModel().getColumn(pctColumn).setCellRenderer(
                new Ui.NumberRenderer(v -> v instanceof Double d ? Ui.forFraction(d / 100.0) : null));
        studentTable.getColumnModel().getColumn(firstQuestion + questions.size()).setCellRenderer(
                new Ui.NumberRenderer(v -> v instanceof Double d && d > 0 ? Ui.BAD : null));
        studentTable.getColumnModel().getColumn(firstQuestion + questions.size() + 1)
                .setCellRenderer(new Ui.NumberRenderer(null));
        studentTable.getColumnModel().getColumn(columns.size() - 1).setCellRenderer(new Ui.ColourRenderer(
                row -> row < rows.size() && rows.get(row).needsReview() ? Ui.WARN : Ui.GOOD));
        studentTable.getColumnModel().getColumn(0).setPreferredWidth(200);
        applyFilter();
        showStudent(null);
    }

    private Optional<StudentStanding> standing(StudentResult s) {
        return classAnalytics == null ? Optional.empty() : classAnalytics.standings().stream()
                .filter(st -> st.student().username().equals(s.username())).findFirst();
    }

    @SuppressWarnings("unchecked")
    private void applyFilter() {
        if (!(studentTable.getRowSorter() instanceof TableRowSorter<?> sorter)) {
            return;
        }
        String text = search.getText().trim();
        ((TableRowSorter<Ui.RowsModel>) sorter).setRowFilter(text.isEmpty() ? null
                : RowFilter.regexFilter("(?i)" + Pattern.quote(text), 0));
    }

    private void showStudent(StudentResult student) {
        selected = student;
        selectedParts = student == null ? List.of() : student.parts();
        rawButton.setEnabled(false);
        if (student == null) {
            heading.setText(rows.isEmpty() ? "No students to show." : "Select a student above.");
            flags.setText("");
            partModel.setRows(List.of());
            testModel.setRows(List.of());
            return;
        }
        String rank = standing(student).map(st -> String.format("   rank %d of %d, percentile %.0f",
                st.rank(), classAnalytics.size(), st.percentileRank())).orElse("");
        heading.setText(String.format("%s  (%s)   %s / %s  (%.1f%%)%s", student.username(), student.section(),
                MarkMath.format(student.total()), MarkMath.format(student.maxTotal()), student.percent(), rank));

        List<String> notes = new ArrayList<>();
        student.penaltyReasons().forEach(r -> notes.add("Penalty " + r));
        student.flags().forEach(f -> notes.add("Review: " + f));
        flags.setText(String.join("\n", notes));

        List<Object[]> data = new ArrayList<>();
        for (PartResult p : selectedParts) {
            data.add(new Object[] {p.part(), p.awarded(), p.maxMarks(), p.status().label(),
                p.passedTests() + " / " + p.totalTests(), p.remarks().isEmpty() ? "" : String.join("; ", p.remarks())});
        }
        partModel.setRows(data);
        if (!data.isEmpty()) {
            partTable.setRowSelectionInterval(0, 0);
        }
    }

    private void showTests() {
        int row = partTable.getSelectedRow();
        if (selected == null || row < 0 || row >= selectedParts.size()) {
            testModel.setRows(List.of());
            rawButton.setEnabled(false);
            return;
        }
        PartResult part = selectedParts.get(row);
        List<Object[]> data = new ArrayList<>();
        for (TestCaseResult t : part.testCases()) {
            data.add(new Object[] {t.number(), t.outcome().label(), t.description(),
                rawOutputAllowed ? t.expected() : "", rawOutputAllowed ? t.actual() : "", t.detail()});
        }
        testModel.setRows(data);
        rawButton.setEnabled(rawOutputAllowed && !part.rawOutput().isEmpty());
    }

    private void showRawOutput() {
        int row = partTable.getSelectedRow();
        if (!rawOutputAllowed || selected == null || row < 0 || row >= selectedParts.size()) {
            return;
        }
        PartResult part = selectedParts.get(row);
        JTextArea text = new JTextArea(part.rawOutput(), 30, 90);
        text.setEditable(false);
        text.setFont(Ui.monospace());
        text.setCaretPosition(0);
        JOptionPane pane = new JOptionPane(new JScrollPane(text), JOptionPane.PLAIN_MESSAGE);
        JDialog dialog = pane.createDialog(SwingUtilities.getWindowAncestor(this),
                selected.username() + " - " + part.testerName() + " output");
        dialog.setResizable(true);
        dialog.setVisible(true);
    }

    /**
     * Stops the table's label renderers from interpreting text that starts with {@code <html>}:
     * student code controls these strings, and Swing HTML can load remote images.
     */
    private static void plainText(JTable table) {
        for (Class<?> type : List.of(Object.class, String.class)) {
            TableCellRenderer renderer = table.getDefaultRenderer(type);
            if (renderer instanceof JComponent component) {
                component.putClientProperty(HTML_DISABLE, Boolean.TRUE);
            }
        }
    }
}

package ui.gui;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.nio.file.Path;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;
import javax.swing.WindowConstants;
import report.diagnostics.DiagnosticEntry;
import report.diagnostics.RunDiagnostics;

/** AI-assisted with Codex: display captured diagnostics and evidence without grading, exporting or editing. */
final class DiagnosticsDialog extends JDialog {
    private static final long serialVersionUID = 1L;
    private final DiagnosticsViewModel view;
    private final JComboBox<Choice> student = new JComboBox<>();
    private final JComboBox<Choice> stage = new JComboBox<>();
    private final JComboBox<DiagnosticsViewModel.Resolution> resolution =
            new JComboBox<>(DiagnosticsViewModel.Resolution.values());
    private final Ui.RowsModel tableModel = new Ui.RowsModel(
            List.of("Record", "Severity", "Stage", "Code", "Student", "Part", "Resolution"),
            List.of(Integer.class, String.class, String.class, String.class, String.class, String.class, String.class));
    private final JTable table = new JTable(tableModel);
    private final JTextArea detail = new JTextArea();
    private final JLabel count = new JLabel();
    private List<DiagnosticsViewModel.Row> rows = List.of();

    static void open(Window owner, RunDiagnostics report, Path folder, String context) {
        new DiagnosticsDialog(owner, new DiagnosticsViewModel(report, folder, context)).setVisible(true);
    }

    private DiagnosticsDialog(Window owner, DiagnosticsViewModel view) {
        super(owner, "Saved diagnostics", ModalityType.APPLICATION_MODAL);
        this.view = view;
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        setLayout(new BorderLayout(8, 8));
        JTextArea context = textArea(view.context());
        JScrollPane contextScroll = new JScrollPane(context);
        contextScroll.setPreferredSize(new Dimension(1000, 185));
        JPanel north = new JPanel(new BorderLayout(4, 4));
        north.setBorder(BorderFactory.createEmptyBorder(8, 8, 0, 8));
        north.add(contextScroll, BorderLayout.CENTER);
        JPanel filters = new JPanel(new FlowLayout(FlowLayout.LEFT));
        student.addItem(new Choice(null, "All students / batch records"));
        view.students().forEach(name -> student.addItem(new Choice(name, name)));
        stage.addItem(new Choice(null, "All stages"));
        view.stages().forEach(name -> stage.addItem(new Choice(name, name)));
        filters.add(new JLabel("Student:"));
        filters.add(student);
        filters.add(new JLabel("Stage:"));
        filters.add(stage);
        filters.add(new JLabel("Resolution:"));
        filters.add(resolution);
        north.add(filters, BorderLayout.SOUTH);
        add(north, BorderLayout.NORTH);

        table.setAutoCreateRowSorter(true);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setFillsViewportHeight(true);
        detail.setEditable(false);
        detail.setFont(Ui.monospace());
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(table), new JScrollPane(detail));
        split.setResizeWeight(0.45);
        split.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 8));
        add(split, BorderLayout.CENTER);
        JPanel south = new JPanel(new BorderLayout(8, 0));
        south.setBorder(BorderFactory.createEmptyBorder(0, 12, 8, 8));
        south.add(count, BorderLayout.CENTER);
        JButton close = new JButton("Close");
        close.addActionListener(event -> dispose());
        south.add(close, BorderLayout.EAST);
        add(south, BorderLayout.SOUTH);
        getRootPane().setDefaultButton(close);

        student.addActionListener(event -> refresh());
        stage.addActionListener(event -> refresh());
        resolution.addActionListener(event -> refresh());
        table.getSelectionModel().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) { showSelection(); }
        });
        refresh();
        setMinimumSize(new Dimension(1050, 700));
        setSize(1200, 820);
        setLocationRelativeTo(owner);
    }

    private void refresh() {
        rows = view.rows(((Choice) student.getSelectedItem()).value(), ((Choice) stage.getSelectedItem()).value(),
                (DiagnosticsViewModel.Resolution) resolution.getSelectedItem());
        tableModel.setRows(rows.stream().map(row -> {
            DiagnosticEntry entry = row.entry();
            return new Object[]{row.number(), entry.severity().name(), entry.stage(), entry.code(),
                    entry.student().isEmpty() ? "(batch / run)" : entry.student(), entry.part(),
                    DiagnosticsViewModel.resolution(entry)};
        }).toList());
        count.setText(rows.size() + " matching record(s). Select a row to inspect its metadata and original evidence.");
        if (rows.isEmpty()) {
            detail.setText("No diagnostic records match these filters. Missing records do not establish that a student was issue-free.");
            detail.setCaretPosition(0);
        } else {
            table.setRowSelectionInterval(0, 0);
            showSelection();
        }
    }

    private void showSelection() {
        int selected = table.getSelectedRow();
        if (selected >= 0 && selected < table.getRowCount()) {
            int modelRow = table.convertRowIndexToModel(selected);
            if (modelRow < rows.size()) {
                detail.setText(view.details(rows.get(modelRow)));
                detail.setCaretPosition(0);
            }
        }
    }

    private static JTextArea textArea(String text) {
        JTextArea area = new JTextArea(text);
        area.setEditable(false);
        area.setFont(Ui.monospace());
        area.setCaretPosition(0);
        return area;
    }

    private record Choice(String value, String label) {
        @Override public String toString() { return label; }
    }
}

package ui.gui;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Frame;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingWorker;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;

import config.AppConfig;
import grading.GradingRun;
import pipeline.GraderSettings;
import report.scoresheet.ExportPreview;
import report.scoresheet.ScoresheetExporter;
import report.scoresheet.ScoresheetTemplate;

/**
 * Previews and exports a course template from a captured, complete grading run.
 * AI-assisted with Codex: background preview/write flow and review controls.
 */
final class ScoresheetExportDialog extends JDialog {

    private static final long serialVersionUID = 1L;

    private final transient GradingRun run;
    private final transient Path storedRunFolder;
    private final transient Path extraResultsRoot;
    private final transient Consumer<Path> onSaved;
    private final transient ScoresheetExporter exporter = new ScoresheetExporter();
    private final JTextField templateField = new JTextField(45);
    private final JButton browseButton = new JButton("Browse...");
    private final JButton previewButton = new JButton("Preview");
    private final JButton saveButton = new JButton("Save as...");
    private final JButton closeButton = new JButton("Close");
    private final JLabel summary = new JLabel("Loading export settings...");
    private final JTextArea messages = new JTextArea();
    private final Ui.RowsModel changes = new Ui.RowsModel(
            List.of("Template row", "Username", "Existing mark", "Exported mark"),
            List.of(Integer.class, String.class, String.class, String.class));
    private transient ExportPreview preview;
    private transient List<Path> protectedDirectories = List.of();
    private boolean configReady;
    private boolean busy;

    static void open(Frame owner, GradingRun run, Path storedRunFolder, Path configPath,
            Consumer<Path> onSaved) {
        open(owner, run, storedRunFolder, configPath, null, onSaved);
    }

    // AI-assisted with Codex: retain the actual results root when GUI launch options override the config.
    static void open(Frame owner, GradingRun run, Path storedRunFolder, Path configPath, Path extraResultsRoot,
            Consumer<Path> onSaved) {
        ScoresheetExportDialog dialog = new ScoresheetExportDialog(owner, run, storedRunFolder, extraResultsRoot, onSaved);
        dialog.loadSettings(configPath);
        dialog.setVisible(true);
    }

    private ScoresheetExportDialog(Frame owner, GradingRun run, Path storedRunFolder, Path extraResultsRoot,
            Consumer<Path> onSaved) {
        super(owner, "Export course scoresheet", true);
        this.run = run;
        this.storedRunFolder = storedRunFolder;
        this.extraResultsRoot = extraResultsRoot;
        this.onSaved = onSaved;
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setMinimumSize(new Dimension(800, 520));

        JPanel content = new JPanel(new BorderLayout(8, 10));
        content.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        JPanel north = new JPanel(new BorderLayout(6, 8));
        JLabel scope = new JLabel("Whole run " + run.runId() + ": " + run.students().size()
                + " student(s). The main window's section filter does not apply.");
        north.add(scope, BorderLayout.NORTH);
        JPanel template = new JPanel(new BorderLayout(8, 0));
        JLabel templateLabel = new JLabel("Course CSV template:");
        templateLabel.setLabelFor(templateField);
        template.add(templateLabel, BorderLayout.WEST);
        template.add(templateField, BorderLayout.CENTER);
        JPanel templateActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        templateActions.add(browseButton);
        templateActions.add(previewButton);
        template.add(templateActions, BorderLayout.EAST);
        north.add(template, BorderLayout.CENTER);
        north.add(summary, BorderLayout.SOUTH);
        content.add(north, BorderLayout.NORTH);

        JTable changeTable = new JTable(changes);
        changeTable.setFillsViewportHeight(true);
        changeTable.setAutoCreateRowSorter(true);
        JScrollPane changeScroll = new JScrollPane(changeTable);
        changeScroll.setBorder(BorderFactory.createTitledBorder("Proposed row changes"));
        messages.setEditable(false);
        messages.setLineWrap(true);
        messages.setWrapStyleWord(true);
        JScrollPane messageScroll = new JScrollPane(messages);
        messageScroll.setBorder(BorderFactory.createTitledBorder("Warnings and conflicts"));
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, changeScroll, messageScroll);
        split.setResizeWeight(0.65);
        content.add(split, BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        actions.add(saveButton);
        actions.add(closeButton);
        content.add(actions, BorderLayout.SOUTH);
        setContentPane(content);

        browseButton.addActionListener(e -> chooseTemplate());
        previewButton.addActionListener(e -> buildPreview());
        saveButton.addActionListener(e -> chooseDestination());
        closeButton.addActionListener(e -> dispose());
        templateField.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) { invalidatePreview(); }

            @Override
            public void removeUpdate(DocumentEvent e) { invalidatePreview(); }

            @Override
            public void changedUpdate(DocumentEvent e) { invalidatePreview(); }
        });
        getRootPane().setDefaultButton(previewButton);
        setSize(980, 650);
        setLocationRelativeTo(owner);
        setBusy(true, false);
    }

    private void loadSettings(Path configPath) {
        new SwingWorker<Settings, Void>() {
            @Override
            protected Settings doInBackground() throws Exception {
                AppConfig config = AppConfig.load(configPath);
                List<Path> protectedPaths = new ArrayList<>();
                protectedPaths.add(GraderSettings.from(config).resultsDir());
                if (extraResultsRoot != null) {
                    protectedPaths.add(extraResultsRoot);
                }
                if (storedRunFolder != null) {
                    protectedPaths.add(storedRunFolder);
                }
                return new Settings(config.optional("scoresheet.template", ""), List.copyOf(protectedPaths));
            }

            @Override
            protected void done() {
                if (!isDisplayable()) {
                    return;
                }
                try {
                    Settings settings = get();
                    protectedDirectories = settings.protectedDirectories();
                    templateField.setText(settings.template());
                    configReady = true;
                    summary.setText("Choose the course template, then preview the changes before saving.");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    showFailure("Loading export settings was interrupted.");
                } catch (ExecutionException e) {
                    showFailure("Cannot load export settings: " + message(e.getCause()));
                } finally {
                    setBusy(false, false);
                }
            }
        }.execute();
    }

    private record Settings(String template, List<Path> protectedDirectories) {
    }

    private void chooseTemplate() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Choose the course scoresheet CSV template");
        chooser.setFileFilter(new FileNameExtensionFilter("CSV files", "csv"));
        String selected = templateField.getText().trim();
        if (!selected.isEmpty()) {
            chooser.setSelectedFile(new File(selected));
        }
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            templateField.setText(chooser.getSelectedFile().getAbsolutePath());
        }
    }

    private void invalidatePreview() {
        preview = null;
        changes.setRows(List.of());
        messages.setText("");
        saveButton.setEnabled(false);
        if (configReady && !busy) {
            summary.setText("Template changed. Preview it before saving.");
        }
    }

    private void buildPreview() {
        String selected = templateField.getText().trim();
        if (selected.isEmpty()) {
            showFailure("Choose a course scoresheet CSV template first.");
            return;
        }
        final Path template;
        try {
            template = Path.of(selected);
        } catch (RuntimeException e) {
            showFailure("Invalid template path: " + message(e));
            return;
        }
        invalidatePreview();
        summary.setText("Reading template and preparing preview...");
        setBusy(true, false);
        new SwingWorker<ExportPreview, Void>() {
            @Override
            protected ExportPreview doInBackground() throws Exception {
                return exporter.preview(run, ScoresheetTemplate.load(template));
            }

            @Override
            protected void done() {
                if (!isDisplayable()) {
                    return;
                }
                try {
                    preview = get();
                    showPreview(preview);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    showFailure("Preparing the preview was interrupted.");
                } catch (ExecutionException e) {
                    showFailure("Cannot preview the template: " + message(e.getCause()));
                } finally {
                    setBusy(false, false);
                }
            }
        }.execute();
    }

    private void showPreview(ExportPreview result) {
        List<Object[]> rows = new ArrayList<>();
        for (ExportPreview.Change change : result.changes()) {
            rows.add(new Object[] {change.rowNumber(), change.username(),
                    change.before(), change.after()});
        }
        changes.setRows(rows);
        summary.setText("Template rows: " + result.rowCount() + " | Matched: " + result.matchedCount()
                + " | Changes: " + result.changes().size() + " | Warnings: " + result.warnings().size()
                + " | Conflicts: " + result.conflicts().size());
        StringBuilder text = new StringBuilder();
        if (!result.conflicts().isEmpty()) {
            text.append("EXPORT BLOCKED. Resolve these conflicts and preview again:\n");
            result.conflicts().forEach(conflict -> text.append("- ").append(conflict).append('\n'));
            text.append('\n');
        }
        if (!result.warnings().isEmpty()) {
            text.append("Warnings to review:\n");
            result.warnings().forEach(warning -> text.append("- ").append(warning).append('\n'));
        }
        if (result.matchedCount() == 0) {
            text.append("No students matched. There is nothing to export.\n");
        } else if (result.canExport()) {
            text.append("\nReview the proposed changes, then choose Save as... to select a destination.");
        }
        messages.setText(text.toString());
        messages.setCaretPosition(0);
    }

    private void chooseDestination() {
        ExportPreview capturedPreview = preview;
        if (capturedPreview == null || !capturedPreview.canExport()) {
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Save the previewed course scoresheet");
        chooser.setFileFilter(new FileNameExtensionFilter("CSV files", "csv"));
        chooser.setSelectedFile(new File("course-scoresheet-" + run.runId() + ".csv"));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        Path selected = chooser.getSelectedFile().toPath();
        if (!selected.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".csv")) {
            selected = selected.resolveSibling(selected.getFileName() + ".csv");
        }
        final Path destination = selected;
        // Only authorize replacement of a file whose existence the user has seen.
        // The writer still checks path protections and unexpected file creation.
        boolean replaceExisting = Files.exists(destination);
        if (replaceExisting && JOptionPane.showConfirmDialog(this,
                destination.toAbsolutePath() + " exists. Replace it with the previewed scoresheet?",
                "Replace file", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.YES_OPTION) {
            return;
        }
        summary.setText("Saving the previewed course scoresheet...");
        setBusy(true, true);
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() throws Exception {
                exporter.write(capturedPreview, destination, protectedDirectories, replaceExisting);
                return null;
            }

            @Override
            protected void done() {
                try {
                    get();
                    onSaved.accept(destination);
                    JOptionPane.showMessageDialog(ScoresheetExportDialog.this,
                            "Course scoresheet saved to\n" + destination.toAbsolutePath(),
                            "Export complete", JOptionPane.INFORMATION_MESSAGE);
                    dispose();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    showFailure("Saving the scoresheet was interrupted.");
                } catch (ExecutionException e) {
                    showFailure("Cannot save the scoresheet: " + message(e.getCause()));
                } finally {
                    setBusy(false, false);
                }
            }
        }.execute();
    }

    private void setBusy(boolean busy, boolean writing) {
        this.busy = busy;
        templateField.setEnabled(!busy && configReady);
        browseButton.setEnabled(!busy && configReady);
        previewButton.setEnabled(!busy && configReady);
        saveButton.setEnabled(!busy && preview != null && preview.canExport());
        closeButton.setEnabled(!writing);
        setDefaultCloseOperation(writing ? DO_NOTHING_ON_CLOSE : DISPOSE_ON_CLOSE);
    }

    private void showFailure(String message) {
        summary.setText(message);
        JOptionPane.showMessageDialog(this, message, "Course scoresheet export", JOptionPane.ERROR_MESSAGE);
    }

    private static String message(Throwable error) {
        return error.getMessage() == null ? error.toString() : error.getMessage();
    }
}

package ui.gui;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.KeyEvent;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.TransferHandler;
import javax.swing.UIManager;
import javax.swing.UnsupportedLookAndFeelException;
import javax.swing.filechooser.FileNameExtensionFilter;

import analytics.ClassAnalytics;
import compile.FileChecker;
import config.AppConfig;
import grading.GradingRun;
import grading.MarkMath;
import grading.ResultStore;
import grading.StudentResult;
import pipeline.GraderSettings;
import pipeline.GradingPipeline;
import pipeline.PipelineListener;

/**
 * Swing front end for the grading engine: choose (or drop) submissions and
 * testers, grade with visible progress, then explore the class overview,
 * per-student breakdowns and per-question analytics.
 */
public final class GraderGui extends JFrame {

    private static final long serialVersionUID = 1L;
    private static final String ALL_SECTIONS = "All sections";

    private final JTextField configField = new JTextField(36);
    private final JTextField submissionsField = new JTextField(36);
    private final JTextField testersField = new JTextField(36);
    private final JButton gradeButton = new JButton("Grade submissions");
    private final JButton openButton = new JButton("Open saved run...");
    private final JButton exportButton = new JButton("Export marks CSV...");
    private final JButton courseExportButton = new JButton("Export course scoresheet...");
    private final JButton cancelButton = new JButton("Cancel");
    private final JProgressBar progress = new JProgressBar();
    private final JLabel status = new JLabel(" ");
    private final JLabel runLabel = new JLabel(" ");
    private final JComboBox<String> sectionBox = new JComboBox<>(new String[] {ALL_SECTIONS});
    private final JTabbedPane tabs = new JTabbedPane();
    private final OverviewPanel overview = new OverviewPanel();
    private final StudentsPanel students = new StudentsPanel();
    private final QuestionsPanel questions = new QuestionsPanel();
    private final JTextArea log = new JTextArea();

    private transient GradingRun currentRun;
    private transient Path currentRunFolder;
    private transient SwingWorker<GradingPipeline.Result, Object> worker;
    private final AtomicBoolean cancelRequested = new AtomicBoolean();
    private boolean updatingSections;

    /** Opens the window on the Swing event thread. Safe to call from any thread. */
    public static void launch(Path configPath) {
        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (ReflectiveOperationException | UnsupportedLookAndFeelException ignored) {
                // the default look and feel is fine
            }
            new GraderGui(configPath).setVisible(true);
        });
    }

    public static void main(String[] args) {
        launch(Path.of(args.length > 0 ? args[0] : "app/backend/config/app.properties"));
    }

    private GraderGui(Path configPath) {
        super("Java Auto-Grader - Grading Engine");
        setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        setMinimumSize(new Dimension(980, 680));

        configField.setText(configPath.toString());
        JPanel north = new JPanel(new BorderLayout());
        north.add(inputsPanel(), BorderLayout.CENTER);
        north.add(statusBar(), BorderLayout.SOUTH);

        tabs.addTab("Overview", overview);
        tabs.addTab("Students", students);
        tabs.addTab("Questions", questions);
        log.setEditable(false);
        log.setFont(Ui.monospace());
        tabs.addTab("Log", new JScrollPane(log));
        tabs.setMnemonicAt(0, KeyEvent.VK_1);
        tabs.setMnemonicAt(1, KeyEvent.VK_2);
        tabs.setMnemonicAt(2, KeyEvent.VK_3);
        tabs.setMnemonicAt(3, KeyEvent.VK_4);

        getContentPane().add(north, BorderLayout.NORTH);
        getContentPane().add(tabs, BorderLayout.CENTER);
        installDropTarget(getRootPane());
        installDropTarget(submissionsField);
        installDropTarget(testersField);

        gradeButton.addActionListener(e -> grade());
        openButton.addActionListener(e -> openSavedRun());
        exportButton.addActionListener(e -> exportCsv());
        courseExportButton.addActionListener(e -> exportCourseScoresheet());
        exportButton.setEnabled(false);
        courseExportButton.setEnabled(false);
        cancelButton.addActionListener(e -> {
            cancelRequested.set(true);
            status.setText("Cancelling after the current tester finishes...");
        });
        sectionBox.addActionListener(e -> {
            if (!updatingSections) {
                refreshViews();
            }
        });
        getRootPane().setDefaultButton(gradeButton);

        pack();
        setSize(new Dimension(1180, 800));
        setLocationRelativeTo(null);
        loadDefaults();
    }

    // ------------------------------------------------------------------ layout

    private JPanel inputsPanel() {
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(10, 10, 4, 10));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(3, 4, 3, 4);

        addRow(panel, c, 0, "Submissions:", submissionsField,
                "Folder of student .zip files, or one .zip containing them. You can drag and drop here.",
                () -> browse(submissionsField, true, "Choose the submissions folder or .zip"));
        addRow(panel, c, 1, "Testers:", testersField,
                "Folder or .zip with the *Tester.java files. Leave blank to search for tester.folder from the config.",
                () -> browse(testersField, true, "Choose the tester folder or .zip"));
        addRow(panel, c, 2, "Config:", configField, "Properties file with paths, timeouts and marking options",
                () -> browse(configField, false, "Choose the config file"));

        JPanel buttons = new JPanel(new java.awt.GridLayout(4, 1, 0, 6));
        gradeButton.setFont(Ui.bold(gradeButton.getFont(), gradeButton.getFont().getSize2D()));
        gradeButton.setMnemonic(KeyEvent.VK_G);
        openButton.setMnemonic(KeyEvent.VK_O);
        exportButton.setMnemonic(KeyEvent.VK_E);
        courseExportButton.setToolTipText("Fill a course template using every student in the current run; section filters do not apply");
        buttons.add(gradeButton);
        buttons.add(openButton);
        buttons.add(exportButton);
        buttons.add(courseExportButton);
        c.gridx = 3;
        c.gridy = 0;
        c.gridheight = 3;
        c.fill = GridBagConstraints.BOTH;
        c.weightx = 0;
        c.insets = new Insets(3, 16, 3, 4);
        panel.add(buttons, c);
        return panel;
    }

    private void addRow(JPanel panel, GridBagConstraints c, int row, String label, JTextField field, String tip,
            Runnable browseAction) {
        c.gridheight = 1;
        c.gridy = row;
        c.gridx = 0;
        c.weightx = 0;
        c.fill = GridBagConstraints.NONE;
        c.anchor = GridBagConstraints.LINE_END;
        c.insets = new Insets(3, 4, 3, 4);
        JLabel l = new JLabel(label);
        l.setLabelFor(field);
        panel.add(l, c);

        c.gridx = 1;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.anchor = GridBagConstraints.LINE_START;
        field.setToolTipText(tip);
        panel.add(field, c);

        c.gridx = 2;
        c.weightx = 0;
        c.fill = GridBagConstraints.NONE;
        JButton browse = new JButton("Browse...");
        browse.addActionListener(e -> browseAction.run());
        panel.add(browse, c);
    }

    private JPanel statusBar() {
        JPanel bar = new JPanel(new BorderLayout(10, 0));
        bar.setBorder(BorderFactory.createEmptyBorder(4, 14, 8, 14));
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        left.add(new JLabel("Section:"));
        sectionBox.setToolTipText("Limit the overview, students and question analytics to one tutorial section");
        left.add(sectionBox);
        runLabel.setForeground(Ui.MUTED);
        left.add(runLabel);
        bar.add(left, BorderLayout.WEST);

        JPanel right = new JPanel(new BorderLayout(6, 0));
        progress.setStringPainted(true);
        progress.setString("");
        progress.setPreferredSize(new Dimension(220, progress.getPreferredSize().height));
        cancelButton.setEnabled(false);
        right.add(status, BorderLayout.CENTER);
        right.add(progress, BorderLayout.EAST);
        JPanel rightWrap = new JPanel(new BorderLayout(6, 0));
        rightWrap.add(right, BorderLayout.CENTER);
        rightWrap.add(cancelButton, BorderLayout.EAST);
        bar.add(rightWrap, BorderLayout.CENTER);
        return bar;
    }

    // ----------------------------------------------------------------- actions

    /** Fills the inputs from the config and shows the latest saved run, if any. */
    private void loadDefaults() {
        try {
            AppConfig config = loadConfig(false);
            submissionsField.setText(config.submissionsDir().toString());
            Path testers = Files.isDirectory(config.testerSearchDir())
                    ? FileChecker.findFolder(config.testerSearchDir(), config.testerFolderName())
                    : null;
            testersField.setText(testers == null ? "" : testers.toString());
            ResultStore store = new ResultStore(GraderSettings.from(config).resultsDir());
            var latest = store.latestRun();
            if (latest.isPresent()) {
                showRun(store.load(latest.get()), latest.get());
                status.setText("Showing the latest saved run. Press Grade submissions to run again.");
            } else {
                status.setText("Choose submissions and testers (or drop them on the window), then press Grade.");
            }
        } catch (IOException | RuntimeException e) {
            status.setText("Config problem: " + e.getMessage());
            appendLog("Config problem: " + e.getMessage());
        }
    }

    private void grade() {
        AppConfig config;
        try {
            config = loadConfig(true);
        } catch (IOException | RuntimeException e) {
            error("Cannot start grading", e.getMessage());
            return;
        }
        String testersText = testersField.getText().trim();
        Path testers = testersText.isEmpty() ? null : Path.of(testersText);
        if (testers != null && !Files.exists(testers)) {
            error("Testers not found", "No folder or file at\n" + testers.toAbsolutePath());
            return;
        }

        GradingPipeline pipeline;
        try {
            pipeline = new GradingPipeline(config, testers);
        } catch (RuntimeException e) {
            error("Config problem", e.getMessage());
            return;
        }

        cancelRequested.set(false);
        setBusy(true);
        log.setText("");
        long started = System.currentTimeMillis();

        worker = new SwingWorker<>() {
            @Override
            protected GradingPipeline.Result doInBackground() throws Exception {
                return pipeline.run(new PipelineListener() {
                    @Override
                    public void stage(String name) {
                        publish(new Stage(name));
                    }

                    @Override
                    public void progress(int done, int total, String message) {
                        publish(new Progress(done, total, message));
                    }

                    @Override
                    public void log(String message) {
                        publish(message);
                    }

                    @Override
                    public void warn(String message) {
                        publish("WARNING: " + message);
                    }

                    @Override
                    public void graded(StudentResult r, int done, int total) {
                        publish(String.format("[%d/%d] %-28s %s / %s  %s", done, total, r.username(),
                                MarkMath.format(r.total()), MarkMath.format(r.maxTotal()),
                                r.needsReview() ? "REVIEW" : ""));
                    }

                    @Override
                    public boolean isCancelled() {
                        return cancelRequested.get();
                    }
                });
            }

            @Override
            protected void process(List<Object> events) {
                for (Object event : events) {
                    if (event instanceof Stage s) {
                        status.setText(s.name() + "...");
                        progress.setIndeterminate(true);
                        progress.setString(s.name());
                        appendLog("== " + s.name());
                    } else if (event instanceof Progress p) {
                        progress.setIndeterminate(false);
                        progress.setMaximum(p.total());
                        progress.setValue(p.done());
                        progress.setString(p.done() + " / " + p.total());
                        status.setText(p.message());
                    } else {
                        appendLog(String.valueOf(event));
                    }
                }
            }

            @Override
            protected void done() {
                setBusy(false);
                try {
                    GradingPipeline.Result result = get();
                    showRun(result.run(), result.savedTo());
                    long seconds = (System.currentTimeMillis() - started) / 1000;
                    status.setText("Graded " + result.run().students().size() + " student(s) in " + seconds
                            + "s. Saved to " + result.savedTo().toAbsolutePath());
                    tabs.setSelectedIndex(0);
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof CancellationException) {
                        status.setText("Grading cancelled. Nothing was saved.");
                        appendLog("Cancelled.");
                    } else {
                        status.setText("Grading failed.");
                        appendLog("ERROR: " + cause);
                        error("Grading failed", String.valueOf(cause.getMessage()));
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        worker.execute();
    }

    private record Stage(String name) {
    }

    private record Progress(int done, int total, String message) {
    }

    private void openSavedRun() {
        try {
            ResultStore store = new ResultStore(GraderSettings.from(loadConfig(false)).resultsDir());
            List<Path> runs = store.listRuns();
            if (runs.isEmpty()) {
                JFileChooser chooser = new JFileChooser(store.root().toFile());
                chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
                chooser.setDialogTitle("No runs in " + store.root() + " - choose a run folder");
                if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                    Path runFolder = chooser.getSelectedFile().toPath();
                    showRun(store.load(runFolder), runFolder);
                }
                return;
            }
            String[] names = runs.stream().map(p -> p.getFileName().toString()).toArray(String[]::new);
            Object choice = JOptionPane.showInputDialog(this, "Saved runs (newest first):", "Open saved run",
                    JOptionPane.PLAIN_MESSAGE, null, names, names[0]);
            if (choice != null) {
                Path runFolder = store.root().resolve(choice.toString());
                showRun(store.load(runFolder), runFolder);
                status.setText("Opened run " + choice + ".");
            }
        } catch (IOException | RuntimeException e) {
            error("Cannot open run", e.getMessage());
        }
    }

    private void exportCsv() {
        if (currentRun == null) {
            error("Nothing to export", "Grade submissions or open a saved run first.");
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Save marks sheet");
        chooser.setFileFilter(new FileNameExtensionFilter("CSV files", "csv"));
        chooser.setSelectedFile(new File("marks-" + currentRun.runId() + ".csv"));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        Path file = chooser.getSelectedFile().toPath();
        if (!file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".csv")) {
            file = file.resolveSibling(file.getFileName() + ".csv");
        }
        if (Files.exists(file) && JOptionPane.showConfirmDialog(this, file.getFileName() + " exists. Replace it?",
                "Replace file", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) {
            return;
        }
        try {
            new ResultStore(file.getParent() == null ? Path.of(".") : file.getParent()).writeScores(currentRun, file);
            status.setText("Marks sheet saved to " + file.toAbsolutePath());
        } catch (IOException e) {
            error("Export failed", e.getMessage());
        }
    }

    private void exportCourseScoresheet() {
        if (currentRun == null) {
            error("Nothing to export", "Grade submissions or open a saved run first.");
            return;
        }
        try {
            // Capture the whole immutable run and its actual saved folder before opening the dialog.
            GradingRun run = currentRun;
            Path runFolder = currentRunFolder;
            Path configPath = Path.of(configField.getText().trim());
            ScoresheetExportDialog.open(this, run, runFolder, configPath, file -> {
                status.setText("Course scoresheet saved to " + file.toAbsolutePath());
                appendLog("Exported course scoresheet for whole run " + run.runId() + " to "
                        + file.toAbsolutePath());
            });
        } catch (RuntimeException e) {
            error("Cannot export course scoresheet", e.getMessage());
        }
    }

    // --------------------------------------------------------------- rendering

    private void showRun(GradingRun run, Path storedRunFolder) {
        currentRun = run;
        currentRunFolder = storedRunFolder;
        updatingSections = true;
        Object previous = sectionBox.getSelectedItem();
        sectionBox.removeAllItems();
        sectionBox.addItem(ALL_SECTIONS);
        run.sections().forEach(sectionBox::addItem);
        sectionBox.setSelectedItem(run.sections().contains(previous) ? previous : ALL_SECTIONS);
        updatingSections = false;
        runLabel.setText("Run " + run.runId() + "  |  " + run.students().size() + " student(s)");
        exportButton.setEnabled(true);
        courseExportButton.setEnabled(true);
        refreshViews();
    }

    private void refreshViews() {
        if (currentRun == null) {
            overview.show(null);
            questions.show(null);
            students.setRun(null, null, null);
            exportButton.setEnabled(false);
            courseExportButton.setEnabled(false);
            return;
        }
        String section = ALL_SECTIONS.equals(sectionBox.getSelectedItem()) ? null
                : (String) sectionBox.getSelectedItem();
        ClassAnalytics.Settings settings;
        try {
            settings = GraderSettings.from(loadConfig(false)).analytics();
        } catch (IOException | RuntimeException e) {
            settings = ClassAnalytics.Settings.DEFAULT;
        }
        ClassAnalytics analytics = ClassAnalytics.compute(currentRun.students(), section, settings);
        overview.show(analytics);
        questions.show(analytics);
        students.setRun(currentRun, analytics, section);
    }

    // ----------------------------------------------------------------- helpers

    private AppConfig loadConfig(boolean withInputs) throws IOException {
        Path path = Path.of(configField.getText().trim());
        if (!Files.isRegularFile(path)) {
            throw new IOException("Config file not found: " + path.toAbsolutePath());
        }
        AppConfig config = AppConfig.load(path);
        if (withInputs) {
            String subs = submissionsField.getText().trim();
            if (subs.isEmpty()) {
                throw new IOException("Choose the submissions folder (or a .zip of submissions) first.");
            }
            if (!Files.exists(Path.of(subs))) {
                throw new IOException("Submissions not found:\n" + Path.of(subs).toAbsolutePath());
            }
            config = config.with("submissions.dir", subs);
        }
        return config;
    }

    private void browse(JTextField field, boolean filesAndDirs, String title) {
        String current = field.getText().trim();
        JFileChooser chooser = new JFileChooser(current.isEmpty() ? new File(".") : new File(current));
        chooser.setDialogTitle(title);
        chooser.setFileSelectionMode(filesAndDirs ? JFileChooser.FILES_AND_DIRECTORIES : JFileChooser.FILES_ONLY);
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            field.setText(relativeIfInside(chooser.getSelectedFile().toPath()));
            if (field == configField) {
                loadDefaults();
            }
        }
    }

    /** Accepts dropped folders and zips: anything named like "tester" goes to Testers, the rest to Submissions. */
    private void installDropTarget(JComponent component) {
        component.setTransferHandler(new TransferHandler() {
            private static final long serialVersionUID = 1L;

            @Override
            public boolean canImport(TransferSupport support) {
                return support.isDataFlavorSupported(DataFlavor.javaFileListFlavor);
            }

            @Override
            @SuppressWarnings("unchecked")
            public boolean importData(TransferSupport support) {
                try {
                    List<File> files = (List<File>) support.getTransferable()
                            .getTransferData(DataFlavor.javaFileListFlavor);
                    handleDrop(files);
                    return true;
                } catch (Exception e) {
                    error("Could not use the dropped files", e.getMessage());
                    return false;
                }
            }
        });
    }

    private void handleDrop(List<File> files) throws IOException {
        List<Path> studentZips = new ArrayList<>();
        for (File f : files) {
            Path p = f.toPath();
            String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
            if (name.contains("tester")) {
                testersField.setText(relativeIfInside(p));
            } else if (Files.isDirectory(p) || files.size() == 1) {
                submissionsField.setText(relativeIfInside(p));
            } else if (name.endsWith(".zip")) {
                studentZips.add(p);
            }
        }
        if (!studentZips.isEmpty()) {
            // Several individual student zips: gather them into one upload folder.
            AppConfig config = loadConfig(false);
            Path upload = config.workDir().resolve("_dropped");
            Files.createDirectories(upload);
            try (var old = Files.list(upload)) {
                for (Path p : old.toList()) {
                    Files.deleteIfExists(p);
                }
            }
            for (Path zip : studentZips) {
                Files.copy(zip, upload.resolve(zip.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            }
            submissionsField.setText(upload.toString());
        }
        status.setText("Inputs updated from dropped files. Press Grade submissions when ready.");
    }

    private static String relativeIfInside(Path path) {
        Path cwd = Path.of("").toAbsolutePath();
        Path abs = path.toAbsolutePath();
        return abs.startsWith(cwd) ? cwd.relativize(abs).toString() : abs.toString();
    }

    private void setBusy(boolean busy) {
        gradeButton.setEnabled(!busy);
        openButton.setEnabled(!busy);
        exportButton.setEnabled(!busy && currentRun != null);
        courseExportButton.setEnabled(!busy && currentRun != null);
        cancelButton.setEnabled(busy);
        sectionBox.setEnabled(!busy);
        if (!busy) {
            progress.setIndeterminate(false);
            progress.setValue(0);
            progress.setString("");
        }
    }

    private void appendLog(String line) {
        log.append(line + "\n");
        log.setCaretPosition(log.getDocument().getLength());
    }

    private void error(String title, String message) {
        JOptionPane.showMessageDialog(this, message, title, JOptionPane.ERROR_MESSAGE);
    }
}

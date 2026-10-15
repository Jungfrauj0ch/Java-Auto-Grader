package ui.gui;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GraphicsEnvironment;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;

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
import pipeline.PipelineStage;
import pipeline.RunControl;
import report.diagnostics.DiagnosticsIO;
import report.diagnostics.RunDiagnostics;
import ui.LaunchOptions;
import ui.cli.GuiLauncher;

/**
 * Swing front end for the grading engine: choose (or drop) submissions and
 * testers, grade with visible progress, then explore the class overview,
 * per-student breakdowns and per-question analytics.
 *
 * <p>When the config sets {@code rbac.gui.login=true} the window opens only after a course
 * account signs in, and every action and view is limited by that account's role and sections
 * (see {@link GuiAccess}). Otherwise the local operator has full access, as before.
 */
public final class GraderGui extends JFrame {

    private static final long serialVersionUID = 1L;
    private static final String ALL_SECTIONS = GuiAccess.ALL_SECTIONS;

    private final JTextField configField = new JTextField(36);
    private final JTextField submissionsField = new JTextField(36);
    private final JTextField testersField = new JTextField(36);
    private final JButton gradeButton = new JButton("Grade submissions");
    private final JButton openButton = new JButton("Open saved run...");
    private final JButton exportButton = new JButton("Export marks CSV...");
    private final JButton courseExportButton = new JButton("Export course scoresheet...");
    private final JButton diagnosticsButton = new JButton("View diagnostics...");
    private final JButton cancelButton = new JButton("Cancel");
    private final JButton accessButton = new JButton("Access...");
    private final JButton signOutButton = new JButton("Sign out");
    private final JProgressBar progress = new JProgressBar();
    private final JLabel status = new JLabel(" ");
    private final JLabel runLabel = new JLabel(" ");
    private final JLabel userLabel = new JLabel(" ");
    private final JComboBox<String> sectionBox = new JComboBox<>(new String[] {ALL_SECTIONS});
    private final JTabbedPane tabs = new JTabbedPane();
    private final OverviewPanel overview = new OverviewPanel();
    private final StudentsPanel students = new StudentsPanel();
    private final QuestionsPanel questions = new QuestionsPanel();
    private final JTextArea log = new JTextArea();

    private final transient LaunchOptions launchOptions;
    private final transient GuiAccess access;
    private final List<JButton> browseButtons = new ArrayList<>();
    private final List<Path> ownedUploads = new ArrayList<>();
    private transient GraderSettings currentSettings;
    private transient Path currentResultsRoot;
    private transient GradingRun currentRun;
    private transient Path currentRunFolder;
    private transient Path lastAttemptDiagnostics;
    private transient SwingWorker<GradingPipeline.Result, Object> worker;
    private transient RunControl runControl;
    private boolean busy;
    private boolean closeWhenFinished;
    private boolean signingOut;
    private boolean updatingSections;

    /** Opens the window on the Swing event thread. Safe to call from any thread. */
    public static void launch(Path configPath) {
        launch(new LaunchOptions(configPath));
    }

    public static void launch(LaunchOptions options) {
        if (GraphicsEnvironment.isHeadless()) {
            throw new IllegalStateException("The graphical interface needs a desktop; use the command-line menu instead.");
        }
        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (ReflectiveOperationException | UnsupportedLookAndFeelException ignored) {
                // the default look and feel is fine
            }
            signIn(options);
        });
    }

    public static void main(String[] args) {
        GuiLauncher.main(args);
    }

    /**
     * Shows the sign-in dialog when the config asks for one (otherwise goes straight in as the
     * local operator), then opens the window for whoever signed in. Event thread only.
     */
    private static void signIn(LaunchOptions options) {
        LoginDialog.start(options, access -> new GraderGui(options, access).setVisible(true));
    }

    private GraderGui(LaunchOptions options, GuiAccess access) {
        super("Java Auto-Grader - Grading Engine" + access.titleSuffix());
        launchOptions = options;
        this.access = access;
        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent event) {
                signingOut = false; // closing the window always quits, even after "Sign out" was pressed
                requestClose();
            }

            @Override
            public void windowClosed(WindowEvent event) {
                cleanupUploads();
                endSession();
                if (signingOut) {
                    signIn(launchOptions);
                }
            }
        });
        setMinimumSize(new Dimension(980, 680));

        configField.setText(options.configPath().toString());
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
        diagnosticsButton.addActionListener(e -> viewDiagnostics());
        cancelButton.addActionListener(e -> requestCancellation());
        accessButton.addActionListener(e -> showAccess());
        signOutButton.addActionListener(e -> signOut());
        sectionBox.addActionListener(e -> {
            if (!updatingSections) {
                refreshViews();
            }
        });
        students.setRawOutputAllowed(access.canViewTestDetails());
        updateActions();
        getRootPane().setDefaultButton(gradeButton);

        pack();
        setSize(new Dimension(1180, 800));
        setLocationRelativeTo(null);
        loadDefaults(true);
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

        JPanel buttons = new JPanel(new java.awt.GridLayout(5, 1, 0, 6));
        gradeButton.setFont(Ui.bold(gradeButton.getFont(), gradeButton.getFont().getSize2D()));
        gradeButton.setMnemonic(KeyEvent.VK_G);
        openButton.setMnemonic(KeyEvent.VK_O);
        exportButton.setMnemonic(KeyEvent.VK_E);
        courseExportButton.setToolTipText("Fill a course template using every student in the current run; section filters do not apply");
        buttons.add(gradeButton);
        buttons.add(openButton);
        buttons.add(exportButton);
        buttons.add(courseExportButton);
        diagnosticsButton.setToolTipText("Inspect the selected run or the latest saved attempt report without grading again");
        buttons.add(diagnosticsButton);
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
        browseButtons.add(browse);
        panel.add(browse, c);
    }

    private JPanel statusBar() {
        JPanel bar = new JPanel(new BorderLayout(10, 0));
        bar.setBorder(BorderFactory.createEmptyBorder(4, 14, 8, 14));
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        left.add(new JLabel("Section:"));
        sectionBox.setToolTipText(access.allSections()
                ? "Limit the overview, students and question analytics to one tutorial section"
                : "Only the sections assigned to you are listed");
        left.add(sectionBox);
        runLabel.setForeground(Ui.MUTED);
        runLabel.putClientProperty("html.disable", Boolean.TRUE);
        left.add(runLabel);
        bar.add(left, BorderLayout.WEST);
        if (!access.isLocalOperator()) {
            bar.add(accountRow(), BorderLayout.SOUTH);
        }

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

    /** Who is signed in, with their role and sections, plus sign-out (and the user list for admins). */
    private JPanel accountRow() {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        row.setBorder(BorderFactory.createEmptyBorder(6, 0, 0, 0));
        userLabel.putClientProperty("html.disable", Boolean.TRUE);
        userLabel.setText(access.describe());
        row.add(userLabel);
        if (access.canManageUsers()) {
            accessButton.setToolTipText("Read-only list of accounts, roles and section assignments");
            row.add(accessButton);
        }
        signOutButton.setToolTipText("Close this window and return to the sign-in dialog");
        row.add(signOutButton);
        return row;
    }

    // ----------------------------------------------------------------- actions

    /** AI-assisted with Codex: discover defaults and load saved data away from the Swing event thread. */
    private void loadDefaults(boolean initial) {
        final Path configPath;
        try {
            configPath = Path.of(configField.getText().trim());
        } catch (RuntimeException e) {
            error("Config problem", e.getMessage());
            return;
        }
        setBusy(true);
        status.setText("Loading configuration and saved results...");
        new SwingWorker<Defaults, Void>() {
            @Override
            protected Defaults doInBackground() throws Exception {
                AppConfig config = launchOptions.loadConfig(configPath);
                GraderSettings settings = GraderSettings.from(config);
                Path testers = launchOptions.testers();
                if (testers == null && Files.isDirectory(config.testerSearchDir())) {
                    testers = FileChecker.findFolder(config.testerSearchDir(), config.testerFolderName());
                }
                ResultStore store = new ResultStore(settings.resultsDir());
                Path selected = null;
                if (access.canOpenRuns()) {
                    selected = initial && launchOptions.runId() != null
                            ? store.resolveRun(launchOptions.runId()) : store.latestRun().orElse(null);
                }
                return new Defaults(config.submissionsDir(), testers, settings, selected,
                        selected == null ? null : store.load(selected));
            }

            @Override
            protected void done() {
                try {
                    Defaults defaults = get();
                    submissionsField.setText(defaults.submissions().toString());
                    testersField.setText(defaults.testers() == null ? "" : defaults.testers().toString());
                    currentSettings = defaults.settings();
                    currentResultsRoot = currentSettings.resultsDir();
                    if (defaults.run() != null) {
                        showRun(defaults.run(), defaults.folder(), defaults.settings());
                        status.setText("Showing saved run " + defaults.run().runId() + ". Grade to create a new run.");
                    } else {
                        currentRun = null;
                        currentRunFolder = null;
                        runLabel.setText(" ");
                        refreshViews();
                        status.setText("Choose submissions and testers, then press Grade.");
                    }
                    if (initial && launchOptions.section() != null && currentRun != null) {
                        // Only a section this user may choose; --section never widens access.
                        access.sectionChoices(currentRun).stream()
                                .filter(s -> !ALL_SECTIONS.equals(s) && s.equalsIgnoreCase(launchOptions.section()))
                                .findFirst().ifPresentOrElse(sectionBox::setSelectedItem,
                                        () -> appendLog("No section '" + launchOptions.section() + "' "
                                                + (access.allSections() ? "in this run; showing all sections."
                                                        : "you can view in this run.")));
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    error("Config problem", "Loading was interrupted.");
                } catch (ExecutionException e) {
                    status.setText("Cannot load configuration or saved results.");
                    error("Config problem", failureMessage(e));
                } finally {
                    finishOperation();
                }
            }
        }.execute();
    }

    private record Defaults(Path submissions, Path testers, GraderSettings settings, Path folder, GradingRun run) {
    }

    private void grade() {
        if (busy || !access.canGrade()) { return; }
        final String configText = configField.getText().trim();
        final String submissionsText = submissionsField.getText().trim();
        final String testersText = testersField.getText().trim();
        RunControl control = new RunControl();
        runControl = control;
        setBusy(true);
        status.setText("Preparing grading...");
        log.setText("");
        long started = System.currentTimeMillis();
        AtomicReference<Path> attemptReport = new AtomicReference<>();

        // AI-assisted with Codex: freeze one request; configuration and grading run on the worker.
        worker = new SwingWorker<>() {
            @Override
            protected GradingPipeline.Result doInBackground() throws Exception {
                AppConfig config = launchOptions.loadConfig(Path.of(configText));
                if (submissionsText.isEmpty()) {
                    throw new IOException("Choose the submissions folder or ZIP first.");
                }
                config = config.with("submissions.dir", submissionsText);
                Path testers = testersText.isEmpty() ? null : Path.of(testersText);
                GradingPipeline pipeline = new GradingPipeline(config, testers);
                return pipeline.run(new PipelineListener() {
                    @Override
                    public void stage(PipelineStage stage) {
                        publish(new Stage(stage, stage.displayName()));
                    }

                    @Override
                    public void stage(String name) {
                        publish(new Stage(null, name));
                    }

                    @Override
                    public void progress(int done, int total, String message) {
                        publish(new Progress(done, total, message));
                    }

                    @Override
                    public void log(String message) { publish(message); }

                    @Override
                    public void warn(String message) { publish("WARNING: " + message); }

                    // Store the path before publishing so done() does not depend on EDT event batching order.
                    @Override
                    public void diagnosticsSaved(Path folder) {
                        attemptReport.set(folder);
                        publish("Diagnostics saved to " + folder.toAbsolutePath());
                    }

                    @Override
                    public void graded(StudentResult r, int done, int total) {
                        publish(String.format("[%d/%d] %-28s %s / %s  %s", done, total, r.username(),
                                MarkMath.format(r.total()), MarkMath.format(r.maxTotal()),
                                r.needsReview() ? "REVIEW" : ""));
                    }

                    @Override
                    public boolean isCancelled() { return control.isCancellationRequested(); }
                }, control);
            }

            @Override
            protected void process(List<Object> events) {
                for (Object event : events) {
                    if (event instanceof Stage s) {
                        if (!closeWhenFinished) { status.setText(s.name() + "..."); }
                        progress.setIndeterminate(true);
                        progress.setString(s.name());
                        if (s.stage() == PipelineStage.SAVING) { cancelButton.setEnabled(false); }
                        appendLog("== " + s.name());
                    } else if (event instanceof Progress p) {
                        progress.setIndeterminate(false);
                        progress.setMaximum(p.total());
                        progress.setValue(p.done());
                        progress.setString(p.done() + " / " + p.total());
                        if (!closeWhenFinished && !control.isCancellationRequested()) {
                            status.setText(p.message());
                        }
                    } else {
                        appendLog(String.valueOf(event));
                    }
                }
            }

            @Override
            protected void done() {
                try {
                    GradingPipeline.Result result = get();
                    showRun(result.run(), result.savedTo(), result.settings());
                    lastAttemptDiagnostics = separateAttemptReport(attemptReport.get(), result.savedTo());
                    long seconds = (System.currentTimeMillis() - started) / 1000;
                    status.setText("Graded " + result.run().students().size() + " student(s) in " + seconds
                            + "s. Saved to " + result.savedTo().toAbsolutePath());
                    tabs.setSelectedIndex(0);
                } catch (ExecutionException e) {
                    if (attemptReport.get() != null) { lastAttemptDiagnostics = attemptReport.get(); }
                    Throwable cause = e.getCause();
                    if (cause instanceof CancellationException) {
                        status.setText("Grading cancelled. No completed grading run was saved.");
                        appendLog("Cancelled. No completed grading run was saved.");
                    } else {
                        status.setText("Grading failed; previous results remain available.");
                        error("Grading failed", failureMessage(e));
                    }
                } catch (CancellationException e) {
                    if (attemptReport.get() != null) { lastAttemptDiagnostics = attemptReport.get(); }
                    status.setText("Grading cancelled. Previous results remain available.");
                    appendLog("Cancelled. Previous results remain available.");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    status.setText("Grading was interrupted.");
                } finally {
                    runControl = null;
                    worker = null;
                    finishOperation();
                }
            }
        };
        worker.execute();
    }

    private record Stage(PipelineStage stage, String name) {
    }

    private record Progress(int done, int total, String message) {
    }

    // AI-assisted with Codex: a post-publication operational report is distinct from the saved run's own report.
    static Path separateAttemptReport(Path callbackFolder, Path savedRunFolder) {
        return callbackFolder == null || callbackFolder.toAbsolutePath().normalize()
                .equals(savedRunFolder.toAbsolutePath().normalize()) ? null : callbackFolder;
    }

    // AI-assisted with Codex: read reports on a worker; retain the displayed grades during failed-attempt inspection.
    private void viewDiagnostics() {
        if (busy || !access.canViewDiagnostics()) { return; }
        List<DiagnosticsSource> sources = new ArrayList<>();
        if (currentRun != null && currentRunFolder != null) {
            sources.add(new DiagnosticsSource(currentRunFolder, true, "Selected saved run " + currentRun.runId()));
        }
        // A failed attempt has no saved run to limit it to some sections, so only all-sections users see it.
        if (lastAttemptDiagnostics != null && access.canViewAttemptDiagnostics()) {
            sources.add(new DiagnosticsSource(lastAttemptDiagnostics, false,
                    "Most recent attempt report: " + lastAttemptDiagnostics.getFileName()));
        }
        if (sources.isEmpty()) { return; }
        final GradingRun shownRun = currentRun;
        setBusy(true);
        DiagnosticsSource selected = sources.get(0);
        if (sources.size() > 1) {
            selected = (DiagnosticsSource) JOptionPane.showInputDialog(this,
                    "Choose diagnostics to inspect. The grading results currently displayed will stay selected.",
                    "View diagnostics", JOptionPane.PLAIN_MESSAGE, null, sources.toArray(), sources.get(0));
        }
        if (selected == null || closeWhenFinished) {
            finishOperation();
            return;
        }
        final DiagnosticsSource source = selected;
        status.setText("Loading diagnostics...");
        new SwingWorker<RunDiagnostics, Void>() {
            @Override
            protected RunDiagnostics doInBackground() throws Exception {
                return source.savedRun()
                        ? new ResultStore(source.folder().toAbsolutePath().getParent()).loadDiagnostics(source.folder())
                        : DiagnosticsIO.read(source.folder());
            }

            @Override
            protected void done() {
                try {
                    RunDiagnostics report = access.visibleDiagnostics(get(), source.savedRun() ? shownRun : null);
                    if (!closeWhenFinished) {
                        DiagnosticsDialog.open(GraderGui.this, report, source.folder(),
                                source.label() + diagnosticsLimits());
                        status.setText("Viewed " + source.label() + ". Grading results unchanged.");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    error("Cannot view diagnostics", "Loading diagnostics was interrupted.");
                } catch (ExecutionException | RuntimeException e) {
                    error("Cannot view diagnostics", failureMessage(e));
                } finally {
                    finishOperation();
                }
            }
        }.execute();
    }

    private record DiagnosticsSource(Path folder, boolean savedRun, String label) {
        @Override public String toString() { return label; }
    }

    /** Notes for the diagnostics viewer when this user sees less than the whole report. */
    private String diagnosticsLimits() {
        String notes = "";
        if (!access.allSections()) {
            notes += "\nShowing records for students in your sections only; batch-level records are hidden.";
        }
        if (!access.canViewDiagnosticEvidence()) {
            notes += "\nCaptured evidence (stdout, stderr, compiler output) is hidden for your role.";
        }
        return notes;
    }

    private void openSavedRun() {
        if (busy || !access.canOpenRuns()) { return; }
        final Path configPath;
        try {
            configPath = Path.of(configField.getText().trim());
        } catch (RuntimeException e) {
            error("Cannot open run", e.getMessage());
            return;
        }
        setBusy(true);
        status.setText("Finding saved runs...");
        new SwingWorker<SavedRuns, Void>() {
            @Override
            protected SavedRuns doInBackground() throws Exception {
                GraderSettings settings = GraderSettings.from(launchOptions.loadConfig(configPath));
                ResultStore store = new ResultStore(settings.resultsDir());
                return new SavedRuns(settings, store.listRuns());
            }

            @Override
            protected void done() {
                boolean loading = false;
                try {
                    SavedRuns saved = get();
                    if (closeWhenFinished) { return; }
                    Path selected = chooseSavedRun(saved);
                    if (selected != null) {
                        loadSavedRun(selected, saved.settings());
                        loading = true;
                    } else {
                        status.setText("Opening a saved run was cancelled.");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    error("Cannot open run", "Loading was interrupted.");
                } catch (ExecutionException | RuntimeException e) {
                    error("Cannot open run", failureMessage(e));
                } finally {
                    if (!loading) { finishOperation(); }
                }
            }
        }.execute();
    }

    private record SavedRuns(GraderSettings settings, List<Path> folders) {
    }

    private Path chooseSavedRun(SavedRuns saved) {
        if (saved.folders().isEmpty()) {
            JFileChooser chooser = new JFileChooser(saved.settings().resultsDir().toFile());
            chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            chooser.setDialogTitle("No saved runs found - choose a run folder");
            return chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION
                    ? chooser.getSelectedFile().toPath() : null;
        }
        String[] names = saved.folders().stream().map(p -> p.getFileName().toString()).toArray(String[]::new);
        Object choice = JOptionPane.showInputDialog(this, "Saved runs (newest first):", "Open saved run",
                JOptionPane.PLAIN_MESSAGE, null, names, names[0]);
        return choice == null ? null : saved.settings().resultsDir().resolve(choice.toString());
    }

    private void loadSavedRun(Path folder, GraderSettings settings) {
        status.setText("Loading saved run...");
        new SwingWorker<GradingRun, Void>() {
            @Override
            protected GradingRun doInBackground() throws Exception {
                return new ResultStore(settings.resultsDir()).load(folder);
            }

            @Override
            protected void done() {
                try {
                    GradingRun run = get();
                    showRun(run, folder, settings);
                    status.setText("Opened run " + run.runId() + ".");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    error("Cannot open run", "Loading was interrupted.");
                } catch (ExecutionException e) {
                    error("Cannot open run", failureMessage(e));
                } finally {
                    finishOperation();
                }
            }
        }.execute();
    }

    private void exportCsv() {
        if (busy || !access.canExportMarks()) { return; }
        if (currentRun == null) {
            error("Nothing to export", "Grade submissions or open a saved run first.");
            return;
        }
        // Section-limited users export only their own students.
        final GradingRun capturedRun = access.visibleRun(currentRun);
        if (capturedRun.students().isEmpty() && !currentRun.students().isEmpty()) {
            error("Nothing to export", "This run has no students in your sections.");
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
        final Path destination = file;
        setBusy(true);
        status.setText("Saving marks sheet...");
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() throws Exception {
                new ResultStore(destination.toAbsolutePath().getParent()).writeScores(capturedRun, destination);
                return null;
            }

            @Override
            protected void done() {
                try {
                    get();
                    status.setText("Marks sheet saved to " + destination.toAbsolutePath());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    error("Export failed", "Export was interrupted.");
                } catch (ExecutionException e) {
                    error("Export failed", failureMessage(e));
                } finally {
                    finishOperation();
                }
            }
        }.execute();
    }

    private void exportCourseScoresheet() {
        if (busy || !access.canExportCourse()) { return; }
        if (currentRun == null) {
            error("Nothing to export", "Grade submissions or open a saved run first.");
            return;
        }
        try {
            // Capture the whole immutable run and its actual saved folder before opening the dialog.
            GradingRun run = currentRun;
            Path runFolder = currentRunFolder;
            Path configPath = Path.of(configField.getText().trim());
            setBusy(true);
            ScoresheetExportDialog.open(this, run, runFolder, configPath, currentResultsRoot, file -> {
                status.setText("Course scoresheet saved to " + file.toAbsolutePath());
                appendLog("Exported course scoresheet for whole run " + run.runId() + " to "
                        + file.toAbsolutePath());
            });
        } catch (RuntimeException e) {
            error("Cannot export course scoresheet", e.getMessage());
        } finally {
            finishOperation();
        }
    }

    // --------------------------------------------------------------- rendering

    private void showRun(GradingRun run, Path storedRunFolder, GraderSettings settings) {
        currentSettings = settings;
        currentResultsRoot = settings.resultsDir();
        currentRun = run;
        currentRunFolder = storedRunFolder;
        // Only sections this user may view; "All sections" only for users who cover every section.
        List<String> choices = access.sectionChoices(run);
        updatingSections = true;
        Object previous = sectionBox.getSelectedItem();
        sectionBox.removeAllItems();
        choices.forEach(sectionBox::addItem);
        if (choices.contains(previous)) {
            sectionBox.setSelectedItem(previous);
        } else if (!choices.isEmpty()) {
            sectionBox.setSelectedIndex(0);
        }
        updatingSections = false;
        int shown = access.visibleRun(run).students().size();
        runLabel.setText("Run " + run.runId() + "  |  " + shown + " student(s)"
                + (access.allSections() ? "" : " in your sections"));
        refreshViews(); // also updates which actions are enabled
    }

    /**
     * Recomputes every view from the students this user may see, so class-wide figures (the
     * sections table, ranks, item analysis) never include anyone outside their sections.
     */
    private void refreshViews() {
        if (currentRun == null) {
            overview.show(null);
            questions.show(null);
            students.setRun(null, null, null);
            updateActions();
            return;
        }
        Object choice = sectionBox.getSelectedItem();
        String section = choice == null || ALL_SECTIONS.equals(choice) ? null : choice.toString();
        ClassAnalytics.Settings settings = currentSettings == null
                ? ClassAnalytics.Settings.DEFAULT : currentSettings.analytics();
        GradingRun visible = access.visibleRun(currentRun);
        ClassAnalytics analytics = ClassAnalytics.compute(visible.students(), section, settings);
        ClassAnalytics shownAnalytics = access.canViewAnalytics() ? analytics : null;
        overview.show(shownAnalytics);
        questions.show(shownAnalytics);
        students.setRun(visible, shownAnalytics, section);
        updateActions();
    }

    // ----------------------------------------------------------------- helpers

    private void browse(JTextField field, boolean filesAndDirs, String title) {
        if (busy || !access.canChangeInputs()) { return; }
        String current = field.getText().trim();
        JFileChooser chooser = new JFileChooser(current.isEmpty() ? new File(".") : new File(current));
        chooser.setDialogTitle(title);
        chooser.setFileSelectionMode(filesAndDirs ? JFileChooser.FILES_AND_DIRECTORIES : JFileChooser.FILES_ONLY);
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            field.setText(relativeIfInside(chooser.getSelectedFile().toPath()));
            if (field == configField) {
                loadDefaults(false);
            }
        }
    }

    /** Accepts dropped folders and zips: anything named like "tester" goes to Testers, the rest to Submissions. */
    private void installDropTarget(JComponent component) {
        component.setTransferHandler(new TransferHandler() {
            private static final long serialVersionUID = 1L;

            @Override
            public boolean canImport(TransferSupport support) {
                return !busy && access.canDropInputs() && support.isDataFlavorSupported(DataFlavor.javaFileListFlavor);
            }

            @Override
            @SuppressWarnings("unchecked")
            public boolean importData(TransferSupport support) {
                if (busy || !access.canDropInputs()) { return false; }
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

    /** AI-assisted with Codex: copy multi-ZIP drops into a new owned input folder outside pipeline outputs. */
    private void handleDrop(List<File> files) {
        if (busy || !access.canDropInputs()) { return; }
        String previousSubmissions = submissionsField.getText();
        String previousTesters = testersField.getText();
        setBusy(true);
        status.setText("Preparing dropped inputs...");
        new SwingWorker<DroppedInputs, Void>() {
            @Override
            protected DroppedInputs doInBackground() throws Exception {
                String submissions = previousSubmissions;
                String testers = previousTesters;
                List<Path> studentZips = new ArrayList<>();
                for (File file : files) {
                    Path path = file.toPath();
                    String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (name.contains("tester")) {
                        testers = relativeIfInside(path);
                    } else if (Files.isDirectory(path) || files.size() == 1) {
                        submissions = relativeIfInside(path);
                    } else if (name.endsWith(".zip")) {
                        studentZips.add(path);
                    }
                }
                Path upload = null;
                if (!studentZips.isEmpty()) {
                    Set<String> filenames = new HashSet<>();
                    for (Path zip : studentZips) {
                        if (!filenames.add(zip.getFileName().toString().toLowerCase(Locale.ROOT))) {
                            throw new IOException("Dropped ZIPs have duplicate filenames: " + zip.getFileName());
                        }
                    }
                    upload = Files.createTempDirectory("autograder-dropped-");
                    upload.toFile().deleteOnExit();
                    try {
                        for (Path zip : studentZips) {
                            Path copied = upload.resolve(zip.getFileName());
                            Files.copy(zip, copied);
                            copied.toFile().deleteOnExit();
                        }
                    } catch (IOException e) {
                        deleteOwnedUpload(upload);
                        throw e;
                    }
                    submissions = upload.toString();
                }
                return new DroppedInputs(submissions, testers, upload);
            }

            @Override
            protected void done() {
                try {
                    DroppedInputs dropped = get();
                    if (dropped.upload() != null) { ownedUploads.add(dropped.upload()); }
                    submissionsField.setText(dropped.submissions());
                    testersField.setText(dropped.testers());
                    status.setText("Inputs updated from dropped files. Press Grade when ready.");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    error("Could not use dropped files", "Preparing inputs was interrupted.");
                } catch (ExecutionException e) {
                    error("Could not use dropped files", failureMessage(e));
                } finally {
                    finishOperation();
                }
            }
        }.execute();
    }

    private record DroppedInputs(String submissions, String testers, Path upload) {
    }

    private void cleanupUploads() {
        List<Path> uploads = List.copyOf(ownedUploads);
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() {
                for (Path upload : uploads) {
                    try { deleteOwnedUpload(upload); }
                    catch (IOException ignored) { /* deleteOnExit remains a fallback for locked files. */ }
                }
                return null;
            }
        }.execute();
    }

    private static void deleteOwnedUpload(Path upload) throws IOException {
        // Only directories created by this window reach here; their children are copied ZIP files.
        try (var files = Files.list(upload)) {
            for (Path file : files.toList()) { Files.deleteIfExists(file); }
        }
        Files.deleteIfExists(upload);
    }

    private static String relativeIfInside(Path path) {
        Path cwd = Path.of("").toAbsolutePath();
        Path abs = path.toAbsolutePath();
        return abs.startsWith(cwd) ? cwd.relativize(abs).toString() : abs.toString();
    }

    private void setBusy(boolean busy) {
        this.busy = busy;
        updateActions();
        if (!busy) {
            progress.setIndeterminate(false);
            progress.setValue(0);
            progress.setString("");
        }
    }

    /**
     * The one place that decides which controls are usable: each control's own state condition
     * AND the signed-in user's permission. Button state is a convenience; every action method
     * repeats its permission check because drag-and-drop and keyboard paths bypass the buttons.
     */
    private void updateActions() {
        boolean idle = !busy;
        boolean hasRun = currentRun != null;
        gradeButton.setEnabled(idle && access.canGrade());
        openButton.setEnabled(idle && access.canOpenRuns());
        exportButton.setEnabled(idle && hasRun && access.canExportMarks());
        courseExportButton.setEnabled(idle && hasRun && access.canExportCourse());
        diagnosticsButton.setEnabled(idle && access.canViewDiagnostics() && (currentRunFolder != null
                || (lastAttemptDiagnostics != null && access.canViewAttemptDiagnostics())));
        cancelButton.setEnabled(busy && access.canCancel() && runControl != null && !runControl.isSaving()
                && !runControl.isCancellationRequested());
        boolean inputs = idle && access.canChangeInputs();
        configField.setEnabled(inputs);
        submissionsField.setEnabled(inputs);
        testersField.setEnabled(inputs);
        browseButtons.forEach(button -> button.setEnabled(inputs));
        sectionBox.setEnabled(idle && sectionBox.getItemCount() > 1);
        accessButton.setEnabled(idle && access.canManageUsers());
        signOutButton.setEnabled(!closeWhenFinished);
    }

    private void finishOperation() {
        setBusy(false);
        if (closeWhenFinished) { dispose(); }
    }

    private void requestCancellation() {
        if (!access.canCancel()) { return; }
        if (runControl != null && runControl.requestCancellation()) {
            cancelButton.setEnabled(false);
            status.setText("Cancellation requested; waiting for grading to stop...");
        } else if (runControl != null && runControl.isSaving()) {
            cancelButton.setEnabled(false);
            status.setText("Saving has started; waiting for the completed run to be saved...");
        }
    }

    /** Closing never detaches a grading worker from the UI or interrupts an in-progress save. */
    private void requestClose() {
        if (!busy) {
            dispose();
            return;
        }
        closeWhenFinished = true;
        updateActions();
        if (runControl != null && access.canCancel()) {
            requestCancellation();
        } else {
            status.setText("Finishing the current operation before closing...");
        }
    }

    /** Closes this window through the normal close path, then shows the sign-in dialog again. */
    private void signOut() {
        if (access.isLocalOperator() || closeWhenFinished) { return; }
        if (runControl != null && JOptionPane.showConfirmDialog(this, "Grading is still running. "
                + (access.canCancel() ? "Signing out cancels it." : "You will be signed out when it finishes.")
                + " Sign out anyway?", "Sign out", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE)
                != JOptionPane.YES_OPTION) {
            return;
        }
        signingOut = true;
        requestClose();
    }

    /**
     * Ends the sign-in session once the window has closed. Runs on its own (non-daemon) thread so
     * the audit entry is written even when closing the window ends the program.
     */
    private void endSession() {
        if (!access.isLocalOperator()) {
            new Thread(access::signOut, "gui-sign-out").start();
        }
    }

    private void showAccess() {
        if (busy || !access.canManageUsers()) { return; }
        AccessDialog.open(this, launchOptions, access);
    }

    private static String failureMessage(Throwable failure) {
        Throwable cause = failure instanceof ExecutionException && failure.getCause() != null
                ? failure.getCause() : failure;
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }

    private void appendLog(String line) {
        log.append(line + "\n");
        log.setCaretPosition(log.getDocument().getLength());
    }

    private void error(String title, String message) {
        appendLog("ERROR: " + message);
        if (!closeWhenFinished) {
            JOptionPane.showMessageDialog(this, message, title, JOptionPane.ERROR_MESSAGE);
        }
    }
}

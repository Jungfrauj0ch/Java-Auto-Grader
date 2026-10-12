package ui.cli;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Scanner;
import java.util.concurrent.CancellationException;
import java.util.stream.Stream;

import analytics.ClassAnalytics;
import analytics.StudentStanding;
import config.AppConfig;
import grading.GradingRun;
import grading.ResultStore;
import grading.StudentResult;
import pipeline.GraderSettings;
import pipeline.GradingPipeline;
import pipeline.PipelineListener;
import ui.gui.GraderGui;

/**
 * Command-line front end for the grading engine.
 *
 * <p>With no arguments it opens an interactive menu; with a command it runs once
 * and exits, which suits scripts. Run {@code grade help} for usage.
 */
public final class GraderCli {

    static final String DEFAULT_CONFIG = "app/backend/config/app.properties";

    private static final String USAGE = String.join("\n",
            "Usage: grade [command] [options]",
            "",
            "Commands:",
            "  menu                 Interactive menu (default when no command is given)",
            "  run                  Arrange, compile, test and grade every submission, then show the summary",
            "  report               Class overview and score distribution for a saved run",
            "  questions            Per-question difficulty, discrimination and hardest test cases",
            "  ranking              Students ranked by total, with percentile and z-score",
            "  student <username>   One student's marks, test by test",
            "  runs                 List saved runs",
            "  export <file.csv>    Write a run's marks sheet to a CSV file",
            "  gui                  Open the graphical interface",
            "  help                 Show this message",
            "",
            "Options:",
            "  -c, --config <file>       Config file (default " + DEFAULT_CONFIG + ")",
            "  -s, --submissions <path>  Folder of student .zip files, or one .zip containing them",
            "  -t, --testers <path>      Tester folder or .zip (default: search for tester.folder)",
            "  -r, --results <dir>       Where runs are saved (default results.dir in the config)",
            "      --run <id>            Saved run to read (default: the latest)",
            "      --section <name>      Only include this section in analytics",
            "  -v, --verbose             Show every sub-question while grading",
            "",
            "Examples:",
            "  grade run",
            "  grade run -s data/student-submission -t data/Tester-Files",
            "  grade student ping.lee.2023",
            "  grade report --section G1");

    private final PrintStream out;
    private final PrintStream err;
    private final ConsoleReport report;

    private Path configPath = Path.of(DEFAULT_CONFIG);
    private String submissions;
    private String testers;
    private String results;
    private String runId;
    private String section;
    private boolean verbose;
    private boolean guiOpened;

    GraderCli(PrintStream out, PrintStream err) {
        this.out = out;
        this.err = err;
        this.report = new ConsoleReport(out);
    }

    public static void main(String[] args) {
        GraderCli cli = new GraderCli(System.out, System.err);
        int code = cli.execute(args);
        if (code != 0 || !cli.guiOpened) {
            System.exit(code);
        }
        // otherwise the Swing window keeps the JVM alive until it is closed
    }

    /** Runs one invocation and returns the process exit code: 0 ok, 1 failure, 2 bad usage. */
    int execute(String[] args) {
        List<String> positional = new ArrayList<>();
        try {
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                switch (arg) {
                    case "-c", "--config" -> configPath = Path.of(value(args, ++i, arg));
                    case "-s", "--submissions" -> submissions = value(args, ++i, arg);
                    case "-t", "--testers" -> testers = value(args, ++i, arg);
                    case "-r", "--results" -> results = value(args, ++i, arg);
                    case "--run" -> runId = value(args, ++i, arg);
                    case "--section" -> section = value(args, ++i, arg);
                    case "-v", "--verbose" -> verbose = true;
                    case "-h", "--help" -> positional.add(0, "help");
                    default -> {
                        if (arg.startsWith("-")) {
                            throw new UsageException("Unknown option " + arg);
                        }
                        positional.add(arg);
                    }
                }
            }
            String command = positional.isEmpty() ? "menu" : positional.get(0).toLowerCase(Locale.ROOT);
            List<String> rest = positional.isEmpty() ? List.of() : positional.subList(1, positional.size());
            return dispatch(command, rest);

        } catch (UsageException e) {
            err.println("Error: " + e.getMessage());
            err.println("Run 'grade help' for usage.");
            return 2;
        } catch (CancellationException e) {
            err.println(e.getMessage());
            return 1;
        } catch (IOException | IllegalStateException | IllegalArgumentException e) {
            err.println("Error: " + e.getMessage());
            return 1;
        }
    }

    private int dispatch(String command, List<String> rest) throws IOException {
        switch (command) {
            case "help":
                out.println(USAGE);
                return 0;
            case "run":
                runPipeline();
                return 0;
            case "report":
                showReport(loadRun());
                return 0;
            case "questions":
                report.questions(analytics(loadRun()));
                return 0;
            case "ranking":
                report.standings(analytics(loadRun()));
                return 0;
            case "student":
                if (rest.isEmpty()) {
                    throw new UsageException("student needs a username, e.g. grade student ping.lee.2023");
                }
                return showStudent(loadRun(), rest.get(0)) ? 0 : 1;
            case "runs":
                report.runs(store().listRuns());
                return 0;
            case "export":
                if (rest.isEmpty()) {
                    throw new UsageException("export needs a file name, e.g. grade export marks.csv");
                }
                export(loadRun(), Path.of(rest.get(0)));
                return 0;
            case "gui":
                openGui();
                return 0;
            case "menu":
                return new Menu().loop();
            default:
                throw new UsageException("Unknown command '" + command + "'");
        }
    }

    // ---------------------------------------------------------------- commands

    private void runPipeline() throws IOException {
        AppConfig config = config();
        GradingPipeline pipeline = new GradingPipeline(config, testers == null ? null : Path.of(testers));
        GradingPipeline.Result result = pipeline.run(new ConsoleListener());
        showReport(result.run());
        report.questions(analytics(result.run()));
        out.println();
        out.println("Saved to " + result.savedTo().toAbsolutePath());
        out.println("Next: 'grade student <username>' for a breakdown, 'grade ranking', or 'grade gui'.");
    }

    private void showReport(GradingRun run) throws IOException {
        report.overview(analytics(run), run);
    }

    private boolean showStudent(GradingRun run, String username) throws IOException {
        Optional<StudentResult> student = run.student(username);
        if (student.isEmpty()) {
            List<StudentResult> matches = run.students().stream()
                    .filter(s -> s.username().toLowerCase(Locale.ROOT).contains(username.toLowerCase(Locale.ROOT)))
                    .toList();
            if (matches.size() == 1) {
                student = Optional.of(matches.get(0));
            } else {
                err.println(matches.isEmpty()
                        ? "No student matching '" + username + "' in run " + run.runId()
                        : "'" + username + "' matches several students: "
                                + matches.stream().map(StudentResult::username).toList());
                return false;
            }
        }
        ClassAnalytics all = ClassAnalytics.compute(run.students(), null, settings().analytics());
        String name = student.get().username();
        Optional<StudentStanding> standing = all.standings().stream()
                .filter(st -> st.student().username().equals(name)).findFirst();
        report.student(student.get(), standing, all.size());
        return true;
    }

    private void openGui() {
        GraderGui.launch(configPath);
        guiOpened = true;
    }

    private void export(GradingRun run, Path file) throws IOException {
        store().writeScores(run, file);
        out.println("Marks sheet for run " + run.runId() + " written to " + file.toAbsolutePath());
    }

    // ---------------------------------------------------------------- helpers

    private AppConfig config() throws IOException {
        if (!Files.isRegularFile(configPath)) {
            throw new IOException("Config file not found: " + configPath.toAbsolutePath()
                    + " (run from the project folder, or pass --config <file>)");
        }
        AppConfig config = AppConfig.load(configPath);
        if (submissions != null) {
            config = config.with("submissions.dir", submissions);
        }
        if (results != null) {
            config = config.with("results.dir", results);
        }
        return config;
    }

    private GraderSettings settings() throws IOException {
        return GraderSettings.from(config());
    }

    private ResultStore store() throws IOException {
        return new ResultStore(settings().resultsDir());
    }

    private GradingRun loadRun() throws IOException {
        ResultStore store = store();
        Path dir = runId != null ? store.resolveRun(runId)
                : store.latestRun().orElseThrow(() -> new IOException(
                        "No saved runs in " + store.root().toAbsolutePath() + ". Grade first with 'grade run'."));
        return store.load(dir);
    }

    private ClassAnalytics analytics(GradingRun run) throws IOException {
        if (section != null && run.students().stream().noneMatch(s -> s.section().equalsIgnoreCase(section))) {
            throw new IllegalArgumentException("No students in section '" + section + "'. Sections in this run: "
                    + run.sections());
        }
        return ClassAnalytics.compute(run.students(), section, settings().analytics());
    }

    private static String value(String[] args, int index, String option) {
        if (index >= args.length || args[index].startsWith("-")) {
            throw new UsageException(option + " needs a value");
        }
        return args[index];
    }

    private static final class UsageException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        UsageException(String message) {
            super(message);
        }
    }

    /** Prints pipeline progress as it happens. */
    private final class ConsoleListener implements PipelineListener {
        private String stage = "";

        @Override
        public synchronized void stage(String name) {
            stage = name;
            out.println();
            out.println("== " + name);
        }

        @Override
        public synchronized void progress(int done, int total, String message) {
            if (stage.startsWith("Arranging")) {
                out.printf("  [%d/%d] %s%n", done, total, message);
            }
        }

        @Override
        public synchronized void log(String message) {
            out.println("  " + message);
        }

        @Override
        public synchronized void warn(String message) {
            out.println("  WARNING: " + message);
        }

        @Override
        public synchronized void graded(StudentResult result, int done, int total) {
            out.print("  ");
            report.studentLine(result, done, total, verbose);
        }
    }

    /** Numbered menu over the same commands, re-prompting on bad input. */
    private final class Menu {
        private final Scanner in = new Scanner(System.in);

        int loop() {
            out.println("Java Auto-Grader - Grading Engine");
            while (true) {
                printStatus();
                out.println();
                out.println("  1) Grade all submissions");
                out.println("  2) Class overview");
                out.println("  3) Question analytics");
                out.println("  4) Ranking");
                out.println("  5) Look up a student");
                out.println("  6) Filter by section" + (section == null ? "" : " (now: " + section + ")"));
                out.println("  7) Change submissions / testers folder");
                out.println("  8) Export marks sheet (CSV)");
                out.println("  9) Open the GUI");
                out.println("  0) Exit");
                String choice = ask("Choose", "1");
                if (choice == null || choice.equals("0") || choice.equalsIgnoreCase("q")) {
                    return 0;
                }
                try {
                    switch (choice) {
                        case "1" -> runPipeline();
                        case "2" -> showReport(loadRun());
                        case "3" -> report.questions(analytics(loadRun()));
                        case "4" -> report.standings(analytics(loadRun()));
                        case "5" -> {
                            String user = ask("Username (or part of it)", null);
                            if (user != null && !user.isBlank()) {
                                showStudent(loadRun(), user.trim());
                            }
                        }
                        case "6" -> chooseSection();
                        case "7" -> chooseFolders();
                        case "8" -> {
                            String file = ask("Save marks sheet as", "output/marks.csv");
                            if (file != null) {
                                export(loadRun(), Path.of(file));
                            }
                        }
                        case "9" -> {
                            openGui();
                            out.println("GUI opened in a new window. It stays open after you exit the menu.");
                        }
                        default -> err.println("Please enter a number from 0 to 9.");
                    }
                } catch (IOException | IllegalStateException | IllegalArgumentException e) {
                    err.println("Error: " + e.getMessage());
                }
                ask("Press Enter to continue", "");
            }
        }

        private void printStatus() {
            out.println();
            try {
                AppConfig config = config();
                Path subs = config.submissionsDir();
                out.printf("  Submissions : %s%s%n", subs, describeSubmissions(subs));
                out.printf("  Testers     : %s%n", testers != null ? testers
                        : config.testerSearchDir().resolve(config.testerFolderName()) + " (searched)");
                ResultStore store = store();
                out.printf("  Results     : %s (%s)%n", store.root(),
                        store.latestRun().map(p -> "latest " + p.getFileName()).orElse("no runs yet"));
            } catch (IOException | IllegalStateException e) {
                out.println("  Config problem: " + e.getMessage());
            }
        }

        private String describeSubmissions(Path path) {
            if (Files.isRegularFile(path)) {
                return "  (single archive)";
            }
            if (!Files.isDirectory(path)) {
                return "  (NOT FOUND)";
            }
            try (Stream<Path> files = Files.list(path)) {
                long zips = files.filter(f -> f.toString().toLowerCase(Locale.ROOT).endsWith(".zip")).count();
                return "  (" + zips + " zip file(s))";
            } catch (IOException e) {
                return "";
            }
        }

        private void chooseSection() throws IOException {
            GradingRun run = loadRun();
            out.println("  Sections in run " + run.runId() + ": " + run.sections());
            String answer = ask("Section (blank for all)", "");
            if (answer == null || answer.isBlank()) {
                section = null;
                out.println("  Showing all sections.");
            } else if (run.sections().stream().anyMatch(s -> s.equalsIgnoreCase(answer.trim()))) {
                section = answer.trim();
                out.println("  Analytics now limited to section " + section + ".");
            } else {
                err.println("  No section '" + answer.trim() + "'. Keeping " + (section == null ? "all" : section) + ".");
            }
        }

        private void chooseFolders() {
            String subs = ask("Submissions folder or .zip (blank to keep)", "");
            if (subs != null && !subs.isBlank()) {
                if (Files.exists(Path.of(subs.trim()))) {
                    submissions = subs.trim();
                } else {
                    err.println("  Not found: " + Path.of(subs.trim()).toAbsolutePath());
                }
            }
            String test = ask("Testers folder or .zip (blank to keep)", "");
            if (test != null && !test.isBlank()) {
                if (Files.exists(Path.of(test.trim()))) {
                    testers = test.trim();
                } else {
                    err.println("  Not found: " + Path.of(test.trim()).toAbsolutePath());
                }
            }
        }

        /** Returns the answer, the default for an empty answer, or null at end of input. */
        private String ask(String prompt, String fallback) {
            out.print(fallback == null || fallback.isEmpty() ? prompt + ": " : prompt + " [" + fallback + "]: ");
            out.flush();
            if (!in.hasNextLine()) {
                return null;
            }
            String line = in.nextLine().replace("﻿", "").trim(); // piped input may start with a BOM
            return line.isEmpty() ? fallback : line;
        }
    }
}

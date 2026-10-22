package ui.cli;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.net.SocketException;
import java.net.URI;
import java.nio.channels.UnresolvedAddressException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Scanner;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;
import java.util.stream.Stream;

import analytics.ClassAnalytics;
import analytics.StudentStanding;
import ai.AiReport;
import ai.AiRequest;
import ai.AiReviewService;
import ai.AiTask;
import config.AppConfig;
import grading.GradingRun;
import grading.ResultStore;
import grading.StudentResult;
import pipeline.GraderSettings;
import pipeline.GradingPipeline;
import pipeline.PipelineListener;
import report.scoresheet.ExportPreview;
import report.scoresheet.ScoresheetExporter;
import report.scoresheet.ScoresheetTemplate;
import report.diagnostics.DiagnosticEntry;
import report.diagnostics.DiagnosticsFormatter;
import report.diagnostics.DiagnosticsIO;
import report.diagnostics.RunDiagnostics;
import ui.gui.GraderGui;
import ui.web.WebServer;
import ui.LaunchOptions;

/**
 * Command-line front end for the grading engine.
 *
 * <p>With no arguments it opens an interactive menu; with a command it runs once
 * and exits, which suits scripts ({@code gui} and {@code serve} keep running until closed).
 * Run {@code grade help} for usage.
 */
public final class GraderCli {

    static final String DEFAULT_CONFIG = LaunchOptions.DEFAULT_CONFIG;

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
            "  diagnostics          View saved diagnostics without grading again",
            "  ai-review            Preview optional AI feedback, class review or test ideas for a saved run",
            "  ai-report <file.txt> Reopen a saved AI report after verifying its stored integrity",
            "  export <file.csv>    Write a run's marks sheet to a CSV file",
            "  export-scoresheet <file.csv>  Fill a course scoresheet template from a saved run",
            "  gui                  Open the graphical interface",
            "  serve                Start the local web dashboard (sign in from a browser)",
            "  help                 Show this message",
            "",
            "Options:",
            "  -c, --config <file>       Config file (default " + DEFAULT_CONFIG + ")",
            "  -s, --submissions <path>  Folder of student .zip files, or one .zip containing them",
            "  -t, --testers <path>      Tester folder or .zip (default: search for tester.folder)",
            "  -r, --results <dir>       Where runs are saved (default results.dir in the config)",
            "      --run <id>            Saved run to read (default: the latest)",
            "      --section <name>      Only include this section in analytics",
            "      --student <username>  Exact username for diagnostics or AI student feedback",
            "                           Use --student=<username> when the username begins with '-'",
            "      --details             Include captured evidence text in diagnostics",
            "      --attempt <dir>       Read an attempt's diagnostics directly, without loading config",
            "                           --details and --attempt require diagnostics; --attempt excludes --run",
            "      --mode <mode>         AI task: class (default), student, or tests",
            "      --context-file <file> Optional assessment instructions (UTF-8, at most 32 KiB)",
            "      --generate            Send the AI preview to the configured provider and save its report",
            "      --preview-hash <hash> Refuse generation if the reviewed AI input has changed",
            "                           AI flags require ai-review; default is local preview only",
            "      --template <file.csv> Course export template (fallback: scoresheet.template)",
            "      --check               Preview course export without writing a file",
            "      --overwrite           Allow course export to replace an existing destination",
            "                           --template, --check and --overwrite require export-scoresheet",
            "      --host <address>      Web dashboard address (default web.host, normally 127.0.0.1)",
            "      --port <n>            Web dashboard port, 0 to 65535 (default web.port; 0 picks a free port)",
            "                           --host and --port require serve",
            "  -v, --verbose             Show every sub-question while grading",
            "",
            "Examples:",
            "  grade run",
            "  grade run -s data/student-submission -t data/Tester-Files",
            "  grade student ping.lee.2023",
            "  grade report --section G1",
            "  grade diagnostics --run 20261014-120000 --student ping.lee.2023 --details",
            "  grade diagnostics --attempt output/results/.attempts/<attempt-id>",
            "  grade ai-review --mode class",
            "  grade ai-review --mode student --student ping.lee.2023 --generate",
            "  grade ai-review --mode tests --context-file assessment.txt",
            "  grade export-scoresheet output/course.csv --template course-template.csv --check",
            "  grade export-scoresheet output/course.csv --template course-template.csv",
            "  grade serve --port 8091",
            "",
            "Course export uses the entire selected run; --section only affects analytics.");

    private final PrintStream out;
    private final PrintStream err;
    private final ConsoleReport report;
    private final Consumer<LaunchOptions> guiLauncher;
    private final ServerStarter serverStarter;

    private Path configPath = Path.of(DEFAULT_CONFIG);
    private String submissions;
    private String testers;
    private String results;
    private String runId;
    private String section;
    private boolean verbose;
    private boolean guiOpened;
    private String scoresheetTemplate;
    private boolean scoresheetCheck;
    private boolean scoresheetOverwrite;
    private String diagnosticsStudent;
    private String diagnosticsAttempt;
    private boolean diagnosticsDetails;
    private String aiMode;
    private String aiContextFile;
    private boolean aiGenerate;
    private String aiPreviewHash;
    private String serverHost;
    private Integer serverPort;
    private boolean serverStarted;

    /**
     * Starts the local web dashboard. Injectable so the serve command can be tested without
     * binding a port. A null host or port means "use web.host / web.port from the config".
     */
    @FunctionalInterface
    interface ServerStarter {
        void start(LaunchOptions options, String host, Integer port) throws IOException;
    }

    GraderCli(PrintStream out, PrintStream err) {
        this(out, err, GraderGui::launch);
    }

    // AI-assisted with Codex: the GUI boundary is injectable so option forwarding can be tested headlessly.
    GraderCli(PrintStream out, PrintStream err, Consumer<LaunchOptions> guiLauncher) {
        this(out, err, guiLauncher, webServerStarter(out, err));
    }

    GraderCli(PrintStream out, PrintStream err, Consumer<LaunchOptions> guiLauncher, ServerStarter serverStarter) {
        this.out = out;
        this.err = err;
        this.report = new ConsoleReport(out);
        this.guiLauncher = guiLauncher;
        this.serverStarter = Objects.requireNonNull(serverStarter, "serverStarter");
    }

    public static void main(String[] args) {
        GraderCli cli = new GraderCli(System.out, System.err);
        int code = cli.execute(args);
        if (code != 0 || !cli.keepsJvmAlive()) {
            System.exit(code);
        }
        // otherwise the Swing window or the web server's dispatcher thread keeps the JVM alive
    }

    /** True once a GUI window or the web dashboard was started, so main must not call System.exit. */
    boolean keepsJvmAlive() {
        return guiOpened || serverStarted;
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
                    case "--template" -> scoresheetTemplate = value(args, ++i, arg);
                    case "--check" -> scoresheetCheck = true;
                    case "--overwrite" -> scoresheetOverwrite = true;
                    case "--student" -> diagnosticsStudent = value(args, ++i, arg);
                    case "--attempt" -> diagnosticsAttempt = value(args, ++i, arg);
                    case "--details" -> diagnosticsDetails = true;
                    case "--mode" -> aiMode = value(args, ++i, arg);
                    case "--context-file" -> aiContextFile = value(args, ++i, arg);
                    case "--generate" -> aiGenerate = true;
                    case "--preview-hash" -> aiPreviewHash = value(args, ++i, arg);
                    case "--host" -> serverHost = value(args, ++i, arg);
                    case "--port" -> serverPort = port(value(args, ++i, arg));
                    case "-v", "--verbose" -> verbose = true;
                    case "-h", "--help" -> positional.add(0, "help");
                    default -> {
                        if (arg.startsWith("--student=")) {
                            diagnosticsStudent = arg.substring("--student=".length());
                            if (diagnosticsStudent.isBlank()) {
                                throw new UsageException("--student needs a nonblank exact username");
                            }
                            break;
                        }
                        if (arg.startsWith("-")) {
                            throw new UsageException("Unknown option " + arg);
                        }
                        positional.add(arg);
                    }
                }
            }
            String command = positional.isEmpty() ? "menu" : positional.get(0).toLowerCase(Locale.ROOT);
            List<String> rest = positional.isEmpty() ? List.of() : positional.subList(1, positional.size());
            if (!command.equals("export-scoresheet")
                    && (scoresheetTemplate != null || scoresheetCheck || scoresheetOverwrite)) {
                throw new UsageException("--template, --check and --overwrite are only valid with export-scoresheet");
            }
            if (!command.equals("diagnostics")
                    && (diagnosticsAttempt != null || diagnosticsDetails)) {
                throw new UsageException("--attempt and --details are only valid with diagnostics");
            }
            if (!command.equals("diagnostics") && !command.equals("ai-review") && diagnosticsStudent != null) {
                throw new UsageException("--student is only valid with diagnostics or ai-review");
            }
            if (!command.equals("ai-review")
                    && (aiMode != null || aiContextFile != null || aiGenerate || aiPreviewHash != null)) {
                throw new UsageException("--mode, --context-file, --generate and --preview-hash require ai-review");
            }
            if (diagnosticsAttempt != null && runId != null) {
                throw new UsageException("--attempt and --run cannot be used together");
            }
            if (!command.equals("serve") && (serverHost != null || serverPort != null)) {
                throw new UsageException("--host and --port are only valid with serve");
            }
            if (serverHost != null && serverHost.isBlank()) {
                throw new UsageException("--host needs a host name or address, e.g. 127.0.0.1");
            }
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
            case "diagnostics":
                if (!rest.isEmpty()) {
                    throw new UsageException("diagnostics accepts --run <id> or --attempt <dir>, not positional arguments");
                }
                showDiagnostics();
                return 0;
            case "ai-review":
                if (!rest.isEmpty()) {
                    throw new UsageException("ai-review accepts named options, not positional arguments");
                }
                return reviewWithAi();
            case "ai-report":
                if (rest.size() != 1) {
                    throw new UsageException("ai-report needs one saved report.txt path");
                }
                out.println(AiReviewService.loadReport(Path.of(rest.get(0))));
                return 0;
            case "export":
                if (rest.isEmpty()) {
                    throw new UsageException("export needs a file name, e.g. grade export marks.csv");
                }
                export(loadRun(), Path.of(rest.get(0)));
                return 0;
            case "export-scoresheet":
                if (rest.size() != 1 || rest.get(0).isBlank()) {
                    throw new UsageException("export-scoresheet needs one output file, e.g. "
                            + "grade export-scoresheet output/course.csv --template course-template.csv");
                }
                return exportScoresheet(Path.of(rest.get(0)), scoresheetTemplate,
                        scoresheetCheck, scoresheetOverwrite);
            case "gui":
                if (!rest.isEmpty()) { throw new UsageException("gui accepts named options; use --config <file>"); }
                openGui();
                return 0;
            case "serve":
                if (!rest.isEmpty()) {
                    throw new UsageException("serve accepts named options; use --port <n>");
                }
                startServer();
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
        ClassAnalytics completedAnalytics = analytics(result.run(), result.settings());
        report.overview(completedAnalytics, result.run());
        report.questions(completedAnalytics);
        out.println();
        out.println("Saved to " + result.savedTo().toAbsolutePath());
        out.println("Next: 'grade student <username>' for a breakdown, 'grade ranking', or 'grade gui'.");
    }

    private void showReport(GradingRun run) throws IOException {
        report.overview(analytics(run), run);
    }

    // AI-assisted with Codex: previews are local; only an explicit generate flag invokes the provider.
    private int reviewWithAi() throws IOException {
        if (section != null) {
            throw new UsageException("ai-review does not accept --section; class and test reviews use the entire run");
        }
        AiTask task;
        try {
            task = AiTask.parse(aiMode == null ? "class" : aiMode);
        } catch (IllegalArgumentException e) {
            throw new UsageException("AI mode must be class, student or tests");
        }
        if (task == AiTask.STUDENT_FEEDBACK && (diagnosticsStudent == null || diagnosticsStudent.isBlank())) {
            throw new UsageException("--mode student needs --student <exact username>");
        }
        if (task != AiTask.STUDENT_FEEDBACK && diagnosticsStudent != null) {
            throw new UsageException("--student requires --mode student for AI feedback");
        }
        if (aiPreviewHash != null && (!aiGenerate || !aiPreviewHash.matches("[0-9a-fA-F]{64}"))) {
            throw new UsageException("--preview-hash requires --generate and a SHA-256 hash from a preview");
        }
        String context = "";
        if (aiContextFile != null) {
            try (var input = Files.newInputStream(Path.of(aiContextFile))) {
                byte[] bytes = input.readNBytes(32 * 1024 + 1);
                if (bytes.length > 32 * 1024) {
                    throw new UsageException("Assessment context file exceeds 32 KiB");
                }
                context = new String(bytes, StandardCharsets.UTF_8);
            }
        }
        AppConfig configuration = config();
        ResultStore resultStore = new ResultStore(GraderSettings.from(configuration).resultsDir());
        Path selectedRun = runDirectory(resultStore);
        AiReviewService service = new AiReviewService(configuration);
        AiRequest request = service.preview(selectedRun, task, diagnosticsStudent, context);
        if (aiPreviewHash != null && !aiPreviewHash.equalsIgnoreCase(request.inputHash())) {
            throw new IOException("AI evidence changed after the preview. Preview again before generating.");
        }
        out.println(service.status());
        if (!aiGenerate) {
            out.println(request.previewText());
            out.println("Input hash: " + request.inputHash());
            out.println("Local preview only. Use --generate to send this input to the configured AI provider.");
            return 0;
        }
        AiReport generated = service.generate(request);
        Path saved = service.save(selectedRun, request, generated);
        out.println(generated.text());
        out.println("Saved AI report: " + saved.toAbsolutePath().normalize());
        return 0;
    }

    // AI-assisted with Codex: inspect immutable saved evidence independently of grading and current inputs.
    private void showDiagnostics() throws IOException {
        if (diagnosticsStudent != null && diagnosticsStudent.isBlank()) {
            throw new UsageException("--student needs a nonblank exact username");
        }
        if (diagnosticsAttempt != null && diagnosticsAttempt.isBlank()) {
            throw new UsageException("--attempt needs a nonblank diagnostics folder");
        }
        Path folder;
        RunDiagnostics diagnostics;
        if (diagnosticsAttempt != null) {
            folder = Path.of(diagnosticsAttempt);
            diagnostics = DiagnosticsIO.read(folder);
        } else {
            ResultStore store = store();
            folder = runDirectory(store);
            diagnostics = store.loadDiagnostics(folder);
        }
        out.println("Diagnostics folder: " + folder.toAbsolutePath().normalize());
        if (section != null) {
            out.println("--section only affects analytics; use --student to filter diagnostics.");
        }
        java.util.function.Predicate<DiagnosticEntry> include = entry -> diagnosticsStudent == null
                || entry.student().equalsIgnoreCase(diagnosticsStudent);
        if (diagnosticsStudent != null) {
            out.println("Student filter (exact username): " + diagnosticsStudent);
        }
        out.print(DiagnosticsFormatter.format(diagnostics, include));
        if (diagnosticsStudent != null && diagnostics.entries().stream().noneMatch(include)) {
            out.println("No diagnostic records match this username. This does not establish that the student was issue-free.");
        }
        if (diagnosticsDetails) {
            for (int i = 0; i < diagnostics.entries().size(); i++) {
                DiagnosticEntry entry = diagnostics.entries().get(i);
                if (include.test(entry)) {
                    out.println("\nCaptured details for record " + (i + 1) + ":");
                    out.print(DiagnosticsFormatter.entryDetails(entry));
                }
            }
        }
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
        guiLauncher.accept(launchOptions());
        guiOpened = true;
    }

    /** Starts the web dashboard once; the server (not this class) reads the config and binds the port. */
    private void startServer() throws IOException {
        if (serverStarted) {
            out.println("The web dashboard is already running; its address is shown above.");
            return;
        }
        try {
            serverStarter.start(launchOptions(), serverHost, serverPort);
        } catch (IOException e) {
            throw startFailure(e);
        } catch (UncheckedIOException e) {
            throw startFailure(e.getCause());
        } catch (UnresolvedAddressException e) { // an IllegalArgumentException with no message
            throw new IOException("Could not start the web dashboard: cannot resolve the host "
                    + (serverHost == null ? "set in web.host" : "'" + serverHost + "'")
                    + ". Use an address such as 127.0.0.1 with --host or web.host.", e);
        }
        serverStarted = true;
    }

    /** Adds a --port hint to network failures such as a port already in use; other failures pass through. */
    private static IOException startFailure(IOException e) {
        if (!causedBy(e, SocketException.class)) {
            return e;
        }
        return new IOException("Could not start the web dashboard: "
                + Objects.toString(e.getMessage(), e.getClass().getSimpleName())
                + ". If the port is in use (perhaps by a dashboard that is already running), "
                + "choose another with --port <n>, or --port 0 for any free port; also check --host.", e);
    }

    private static boolean causedBy(Throwable error, Class<? extends Throwable> type) {
        Throwable t = error;
        for (int depth = 0; t != null && depth < 16; depth++, t = t.getCause()) { // bounded: chains can loop
            if (type.isInstance(t)) {
                return true;
            }
        }
        return false;
    }

    /** The real starter: binds the server, then tells the operator where it is and how to stop it. */
    private static ServerStarter webServerStarter(PrintStream out, PrintStream err) {
        return (options, host, port) -> {
            WebServer server = WebServer.start(options, host, port);
            URI address = server.address();
            out.println("Web dashboard running at " + address);
            if (!isLoopbackHost(address.getHost())) {
                err.println("Warning: the dashboard is reachable from other computers over plain HTTP. "
                        + "Use --host 127.0.0.1 to keep it on this machine.");
            }
            out.println("Open that address in a browser and sign in. Press Ctrl+C to stop the server.");
        };
    }

    /** True for addresses that only this machine can reach (127.x.x.x, ::1 and localhost). */
    static boolean isLoopbackHost(String host) {
        if (host == null) {
            return false;
        }
        String name = host.trim().toLowerCase(Locale.ROOT);
        if (name.startsWith("[") && name.endsWith("]")) {
            name = name.substring(1, name.length() - 1);
        }
        return name.equals("localhost") || name.matches("127(\\.[0-9]{1,3}){3}") || name.equals("::1")
                || name.equals("0:0:0:0:0:0:0:1");
    }

    private LaunchOptions launchOptions() {
        return new LaunchOptions(configPath, submissions == null ? null : Path.of(submissions),
                testers == null ? null : Path.of(testers), results == null ? null : Path.of(results),
                runId, section);
    }

    private void export(GradingRun run, Path file) throws IOException {
        store().writeScores(run, file);
        out.println("Marks sheet for run " + run.runId() + " written to " + file.toAbsolutePath());
    }

    // AI-assisted with Codex: preview a separate course export without changing saved-run files.
    private int exportScoresheet(Path destination, String templateOption, boolean checkOnly,
            boolean replaceExisting) throws IOException {
        PreparedScoresheet prepared = prepareScoresheet(templateOption);
        printScoresheetPreview(prepared.preview());
        if (!prepared.preview().canExport()) {
            err.println("Course scoresheet export blocked by conflicts; no file was written.");
            return 1;
        }
        if (checkOnly) {
            out.println("Course scoresheet content check passed; no file was written.");
            return 0;
        }
        writeScoresheet(prepared, destination, replaceExisting);
        return 0;
    }

    // AI-assisted with Codex: resolve the selected saved run and protect both history locations.
    private PreparedScoresheet prepareScoresheet(String templateOption) throws IOException {
        AppConfig config = config();
        String template = templateOption != null ? templateOption : config.optional("scoresheet.template", "");
        if (template.isBlank()) {
            throw new UsageException("Course export needs --template <file.csv> or scoresheet.template in the config");
        }
        ResultStore store = new ResultStore(GraderSettings.from(config).resultsDir());
        Path selectedRun = runDirectory(store);
        GradingRun run = store.load(selectedRun);
        ExportPreview preview = new ScoresheetExporter().preview(run, ScoresheetTemplate.load(Path.of(template)));
        return new PreparedScoresheet(preview, List.of(store.root(), selectedRun));
    }

    // AI-assisted with Codex: show every proposed mark change before the export is written.
    private void printScoresheetPreview(ExportPreview preview) {
        out.println("Course scoresheet preview for run " + preview.runId());
        out.println("Template: " + preview.source());
        out.println("Scope: entire selected run (all sections); --section only affects analytics.");
        out.printf("Template rows: %d | matched: %d | changes: %d%n",
                preview.rowCount(), preview.matchedCount(), preview.changes().size());
        for (ExportPreview.Change change : preview.changes()) {
            out.printf("  Row %d %s: %s -> %s%n", change.rowNumber(), visibleCell(change.username()),
                    visibleCell(change.before()), visibleCell(change.after()));
        }
        preview.warnings().forEach(warning -> out.println("Warning: " + warning));
        preview.conflicts().forEach(conflict -> err.println("Conflict: " + conflict));
    }

    // AI-assisted with Codex: require explicit replacement and report success only after writing.
    private void writeScoresheet(PreparedScoresheet prepared, Path destination, boolean replaceExisting)
            throws IOException {
        new ScoresheetExporter().write(prepared.preview(), destination, prepared.protectedDirectories(), replaceExisting);
        out.println("Course scoresheet for run " + prepared.preview().runId() + " written to "
                + destination.toAbsolutePath());
    }

    private static String visibleCell(String value) {
        return value.isEmpty() ? "(blank)" : "\"" + value.replace("\\", "\\\\")
                .replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t")
                .replace("\"", "\\\"") + "\"";
    }

    private record PreparedScoresheet(ExportPreview preview, List<Path> protectedDirectories) {
    }

    // ---------------------------------------------------------------- helpers

    private AppConfig config() throws IOException {
        return launchOptions().loadConfig();
    }

    private GraderSettings settings() throws IOException {
        return GraderSettings.from(config());
    }

    private ResultStore store() throws IOException {
        return new ResultStore(settings().resultsDir());
    }

    private GradingRun loadRun() throws IOException {
        ResultStore store = store();
        return store.load(runDirectory(store));
    }

    private Path runDirectory(ResultStore store) throws IOException {
        return runId != null ? store.resolveRun(runId)
                : store.latestRun().orElseThrow(() -> new IOException(
                        "No saved runs in " + store.root().toAbsolutePath() + ". Grade first with 'grade run'."));
    }

    private ClassAnalytics analytics(GradingRun run) throws IOException {
        return analytics(run, settings());
    }

    private ClassAnalytics analytics(GradingRun run, GraderSettings settings) {
        if (section != null && run.students().stream().noneMatch(s -> s.section().equalsIgnoreCase(section))) {
            throw new IllegalArgumentException("No students in section '" + section + "'. Sections in this run: "
                    + run.sections());
        }
        return ClassAnalytics.compute(run.students(), section, settings.analytics());
    }

    private static String value(String[] args, int index, String option) {
        if (index >= args.length || args[index].startsWith("-")) {
            throw new UsageException(option + " needs a value");
        }
        return args[index];
    }

    /** Parses a TCP port; 0 asks the operating system for any free port. */
    private static Integer port(String text) {
        if (!text.matches("[0-9]{1,5}") || Integer.parseInt(text) > 65535) {
            throw new UsageException("--port needs a whole number from 0 to 65535");
        }
        return Integer.valueOf(text);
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
                out.println(" 10) Export course scoresheet (CSV)");
                out.println(" 11) View saved diagnostics");
                out.println(" 12) Start the web dashboard" + (serverStarted ? " (running)" : ""));
                out.println("  0) Exit");
                String choice = ask("Choose", "1");
                if (choice == null || choice.equals("0") || choice.equalsIgnoreCase("q")) {
                    if (serverStarted) {
                        out.println("The web dashboard is still running. Press Ctrl+C to stop it.");
                    }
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
                        case "10" -> exportCourseScoresheet();
                        case "11" -> showDiagnostics();
                        case "12" -> {
                            boolean wasRunning = serverStarted;
                            startServer();
                            if (!wasRunning) {
                                out.println("It keeps running after you exit the menu.");
                            }
                        }
                        default -> err.println("Please enter a number from 0 to 12.");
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

        // AI-assisted with Codex: keep course export separate and confirm after reviewing changes.
        private void exportCourseScoresheet() throws IOException {
            String template = ask("Course scoresheet template", config().optional("scoresheet.template", ""));
            if (template == null) {
                return;
            }
            String file = ask("Save course scoresheet as", "output/course-scoresheet.csv");
            if (file == null) {
                return;
            }
            PreparedScoresheet prepared = prepareScoresheet(template);
            printScoresheetPreview(prepared.preview());
            if (!prepared.preview().canExport()) {
                err.println("Course scoresheet export blocked by conflicts; no file was written.");
                return;
            }
            Path destination = Path.of(file);
            boolean replacing = Files.exists(destination);
            String answer = ask((replacing ? "Replace existing file " : "Write course scoresheet to ")
                    + destination.toAbsolutePath() + "? (yes/no)", "no");
            if (!"yes".equalsIgnoreCase(answer)) {
                out.println("Course scoresheet export cancelled; no file was written.");
                return;
            }
            writeScoresheet(prepared, destination, replacing);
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

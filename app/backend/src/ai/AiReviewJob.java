package ai;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import config.AppConfig;
import grader.GraderSettings;
import marking.ResultStore;

/*
 * Runs one AI review request in a separate JVM for the Javelit interface.
 * The first argument is the config file; the rest are named options:
 *
 *   preview (local only)  [--run <id or folder>] [--mode class|student|tests]
 *                         [--student <username> | --student=<username>] [--context-file <file>]
 *   generate              the preview options plus --generate --preview-hash <hash from the preview>
 *   reopen a report       --report <report.txt>
 *
 * Without --run the latest saved run is used. Exit codes: 0 success, 1 failure, 2 invalid arguments.
 */
public final class AiReviewJob {

    public static final String HASH_PREFIX = "Input hash: ";
    private static final int MAX_CONTEXT_BYTES = 32 * 1024;

    private AiReviewJob() {
    }

    public static void main(String[] args) {
        int code = execute(args, System.out, System.err);
        if (code != 0) {
            System.exit(code);
        }
    }

    public static int execute(String[] args, PrintStream out, PrintStream err) {
        try {
            Options options = Options.parse(args);
            if (options.report != null) {
                out.println(AiReviewService.loadReport(Path.of(options.report)));
            } else {
                review(options, out);
            }
            return 0;
        } catch (UsageException e) {
            err.println("Error: " + e.getMessage());
            return 2;
        } catch (IOException | IllegalStateException | IllegalArgumentException e) {
            err.println("Error: " + e.getMessage());
            return 1;
        }
    }

    // Previews are local; only an explicit --generate sends the reviewed input to the provider.
    private static void review(Options options, PrintStream out) throws IOException {
        AiTask task;
        try {
            task = AiTask.parse(options.mode == null ? "class" : options.mode);
        } catch (IllegalArgumentException e) {
            throw new UsageException("AI mode must be class, student or tests");
        }
        if (task == AiTask.STUDENT_FEEDBACK && options.student == null) {
            throw new UsageException("--mode student needs --student <exact username>");
        }
        if (task != AiTask.STUDENT_FEEDBACK && options.student != null) {
            throw new UsageException("--student requires --mode student");
        }
        if (options.previewHash != null && (!options.generate || !options.previewHash.matches("[0-9a-fA-F]{64}"))) {
            throw new UsageException("--preview-hash requires --generate and a SHA-256 hash from a preview");
        }
        String context = options.contextFile == null ? "" : readContext(Path.of(options.contextFile));

        AppConfig config = loadConfig(options.config);
        ResultStore store = new ResultStore(GraderSettings.from(config).resultsDir());
        Path run = selectRun(store, options.run);
        AiReviewService service = new AiReviewService(config);
        AiRequest request = service.preview(run, task, options.student, context);
        if (options.previewHash != null && !options.previewHash.equalsIgnoreCase(request.inputHash())) {
            throw new IOException("AI evidence changed after the preview. Preview again before generating.");
        }
        out.println(service.status());
        if (!options.generate) {
            out.println(request.previewText());
            out.println(HASH_PREFIX + request.inputHash());
            out.println("Local preview only. Nothing has been sent to the AI provider.");
            return;
        }
        AiReport generated = service.generate(request);
        Path saved = service.save(run, request, generated);
        out.println(generated.text());
        out.println("Saved AI report: " + saved.toAbsolutePath().normalize());
    }

    private static String readContext(Path file) throws IOException {
        try (InputStream input = Files.newInputStream(file)) {
            byte[] bytes = input.readNBytes(MAX_CONTEXT_BYTES + 1);
            if (bytes.length > MAX_CONTEXT_BYTES) {
                throw new UsageException("Assessment context file exceeds 32 KiB");
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private static AppConfig loadConfig(String file) throws IOException {
        Path path = Path.of(file);
        if (!Files.isRegularFile(path)) {
            throw new IOException("Config file not found: " + path.toAbsolutePath());
        }
        return AppConfig.load(path);
    }

    private static Path selectRun(ResultStore store, String run) throws IOException {
        if (run != null) {
            return store.resolveRun(run);
        }
        var latest = store.latestRun();
        if (latest.isEmpty()) {
            throw new IOException("No saved runs in " + store.root().toAbsolutePath() + ". Grade a batch first.");
        }
        return latest.get();
    }

    /* The parsed command line. Null means the option was not given. */
    private static final class Options {
        private String config;
        private String run;
        private String mode;
        private String student;
        private String contextFile;
        private boolean generate;
        private String previewHash;
        private String report;

        static Options parse(String[] args) {
            if (args.length == 0 || args[0].startsWith("-")) {
                throw new UsageException("The first argument must be the config file");
            }
            Options options = new Options();
            options.config = args[0];
            for (int i = 1; i < args.length; i++) {
                String arg = args[i];
                switch (arg) {
                    case "--run" -> options.run = value(args, ++i, arg);
                    case "--mode" -> options.mode = value(args, ++i, arg);
                    case "--student" -> options.student = value(args, ++i, arg);
                    case "--context-file" -> options.contextFile = value(args, ++i, arg);
                    case "--generate" -> options.generate = true;
                    case "--preview-hash" -> options.previewHash = value(args, ++i, arg);
                    case "--report" -> options.report = value(args, ++i, arg);
                    default -> {
                        if (!arg.startsWith("--student=")) {
                            throw new UsageException(arg.startsWith("-") ? "Unknown option " + arg
                                    : "Unexpected argument " + arg);
                        }
                        // The = form keeps usernames that begin with '-' from looking like options.
                        options.student = arg.substring("--student=".length());
                        if (options.student.isBlank()) {
                            throw new UsageException("--student needs a nonblank exact username");
                        }
                    }
                }
            }
            if (options.report != null && (options.run != null || options.mode != null || options.student != null
                    || options.contextFile != null || options.generate || options.previewHash != null)) {
                throw new UsageException("--report reopens a saved report and takes no review options");
            }
            return options;
        }

        private static String value(String[] args, int index, String option) {
            if (index >= args.length || args[index].startsWith("-")) {
                throw new UsageException(option + " needs a value");
            }
            return args[index];
        }
    }

    private static final class UsageException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        UsageException(String message) {
            super(message);
        }
    }
}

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
 *   preview (local only)  [--run <id or folder>] [--mode class|student]
 *                         [--student <username> --question <name>] [--context-file <file>]
 *                         Student and question also accept --option=value for names starting with '-'.
 *   generate              the same options plus --generate
 *                         Optional: --preview-hash <Preview hash> checks a prior CLI preview.
 *
 * A preview prints an Input hash (task data and prompt version) and a Preview hash, which also
 * binds the provider, model and output budget. When supplied, that hash must still match.
 * The frontend uses --generate directly to prepare input and generate in one process.
 * Without --run the latest saved run is used. Exit codes: 0 success, 1 failure, 2 invalid arguments.
 */
public final class AiReviewJob {

    public static final String INPUT_HASH_PREFIX = "Input hash: ";
    public static final String PREVIEW_HASH_PREFIX = "Preview hash: ";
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
            review(Options.parse(args), out);
            return 0;
        } catch (UsageException e) {
            err.println("Error: " + e.getMessage());
            return 2;
        } catch (IOException | IllegalStateException | IllegalArgumentException e) {
            err.println("Error: " + e.getMessage());
            return 1;
        }
    }

    // Previews are local; an explicit --generate prepares and sends the selected input.
    private static void review(Options options, PrintStream out) throws IOException {
        AiTask task;
        try {
            task = AiTask.parse(options.mode == null ? "class" : options.mode);
        } catch (IllegalArgumentException e) {
            throw new UsageException("AI mode must be class or student");
        }
        if (!AiTask.available().contains(task)) {
            throw new UsageException("AI mode must be class or student; Test ideas is no longer available");
        }
        if (task == AiTask.STUDENT_FEEDBACK && (options.student == null || options.student.isBlank())) {
            throw new UsageException("--mode student needs --student <exact username>");
        }
        if (task != AiTask.STUDENT_FEEDBACK && options.student != null) {
            throw new UsageException("--student requires --mode student");
        }
        if (task == AiTask.STUDENT_FEEDBACK && (options.question == null || options.question.isBlank())) {
            throw new UsageException("--mode student needs --question <name>, e.g. Q1");
        }
        if (task != AiTask.STUDENT_FEEDBACK && options.question != null) {
            throw new UsageException("--question requires --mode student");
        }
        if (options.previewHash != null && (!options.generate || !options.previewHash.matches("[0-9a-fA-F]{64}"))) {
            throw new UsageException("--preview-hash requires --generate and a SHA-256 hash from a preview");
        }
        String context = options.contextFile == null ? "" : readContext(Path.of(options.contextFile));

        AppConfig config = loadConfig(options.config);
        ResultStore store = new ResultStore(GraderSettings.from(config).resultsDir());
        Path run = selectRun(store, options.run);
        AiReviewService service = new AiReviewService(config);
        AiRequest request = service.preview(run, task, options.student, options.question, context);
        if (options.previewHash != null && !options.previewHash.equalsIgnoreCase(service.previewHash(request))) {
            throw new IOException("AI evidence or provider settings changed after the preview. "
                    + "Preview again before generating.");
        }
        out.println(service.status());
        if (!options.generate) {
            out.println(request.previewText());
            out.println(INPUT_HASH_PREFIX + request.inputHash());
            out.println(PREVIEW_HASH_PREFIX + service.previewHash(request));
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
        private String question;
        private String contextFile;
        private boolean generate;
        private String previewHash;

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
                    case "--question" -> options.question = value(args, ++i, arg);
                    case "--context-file" -> options.contextFile = value(args, ++i, arg);
                    case "--generate" -> options.generate = true;
                    case "--preview-hash" -> options.previewHash = value(args, ++i, arg);
                    default -> {
                        if (arg.startsWith("--question=")) {
                            options.question = arg.substring("--question=".length());
                            if (options.question.isBlank()) {
                                throw new UsageException("--question needs a nonblank question name");
                            }
                            break;
                        }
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

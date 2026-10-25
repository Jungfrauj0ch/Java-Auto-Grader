
//DEPS io.javelit:javelit:0.89.0

import com.sun.net.httpserver.HttpServer;
import io.javelit.components.media.FileUploaderComponent.MultipleFiles;
import io.javelit.core.*;
import io.javelit.datastructure.TypedMap;

import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public final class App {

    private static final Path ROOT = Path.of("").toAbsolutePath();
    private static final Path CLASSES = ROOT.resolve("app/backend/classes");
    private static final Path CONFIG = ROOT.resolve("app/backend/config/app.properties");

    private static final String TESTER_FOLDER = "Tester-Files";
    private static final AtomicReference<byte[]> LATEST_CSV = new AtomicReference<>(new byte[0]);
    // Folder of the latest plagiarism report, served at /plagiarism/.
    private static final AtomicReference<Path> LATEST_REPORT = new AtomicReference<>();

    private static HttpServer downloadServer;

    private App() {
    }

    public static void main(String[] args) {

        Jt.title("Java Auto-Grader").use();

        var columns = Jt.columns(2).use();

        Jt.header("Student Submissions").use(columns.col(0));
        List<JtUploadedFile> submissions = remember(
                "submissions",
                Jt.fileUploader("Upload student submissions")
                        .acceptMultipleFiles(MultipleFiles.DIRECTORY)
                        .use(columns.col(0)));

        Jt.header("Tester Files").use(columns.col(1));
        List<JtUploadedFile> testers = remember(
                "testers",
                Jt.fileUploader("Upload tester files")
                        .acceptMultipleFiles(MultipleFiles.DIRECTORY)
                        .use(columns.col(1)));

        Jt.divider("grading-divider").use();
        Jt.header("Grading Results").use();

        boolean checkPlagiarism = Jt.toggle("Check for plagiarism")
                .value(true)
                .help("After grading, compare every pair of students' code for each question.")
                .use();

        if (Jt.button("Run Batch Grading").use()) {
            // Shows a spinner with the current step, so it is clear the click was received.
            JtContainer progress = Jt.empty().use();
            try {
                grade(submissions, testers, checkPlagiarism, progress);
            } finally {
                Jt.html("").use(progress);
            }
        }
    }

    // Replaces the progress placeholder with a spinner and a short message.
    private static void showBusy(JtContainer progress, String message) {
        Jt.html("""
                <div class="busy"><span class="spinner"></span><span>%s</span></div>
                <style>
                  .busy { display: flex; align-items: center; gap: 12px; padding: 12px 16px;
                          border-radius: 8px; background: rgba(47, 95, 208, 0.08); font-size: 15px; }
                  .spinner { flex: none; width: 18px; height: 18px; border-radius: 50%%;
                             border: 3px solid rgba(47, 95, 208, 0.25); border-top-color: #2f5fd0;
                             animation: spin 0.8s linear infinite; }
                  @keyframes spin { to { transform: rotate(360deg); } }
                </style>
                """.formatted(message)).use(progress);
    }

    private static List<JtUploadedFile> remember(
            String key, List<JtUploadedFile> uploaded) {

        TypedMap cache = Jt.cache();

        if (uploaded != null && !uploaded.isEmpty()) {
            cache.put(key, List.copyOf(uploaded));
        }

        Object cached = cache.get(key);

        if (cached instanceof List<?> files) {
            List<JtUploadedFile> result = new ArrayList<>();

            for (Object file : files) {
                if (file instanceof JtUploadedFile uploadedFile) {
                    result.add(uploadedFile);
                }
            }

            return result;
        }

        return List.of();
    }

    private static void grade(
            List<JtUploadedFile> submissions,
            List<JtUploadedFile> testers,
            boolean checkPlagiarism,
            JtContainer progress) {

        if (submissions.isEmpty()) {
            Jt.warning("Upload student submissions first.").use();
            return;
        }
        if (testers.isEmpty()) {
            Jt.warning("Upload tester files first.").use();
            return;
        }

        Path run = null;
        try {
            String testerSuffix = configuredTesterSuffix();
            if (!containsTesterSource(testers, testerSuffix)) {
                Jt.warning("Upload the correct tester folders").use();
                return;
            }

            showBusy(progress, "Preparing the uploaded files…");
            run = Files.createTempDirectory("autograder-ui-");

            Path submissionDir = Files.createDirectories(run.resolve("submissions"));
            Path testerDir = Files.createDirectories(
                    run.resolve("testers").resolve(TESTER_FOLDER));

            saveFiles(submissions, submissionDir);
            saveFiles(testers, testerDir);

            compileBackend();

            showBusy(progress, "Grading " + countZips(submissions)
                    + " submission(s)… this can take a minute.");
            Path resultsDir = run.resolve("results");
            String log = runBackend(submissionDir, testerDir, resultsDir, run);

            Path scores = findScores(resultsDir);
            String csv = Files.readString(scores, StandardCharsets.UTF_8);

            Jt.success("Grading completed.").use();
            // Keep about three student rows visible; scroll to see the rest.
            var resultsTable = Jt.container().height(200).border(false).use();
            Jt.table(scoresTable(csv)).use(resultsTable);
            Jt.html(downloadLink(csv)).use();

            // Runs before the finally block below deletes the arranged submissions.
            if (checkPlagiarism) {
                showBusy(progress, "Checking for plagiarism…");
                showPlagiarism(run);
            }

            Jt.subheader("Backend Output").use();
            Jt.code(log).use();

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Jt.error("Grading interrupted.").use();

        } catch (BackendFailure e) {
            Jt.error(e.getMessage()).use();
            Jt.subheader("Technical details").use();
            Jt.code(e.log).use();

        } catch (IOException e) {
            Jt.error("Grading failed: " + e.getMessage()).use();
        } finally {
            if (run != null) {
                try {
                    deleteRun(run);
                } catch (IOException e) {
                    Jt.warning("Could not remove temporary grading files: " + e.getMessage()).use();
                }
            }
        }
    }

    private static int countZips(List<JtUploadedFile> uploads) {
        int count = 0;
        for (JtUploadedFile upload : uploads) {
            String name = upload.filename();
            if (name != null && name.toLowerCase(Locale.ROOT).endsWith(".zip")) {
                count++;
            }
        }
        return count;
    }

    private static String configuredTesterSuffix() throws IOException {
        Properties settings = new Properties();
        try (Reader reader = Files.newBufferedReader(CONFIG)) {
            settings.load(reader);
        }
        return settings.getProperty("tester.suffix", "Tester.java").trim();
    }

    private static boolean containsTesterSource(List<JtUploadedFile> testers, String suffix) {
        for (JtUploadedFile tester : testers) {
            String filename = tester.filename();
            if (filename != null && filename.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    private static void deleteRun(Path run) throws IOException {
        Files.walkFileTree(run, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
                    throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult postVisitDirectory(Path directory, IOException failure)
                    throws IOException {
                if (failure != null) {
                    throw failure;
                }
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void saveFiles(List<JtUploadedFile> uploads, Path directory)
            throws IOException {
        Path target = directory.toAbsolutePath().normalize();

        for (JtUploadedFile upload : uploads) {
            String name = upload.filename();
            if (name == null || name.isBlank()) {
                throw new IOException("An uploaded file has no filename.");
            }

            Path output = target.resolve(name.replace('\\', '/')).normalize();
            if (!output.startsWith(target) || output.equals(target)) {
                throw new IOException("Invalid upload path: " + name);
            }
            if (Files.exists(output)) {
                throw new IOException("Duplicate upload: " + name);
            }

            Files.createDirectories(output.getParent());
            Files.write(output, upload.content());
        }
    }

    private static void compileBackend() throws IOException, InterruptedException {
        boolean windows = System.getProperty("os.name")
                .toLowerCase(Locale.ROOT).startsWith("windows");
        ProcessBuilder builder = windows
                ? new ProcessBuilder("cmd.exe", "/c", "compile.bat")
                : new ProcessBuilder("sh", "compile.sh");

        int exitCode = builder.directory(ROOT.toFile()).inheritIO().start().waitFor();
        if (exitCode != 0) {
            throw new IOException("Backend compilation failed with exit code " + exitCode + ".");
        }
    }

    private static String runBackend(
            Path submissions, Path testers, Path results, Path run)
            throws IOException, InterruptedException {

        return runJob(run.resolve("backend.log"), "grader.UploadedGradingJob",
                CONFIG.toString(), submissions.toString(), testers.toString(), results.toString());
    }

    // Runs a backend main class in its own JVM and returns its output.
    private static String runJob(Path logFile, String mainClass, String... arguments)
            throws IOException, InterruptedException {

        String java = ProcessHandle.current()
                .info().command().orElse("java");

        List<String> command = new ArrayList<>(List.of(java, "-cp", CLASSES.toString(), mainClass));
        command.addAll(List.of(arguments));

        Process process = new ProcessBuilder(command)
                .directory(ROOT.toFile())
                .redirectErrorStream(true)
                .redirectOutput(logFile.toFile())
                .start();

        try {
            if (!process.waitFor(2, TimeUnit.MINUTES)) {
                throw new IOException("Backend timed out.");
            }

            String log = Files.readString(logFile, StandardCharsets.UTF_8);

            if (process.exitValue() != 0) {
                throw new BackendFailure(log);
            }

            return log;
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly().onExit().join();
            }
        }
    }

    private static final class BackendFailure extends IOException {
        private final String log;

        BackendFailure(String log) {
            super(gradingFailureMessage(log));
            this.log = log;
        }
    }

    private static String gradingFailureMessage(String log) {
        if (log.contains("No *") && log.contains(" files in ")) {
            return "No tester source files were found in the uploaded tester folder. "
                    + "Choose the folder containing your tester source files and try again.";
        }
        if (log.contains("No submission files in ")) {
            return "No student submissions were found in the uploaded folder. "
                    + "Choose the folder containing your student submissions and try again.";
        }
        return "Grading could not be completed. See the technical details below for the cause.";
    }

    private static Path findScores(Path results) throws IOException {
        if (!Files.isDirectory(results)) {
            throw new IOException("Results directory was not created.");
        }

        List<Path> files = new ArrayList<>();
        Files.walkFileTree(results, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (Files.isRegularFile(file) && file.getFileName().toString().equals("scores.csv")) {
                    files.add(file);
                }
                return FileVisitResult.CONTINUE;
            }
        });

        if (files.size() != 1) {
            throw new IOException(
                    "Expected exactly one scores.csv file, but found "
                            + files.size() + ".");
        }

        return files.get(0);
    }

    private static tech.tablesaw.api.Table scoresTable(String csv) {
        var options = tech.tablesaw.io.csv.CsvReadOptions.builderFromString(csv)
                .columnTypesToDetect(List.of(tech.tablesaw.api.ColumnType.STRING));
        var table = tech.tablesaw.api.Table.read().csv(options);

        List<String> columns = new ArrayList<>(List.of(
                "OrgDefinedId", "Username", "Last Name", "First Name", "Email", "section"));
        for (String name : table.columnNames()) {
            if (name.endsWith(" total")) {
                columns.add(name);
            }
        }
        columns.addAll(List.of("Calculated Final Grade Numerator",
                "Calculated Final Grade Denominator", "status", "flags"));
        return table.selectColumns(columns.toArray(new String[0]));
    }

    // Compares students' code with the backend plagiarism job and links to its report.
    // A failure here is shown as a warning; the grades above are already complete.
    private static void showPlagiarism(Path run) throws InterruptedException {
        Jt.subheader("Plagiarism Check").use();
        try {
            String log = runJob(run.resolve("plagiarism.log"), "plagiarism.PlagiarismJob",
                    CONFIG.toString(), run.resolve("arranged").toString());
            Path report = reportFolder(log);
            String csv = Files.readString(report.resolve("pairs.csv"), StandardCharsets.UTF_8);

            var flagged = flaggedPairsTable(csv);
            if (flagged.rowCount() == 0) {
                Jt.success("No pair of students reached the similarity threshold.").use();
            } else {
                Jt.warning(flagged.rowCount() + " pair(s) of students have very similar code. "
                        + "Open the report to compare them side by side before drawing conclusions.").use();
                Jt.table(flagged).use();
            }
            Jt.html(reportLink(report)).use();

        } catch (BackendFailure e) {
            Jt.warning("The plagiarism check could not be completed. The grades above are not affected.").use();
            Jt.code(e.log).use();
        } catch (IOException e) {
            Jt.warning("The plagiarism check could not be completed: " + e.getMessage()).use();
        }
    }

    // The job's last "Report: <folder>" line.
    private static Path reportFolder(String log) throws IOException {
        String prefix = "Report: ";
        String[] lines = log.split("\\R");
        for (int i = lines.length - 1; i >= 0; i--) {
            if (lines[i].startsWith(prefix)) {
                return Path.of(lines[i].substring(prefix.length()).trim());
            }
        }
        throw new IOException("The plagiarism job did not say where it wrote its report.");
    }

    private static tech.tablesaw.api.Table flaggedPairsTable(String csv) {
        var options = tech.tablesaw.io.csv.CsvReadOptions.builderFromString(csv)
                .columnTypesToDetect(List.of(tech.tablesaw.api.ColumnType.STRING));
        var pairs = tech.tablesaw.api.Table.read().csv(options);
        var flagged = pairs.where(pairs.stringColumn("flagged").isEqualTo("true"));

        var table = flagged.selectColumns("question", "student_a", "student_b", "similarity", "overlap");
        table.column("question").setName("Question");
        table.column("student_a").setName("Student A");
        table.column("student_b").setName("Student B");
        table.column("similarity").setName("Similarity");
        table.column("overlap").setName("Overlap");
        return table;
    }

    private static String downloadLink(String csv) throws IOException {
        LATEST_CSV.set(csv.getBytes(StandardCharsets.UTF_8));
        return "<a href='http://127.0.0.1:" + localServer().getAddress().getPort()
                + "/scores.csv'>Download scores.csv</a>";
    }

    private static String reportLink(Path report) throws IOException {
        LATEST_REPORT.set(report.toAbsolutePath().normalize());
        return "<a href='http://127.0.0.1:" + localServer().getAddress().getPort()
                + "/plagiarism/index.html' target='_blank'>Open the full plagiarism report</a>";
    }

    // One local server for downloads: /scores.csv and the files of the latest plagiarism report.
    private static synchronized HttpServer localServer() throws IOException {
        if (downloadServer != null) {
            return downloadServer;
        }
        downloadServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        downloadServer.createContext("/scores.csv", new com.sun.net.httpserver.HttpHandler() {
            @Override
            public void handle(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
                exchange.getResponseHeaders().set(
                        "Content-Disposition", "attachment; filename=\"scores.csv\"");
                send(exchange, 200, "text/csv; charset=UTF-8", LATEST_CSV.get());
            }
        });

        downloadServer.createContext("/plagiarism/", new com.sun.net.httpserver.HttpHandler() {
            @Override
            public void handle(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
                Path report = LATEST_REPORT.get();
                String name = exchange.getRequestURI().getPath().substring("/plagiarism/".length());
                Path file = report == null ? null : report.resolve(name).normalize();

                // Only files directly inside the report folder, e.g. index.html or pair-3.html.
                if (file == null || !report.equals(file.getParent()) || !Files.isRegularFile(file)) {
                    send(exchange, 404, "text/plain; charset=UTF-8",
                            "Report not found. Run grading again.".getBytes(StandardCharsets.UTF_8));
                    return;
                }
                String type = name.endsWith(".csv") ? "text/csv; charset=UTF-8" : "text/html; charset=UTF-8";
                send(exchange, 200, type, Files.readAllBytes(file));
            }
        });

        downloadServer.start();
        return downloadServer;
    }

    private static void send(com.sun.net.httpserver.HttpExchange exchange, int status, String contentType,
            byte[] content) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, content.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(content);
        } finally {
            exchange.close();
        }
    }
}

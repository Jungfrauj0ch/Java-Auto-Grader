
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

        if (Jt.button("Run Batch Grading").use()) {
            grade(submissions, testers);
        }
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
            List<JtUploadedFile> testers) {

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

            run = Files.createTempDirectory("autograder-ui-");

            Path submissionDir = Files.createDirectories(run.resolve("submissions"));
            Path testerDir = Files.createDirectories(
                    run.resolve("testers").resolve(TESTER_FOLDER));

            saveFiles(submissions, submissionDir);
            saveFiles(testers, testerDir);

            compileBackend();

            Path resultsDir = run.resolve("results");
            String log = runBackend(submissionDir, testerDir, resultsDir, run);

            Path scores = findScores(resultsDir);
            String csv = Files.readString(scores, StandardCharsets.UTF_8);

            Jt.success("Grading completed.").use();
            Jt.html(scoresTable(csv))
                    .width("stretch")
                    .use();
            Jt.html(downloadLink(csv)).use();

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

        Path logFile = run.resolve("backend.log");

        String java = ProcessHandle.current()
                .info().command().orElse("java");

        Process process = new ProcessBuilder(
                java, "-cp", CLASSES.toString(), "grader.UploadedGradingJob",
                CONFIG.toString(), submissions.toString(), testers.toString(), results.toString())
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

    private static String scoresTable(String csv) {
        List<List<String>> rows = parseCsv(csv);
        if (rows.isEmpty()) {
            return "<p>No results available.</p>";
        }

        List<String> header = rows.get(0);
        List<Integer> columns = new ArrayList<>();
        columns.add(header.indexOf("username"));

        int penalty = header.indexOf("penalty");
        columns.add(header.indexOf("section"));
        for (int i = 2; i < (penalty < 0 ? header.size() : penalty); i++) {
            if (header.get(i).endsWith(" total")) {
                columns.add(i);
            }
        }

        columns.add(header.indexOf("total"));
        columns.add(header.indexOf("percent"));
        int flagsColumn = header.indexOf("flags");
        columns.add(flagsColumn);
        int statusColumn = header.indexOf("status");
        if (statusColumn < 0) {
            return "<p>Scores file is missing a required column.</p>";
        }
        for (int column : columns) {
            if (column < 0) {
                return "<p>Scores file is missing a required column.</p>";
            }
        }

        StringBuilder html = new StringBuilder(
                "<div style='overflow-x:auto'><table "
                        + "style='border-collapse:collapse;width:100%'>");

        for (int i = 0; i < rows.size(); i++) {
            String tag = i == 0 ? "th" : "td";
            html.append("<tr>");

            List<String> cells = rows.get(i);
            boolean needsReview = i > 0 && statusColumn < cells.size()
                    && cells.get(statusColumn).equals("REVIEW");
            for (int column : columns) {
                String cell = column < cells.size() ? cells.get(column) : "";
                String style = "padding:8px;border:1px solid #ccc"
                        + (needsReview && column == flagsColumn
                                ? ";background-color:#fecaca;color:#991b1b"
                                : "");
                if (column == flagsColumn) {
                    cell = escapeHtml(cell).replace("\r\n", "<br>")
                            .replace("\n", "<br>").replace("\r", "<br>");
                } else {
                    cell = escapeHtml(cell);
                }
                html.append("<").append(tag)
                        .append(" style='").append(style).append("'>")
                        .append(cell)
                        .append("</").append(tag).append(">");
            }

            html.append("</tr>");
        }

        return html.append("</table></div>").toString();
    }

    private static List<List<String>> parseCsv(String csv) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;

        for (int i = 0; i < csv.length(); i++) {
            char c = csv.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < csv.length() && csv.charAt(i + 1) == '"') {
                    cell.append('"');
                    i++;
                } else if (c == '"') {
                    quoted = false;
                } else {
                    cell.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                row.add(cell.toString());
                cell.setLength(0);
            } else if (c == '\r' || c == '\n') {
                row.add(cell.toString());
                cell.setLength(0);
                rows.add(List.copyOf(row));
                row.clear();
                if (c == '\r' && i + 1 < csv.length() && csv.charAt(i + 1) == '\n') {
                    i++;
                }
            } else {
                cell.append(c);
            }
        }

        if (cell.length() > 0 || !row.isEmpty()) {
            row.add(cell.toString());
            rows.add(List.copyOf(row));
        }
        return rows;
    }

    private static String escapeHtml(String value) {
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    private static synchronized String downloadLink(String csv)
            throws IOException {

        LATEST_CSV.set(csv.getBytes(StandardCharsets.UTF_8));

        if (downloadServer == null) {
            downloadServer = HttpServer.create(
                    new InetSocketAddress("127.0.0.1", 0), 0);

            downloadServer.createContext("/scores.csv", new com.sun.net.httpserver.HttpHandler() {
                @Override
                public void handle(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
                    byte[] content = LATEST_CSV.get();

                    exchange.getResponseHeaders().set(
                            "Content-Type", "text/csv; charset=UTF-8");
                    exchange.getResponseHeaders().set(
                            "Content-Disposition",
                            "attachment; filename=\"scores.csv\"");

                    exchange.sendResponseHeaders(200, content.length);

                    try (OutputStream output = exchange.getResponseBody()) {
                        output.write(content);
                    } finally {
                        exchange.close();
                    }
                }
            });

            downloadServer.start();
        }

        return "<a href='http://127.0.0.1:"
                + downloadServer.getAddress().getPort()
                + "/scores.csv'>Download scores.csv</a>";
    }
}

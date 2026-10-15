//DEPS io.javelit:javelit:0.86.0

import io.javelit.components.media.FileUploaderComponent.MultipleFiles;
import io.javelit.core.Jt;
import io.javelit.core.JtUploadedFile;
import io.javelit.datastructure.TypedMap;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;

/** Javelit view that gathers uploads and presents the result of a grading run. */
public class App {
    private static final String SUBMISSIONS_CACHE = "grader.submissions";
    private static final String TESTERS_CACHE = "grader.testers";

    private App() { }

    public static void main(String[] args) {
        Jt.title("Java Auto-Grader").use();
        Jt.text("Automated Java assessment management").use();

        List<JtUploadedFile> submissions = upload(
        "Student Submissions", "Upload student ZIP files or extracted submissions", SUBMISSIONS_CACHE);
        List<JtUploadedFile> testers = upload(
        "Tester Files", "Upload Java tester files", TESTERS_CACHE);

        Jt.header("Grading Results").use();
        if (Jt.button("Run Batch Grading").use()) {
            try {
                GradingResult result = new GradingService().grade(submissions, testers);
                Jt.success("Grading completed.").use();
                Jt.html(ScoresTable.render(result.scoresCsv())).use();
                Jt.text("Scores: " + result.scoresFile()).use();
                Jt.subheader("Backend Output").use();
                Jt.code(result.log()).use();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                Jt.error("Grading was interrupted.").use();
            } catch (Exception e) {
                Jt.error("Grading failed: " + e.getMessage()).use();
            }
        }
    }

    private static List<JtUploadedFile> upload(String heading, String description, String cacheKey) {
        Jt.header(heading).use();
        Jt.text(description).use();

        List<JtUploadedFile> uploaded = Jt.fileUploader(heading)
        .acceptMultipleFiles(MultipleFiles.DIRECTORY)
        .use();
        TypedMap cache = Jt.cache();

        if (uploaded != null && !uploaded.isEmpty()) {
            List<JtUploadedFile> snapshot = List.copyOf(uploaded);
            cache.put(cacheKey, snapshot);
            return snapshot;
        }

        Object cached = cache.get(cacheKey);
        if (cached instanceof List<?> files) {
            return files.stream()
            .filter(JtUploadedFile.class::isInstance)
            .map(JtUploadedFile.class::cast)
            .toList();
        }
        return List.of();
    }
    /** Immutable output shared by the grading workflow and the Javelit view. */
    public static record GradingResult(String log, String scoresCsv, Path scoresFile) { }

    /** Coordinates input staging, backend compilation and execution for one upload batch. */
    public static final class GradingService {
        private static final String BACKEND_CLASSES = "app/backend/classes";
        private static final String BACKEND_CONFIG = "app/backend/config/app.properties";
        private static final Duration TIMEOUT = Duration.ofMinutes(2);

        public GradingResult grade(List<JtUploadedFile> submissions, List<JtUploadedFile> testers)
        throws IOException, InterruptedException {
            if (submissions.isEmpty() || testers.isEmpty()) {
                throw new IOException("Upload submissions and tester files first.");
            }

            Path root = Path.of(".").toAbsolutePath().normalize();
            Path run = Files.createDirectories(root.resolve("output/ui-runs/run-" + System.currentTimeMillis()));
            Path submissionDir = Files.createDirectories(run.resolve("submissions"));
            Path testerDir = Files.createDirectories(run.resolve("testers/Tester-Files"));

            UploadedFiles.saveSubmissions(submissions, submissionDir);
            if (UploadedFiles.saveTesters(testers, testerDir) == 0) {
                throw new IOException("No Java tester files were uploaded.");
            }

            Path config = createConfig(root, run, submissionDir);
            new BackendCompiler().compile(root);
            BackendExecution execution = new BackendRunner(TIMEOUT).run(root, config, run);
            Path scoresFile = findScoresFile(run.resolve("results"), execution.log());
            return new GradingResult(execution.log(), Files.readString(scoresFile), scoresFile);
        }

        private static Path createConfig(Path root, Path run, Path submissions) throws IOException {
            Path source = root.resolve(BACKEND_CONFIG);
            if (!Files.isRegularFile(source)) {
                throw new IOException("Configuration not found: " + source);
            }

            Properties properties = new Properties();
            try (var reader = Files.newBufferedReader(source)) {
                properties.load(reader);
            }

            properties.setProperty("submissions.dir", submissions.toString());
            properties.setProperty("work.dir", run.resolve("work").toString());
            properties.setProperty("arranged.dir", run.resolve("arranged").toString());
            properties.setProperty("report.file", run.resolve("arrangement-report.csv").toString());
            properties.setProperty("tester.search.dir", run.resolve("testers").toString());
            properties.setProperty("tester.folder", "Tester-Files");
            properties.setProperty("results.dir", run.resolve("results").toString());

            Path config = run.resolve("app.properties");
            try (var writer = Files.newBufferedWriter(config)) {
                properties.store(writer, "Grading configuration");
            }
            return config;
        }

        private static Path findScoresFile(Path results, String backendLog) throws IOException {
            if (!Files.isDirectory(results)) {
                throw new IOException("Backend did not create its results directory.\n" + backendLog);
            }
            try (var paths = Files.walk(results)) {
                return paths.filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().equals("scores.csv"))
                .findFirst()
                .orElseThrow(() -> new IOException("scores.csv was not generated.\n" + backendLog));
            }
        }
    }

    /** Persists uploaded files under a validated workspace-relative path. */
    public static final class UploadedFiles {
        private UploadedFiles() { }

        public static void saveSubmissions(List<JtUploadedFile> uploads, Path target) throws IOException {
            for (JtUploadedFile upload : uploads) {
                Path relative = validatedPath(upload.filename());
                Path output = target.resolve(relative).normalize();
                write(upload, output, target, relative);
            }
        }

        public static int saveTesters(List<JtUploadedFile> uploads, Path target) throws IOException {
            int saved = 0;
            for (JtUploadedFile upload : uploads) {
                String filename = upload.filename();
                if (filename == null || !filename.toLowerCase().endsWith(".java")) {
                    continue;
                }
                Path relative = validatedPath(filename);
                write(upload, target.resolve(relative).normalize(), target, relative);
                saved++;
            }
            return saved;
        }

        private static Path validatedPath(String name) throws IOException {
            if (name == null || name.isBlank()) {
                throw new IOException("An uploaded file has no filename.");
            }
            Path relative = Path.of(name.replace('\\', '/')).normalize();
            if (relative.isAbsolute() || relative.startsWith("..") || relative.toString().isBlank()) {
                throw new IOException("Invalid upload path: " + name);
            }
            return relative;
        }

        private static void write(JtUploadedFile upload, Path output, Path target, Path relative) throws IOException {
            if (!output.startsWith(target)) {
                throw new IOException("Invalid upload path: " + relative);
            }
            if (Files.exists(output)) {
                throw new IOException("Duplicate upload: " + relative);
            }
            Files.createDirectories(output.getParent());
            Files.write(output, upload.content());
        }

    }

    /** Compiles backend sources into the class directory used by the batch launcher. */
    public static final class BackendCompiler {
        private static final String SOURCE_DIRECTORY = "app/backend/src";
        private static final String CLASS_DIRECTORY = "app/backend/classes";

        public void compile(Path root) throws IOException {
            JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
            if (compiler == null) {
                throw new IOException("A JDK is required to compile the backend.");
            }

            Path sourceDirectory = root.resolve(SOURCE_DIRECTORY);
            Path classDirectory = Files.createDirectories(root.resolve(CLASS_DIRECTORY));
            List<Path> sources;
            try (var paths = Files.walk(sourceDirectory)) {
                sources = paths.filter(Files::isRegularFile)
                .filter(path -> path.toString().endsWith(".java"))
                .sorted(Comparator.naturalOrder())
                .toList();
            }
            if (sources.isEmpty()) {
                throw new IOException("No backend Java files found.");
            }

            DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
            try (var manager = compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
                boolean compiled = Boolean.TRUE.equals(compiler.getTask(
                null, manager, diagnostics,
                List.of("--release", "17", "-encoding", "UTF-8", "-d", classDirectory.toString()),
                null, manager.getJavaFileObjectsFromPaths(sources)).call());
                if (!compiled) {
                    String details = diagnostics.getDiagnostics().stream()
                    .map(diagnostic -> diagnostic.getKind() + " at line " + diagnostic.getLineNumber()
                    + ": " + diagnostic.getMessage(null))
                    .reduce((left, right) -> left + System.lineSeparator() + right)
                    .orElse("No compiler details available.");
                    throw new IOException("Backend compilation failed:\n" + details);
                }
            }
        }
    }

    /** Starts the backend in a child process and returns its captured output. */
    public static final class BackendRunner {
        private final Duration timeout;

        public BackendRunner(Duration timeout) {
            this.timeout = timeout;
        }

        public BackendExecution run(Path root, Path config, Path runDirectory) throws IOException, InterruptedException {
            Path logFile = runDirectory.resolve("backend.log");
            Path java = Path.of(System.getProperty("java.home"), "bin", javaExecutableName());
            Process process = new ProcessBuilder(java.toString(), "-cp",
            root.resolve("app/backend/classes").toString(), "Main", config.toString())
            .directory(root.toFile())
            .redirectErrorStream(true)
            .redirectOutput(logFile.toFile())
            .start();

            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                process.waitFor();
                throw new IOException("Backend timed out. See " + logFile);
            }

            String log = Files.exists(logFile) ? Files.readString(logFile) : "";
            if (process.exitValue() != 0) {
                throw new IOException("Backend exited with code " + process.exitValue() + ":\n" + log);
            }
            return new BackendExecution(log);
        }

        private static String javaExecutableName() {
            return System.getProperty("os.name", "").toLowerCase().contains("win") ? "java.exe" : "java";
        }
    }

    public static record BackendExecution(String log) { }

    /** Converts the backend scores CSV into an escaped HTML table for Javelit. */
    public static final class ScoresTable {
        private static final List<String> HEADINGS = List.of("Student", "Section", "Total", "Percent", "Status");
        private static final String CELL_STYLE = "padding:8px;border:1px solid #ccc";

        private ScoresTable() { }

        public static String render(String csv) throws IOException {
            List<List<String>> rows = parse(csv);
            if (rows.isEmpty()) {
                return "<p>No results available.</p>";
            }

            List<String> header = rows.get(0);
            int username = requiredColumn(header, "username");
            int total = requiredColumn(header, "total");
            int percent = requiredColumn(header, "percent");
            int section = header.indexOf("section");
            int status = header.indexOf("status");

            StringBuilder html = new StringBuilder("<div style='overflow-x:auto'><table "
            + "style='border-collapse:collapse;width:100%'><thead><tr>");
            for (String heading : HEADINGS) {
                html.append("<th style='").append(CELL_STYLE).append("'>")
                .append(escapeHtml(heading)).append("</th>");
            }
            html.append("</tr></thead><tbody>");

            for (List<String> row : rows.subList(1, rows.size())) {
                if (row.size() == 1 && row.get(0).isBlank()) {
                    continue;
                }
                html.append("<tr>");
                for (String value : List.of(valueAt(row, username), valueAt(row, section),
                valueAt(row, total), valueAt(row, percent), valueAt(row, status))) {
                    html.append("<td style='").append(CELL_STYLE).append("'>")
                    .append(escapeHtml(value)).append("</td>");
                }
                html.append("</tr>");
            }
            return html.append("</tbody></table></div>").toString();
        }

        private static int requiredColumn(List<String> header, String name) throws IOException {
            int index = header.indexOf(name);
            if (index < 0) {
                throw new IOException("scores.csv is missing the '" + name + "' column.");
            }
            return index;
        }

        private static List<List<String>> parse(String csv) throws IOException {
            List<List<String>> rows = new ArrayList<>();
            List<String> row = new ArrayList<>();
            StringBuilder field = new StringBuilder();
            boolean quoted = false;

            for (int i = 0; i < csv.length(); i++) {
                char current = csv.charAt(i);
                if (current == '"' && quoted && i + 1 < csv.length() && csv.charAt(i + 1) == '"') {
                    field.append('"');
                    i++;
                } else if (current == '"') {
                    quoted = !quoted;
                } else if (current == ',' && !quoted) {
                    row.add(field.toString());
                    field.setLength(0);
                } else if ((current == '\n' || current == '\r') && !quoted) {
                    if (current == '\r' && i + 1 < csv.length() && csv.charAt(i + 1) == '\n') {
                        i++;
                    }
                    row.add(field.toString());
                    field.setLength(0);
                    if (!(row.size() == 1 && row.get(0).isEmpty())) {
                        rows.add(row);
                    }
                    row = new ArrayList<>();
                } else {
                    field.append(current);
                }
            }
            if (quoted) {
                throw new IOException("Invalid scores.csv: unterminated quoted field.");
            }
            if (!row.isEmpty() || field.length() > 0) {
                row.add(field.toString());
                rows.add(row);
            }
            return rows;
        }

        private static String valueAt(List<String> row, int index) {
            return index >= 0 && index < row.size() ? row.get(index) : "";
        }

        private static String escapeHtml(String value) {
            return value.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;");
        }
    }
}

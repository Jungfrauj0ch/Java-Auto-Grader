import io.javelit.core.Jt;
import io.javelit.core.JtUploadedFile;
import io.javelit.datastructure.TypedMap;
import io.javelit.components.media.FileUploaderComponent.MultipleFiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

public class App {
    private static final String SUBMISSIONS_CACHE_KEY = "java-auto-grader.submissions";
    private static final String TESTERS_CACHE_KEY = "java-auto-grader.testers";

    public static void main(String[] args) {
        renderHeader();
        renderOverview();
        List<JtUploadedFile> submissions = renderSubmissionSection();
        List<JtUploadedFile> testers = renderGradingSection();
        renderResultsSection();

        if (Jt.button("Run Batch Grading").use()) {
            try {
                BackendRunResult result = runBackend(submissions, testers);
                Jt.success("Grading run finished.").use();
                Jt.subheader("Results by Student Folder").use();
                Jt.html(renderGradingTable(gradingTableColumns(result.gradingResults()))).use();
                Jt.text("Full CSV report: " + result.reportPath()).use();
                Jt.subheader("Detailed Test Output").use();
                Jt.code(result.log()).use();
            } catch (Exception e) {
                Jt.error("Could not run grading: " + e.getMessage()).use();
            }
        }
    }

    private static void renderHeader() {
        Jt.html("""
                <div style="padding: 24px; border-radius: 12px; background: #17324d; color: white;">
                    <h1 style="margin: 0;">Java Auto-Grader</h1>
                    <p style="margin-bottom: 0;">Automated Java assessment management</p>
                </div>
                """).use();
    }

    private static void renderOverview() {
        Jt.header("Dashboard").use();
        var columns = Jt.columns(3).use();
        Jt.markdown("### Submissions\n**Ready to upload**").use(columns.col(0));
        Jt.markdown("### Questions\n**5 configured**").use(columns.col(1));
        Jt.markdown("### Grading\n**Not started**").use(columns.col(2));
    }

    private static List<JtUploadedFile> renderSubmissionSection() {
        Jt.header("1. Student Submissions").use();
        Jt.text("Choose a folder containing student ZIP submissions or extracted submission folders.").use();

        var uploaded = Jt.fileUploader("Choose submissions folder")
                .acceptMultipleFiles(MultipleFiles.DIRECTORY)
                .use();
        List<JtUploadedFile> files = cacheUploads(SUBMISSIONS_CACHE_KEY, uploaded);

        if (files.isEmpty()) {
            Jt.info("No submissions uploaded yet.").use();
        } else {
            long zipCount = files.stream().filter(file -> file.filename().toLowerCase().endsWith(".zip")).count();
            Jt.success("Ready: " + files.size() + " cached file(s), including " + zipCount
                    + " ZIP submission(s). New uploads replace these files.").use();
        }
        return files;
    }

    private static List<JtUploadedFile> renderGradingSection() {
        Jt.header("2. Grading Configuration").use();
        Jt.subheader("Tester Files").use();
        Jt.text("Choose a tester folder containing .java files.").use();

        var uploaded = Jt.fileUploader("Choose tester folder")
                .acceptMultipleFiles(MultipleFiles.DIRECTORY)
                .use();
        List<JtUploadedFile> files = cacheUploads(TESTERS_CACHE_KEY, uploaded);

        if (files.isEmpty()) {
            Jt.info("No tester files uploaded yet.").use();
        } else {
            Jt.success("Ready: " + files.size() + " cached tester file(s). New uploads replace these files.").use();
        }
        return files;
    }

    private static void renderResultsSection() {
        Jt.header("3. Grading Results").use();
        Jt.text("Detailed tester output and the grading results appear below after you run grading.").use();

    }

    private record BackendRunResult(String log, String gradingResults, String reportPath) {
    }

    private static List<JtUploadedFile> cacheUploads(String key, List<JtUploadedFile> uploaded) {
        TypedMap cache = Jt.cache();
        if (!uploaded.isEmpty()) {
            List<JtUploadedFile> snapshot = new ArrayList<>(uploaded);
            cache.put(key, snapshot);
            return snapshot;
        }

        Object cached = cache.get(key);
        if (cached instanceof List<?> files) {
            return files.stream()
                    .filter(JtUploadedFile.class::isInstance)
                    .map(JtUploadedFile.class::cast)
                    .toList();
        }
        return List.of();
    }

    private static BackendRunResult runBackend(List<JtUploadedFile> submissions,
            List<JtUploadedFile> testerUploads)
            throws IOException, InterruptedException {
        if (submissions.isEmpty())
            throw new IOException("Choose a submissions folder first.");
        if (testerUploads.isEmpty())
            throw new IOException("Choose a tester folder first.");

        Path root = Path.of(".").toAbsolutePath().normalize();
        Path runDir = Files.createDirectories(root.resolve("output/ui-runs/run-" + System.currentTimeMillis()));
        Path submissionDir = Files.createDirectories(runDir.resolve("submissions"));
        Path testerDir = Files.createDirectories(runDir.resolve("testers/Tester-Files"));

        for (JtUploadedFile file : submissions) {
            saveSubmission(file, submissionDir);
        }

        int testerCount = 0;
        for (JtUploadedFile file : testerUploads) {
            if (file.filename().toLowerCase().endsWith(".java")) {
                saveTester(file, testerDir);
                testerCount++;
            }
        }
        if (testerCount == 0)
            throw new IOException("The tester folder contains no .java files.");

        Path configPath = runDir.resolve("app.properties");
        Properties config = new Properties();
        try (var reader = Files.newBufferedReader(root.resolve("app/backend/config/app.properties"))) {
            config.load(reader);
        }

        config.setProperty("submissions.dir", submissionDir.toString());
        config.setProperty("work.dir", runDir.resolve("work").toString());
        config.setProperty("arranged.dir", runDir.resolve("arranged").toString());
        config.setProperty("report.file", runDir.resolve("arrangement-report.csv").toString());
        config.setProperty("tester.search.dir", runDir.resolve("testers").toString());
        config.setProperty("tester.folder", "Tester-Files");
        config.setProperty("grading.results.file", runDir.resolve("grading-results.csv").toString());
        try (var writer = Files.newBufferedWriter(configPath)) {
            config.store(writer, "Temporary config for this grading run");
        }

        String javaName = System.getProperty("os.name").toLowerCase().contains("win") ? "java.exe" : "java";
        Path java = Path.of(System.getProperty("java.home"), "bin", javaName);
        Path logFile = runDir.resolve("backend.log");
        Process process = new ProcessBuilder(java.toString(), "-cp",
                root.resolve("app/backend/classes").toString(), "Main", configPath.toString())
                .directory(root.toFile())
                .redirectErrorStream(true)
                .redirectOutput(logFile.toFile())
                .start();

        int exitCode = process.waitFor();
        String log = Files.exists(logFile) ? Files.readString(logFile) : "";
        if (exitCode != 0)
            throw new IOException("Backend exited with code " + exitCode + ".\n" + log);
        Path resultsFile = runDir.resolve("grading-results.csv");
        String results = Files.exists(resultsFile) ? Files.readString(resultsFile) : "No grading results were written.";
        return new BackendRunResult(log, results, resultsFile.toString());
    }

    private static Map<String, List<Object>> gradingTableColumns(String csv) throws IOException {
        List<List<String>> rows = parseCsv(csv);
        Map<String, List<Object>> columns = new LinkedHashMap<>();
        if (rows.isEmpty()) {
            return columns;
        }

        List<String> header = rows.get(0);
        int testerColumn = header.indexOf("tester");
        int statusColumn = header.indexOf("status");
        int scoreColumn = header.indexOf("score");
        Map<String, Map<String, String>> students = new LinkedHashMap<>();
        List<String> testerNames = new ArrayList<>();
        for (int rowIndex = 1; rowIndex < rows.size(); rowIndex++) {
            List<String> row = rows.get(rowIndex);
            String tester = csvValue(row, testerColumn);
            int separator = tester.lastIndexOf('/');
            String student = separator < 0 ? tester : tester.substring(0, separator);
            String testerName = separator < 0 ? "Tester" : tester.substring(separator + 1);
            Map<String, String> studentResults = students.computeIfAbsent(student, key -> new LinkedHashMap<>());
            if (!testerNames.contains(testerName)) {
                testerNames.add(testerName);
            }
            String status = csvValue(row, statusColumn);
            String score = csvValue(row, scoreColumn);
            studentResults.put(testerName, score.isBlank() ? status : status + " (score: " + score + ")");
        }

        columns.put("Student Folder", new ArrayList<>());
        for (String testerName : testerNames) {
            columns.put(testerName, new ArrayList<>());
        }
        for (Map.Entry<String, Map<String, String>> entry : students.entrySet()) {
            columns.get("Student Folder").add(entry.getKey());
            for (String testerName : testerNames) {
                columns.get(testerName).add(entry.getValue().getOrDefault(testerName, "—"));
            }
        }
        return columns;
    }

    private static String csvValue(List<String> row, int index) {
        return index < 0 || index >= row.size() ? "" : row.get(index);
    }

    private static String renderGradingTable(Map<String, List<Object>> columns) {
        if (columns.isEmpty()) {
            return "<p>No grading result rows were produced.</p>";
        }

        int rowCount = columns.values().iterator().next().size();
        StringBuilder html = new StringBuilder(
                "<div style='overflow-x:auto'><table style='border-collapse:collapse;width:100%'><thead><tr>");
        for (String name : columns.keySet()) {
            html.append("<th style='padding:8px;border:1px solid #cbd5e1;text-align:left;background:#f1f5f9'>")
                    .append(escapeHtml(name)).append("</th>");
        }
        html.append("</tr></thead><tbody>");

        for (int row = 0; row < rowCount; row++) {
            html.append("<tr>");
            for (Map.Entry<String, List<Object>> column : columns.entrySet()) {
                String value = String.valueOf(column.getValue().get(row));
                boolean error = isErrorResult(value);
                html.append("<td style='padding:8px;border:1px solid #cbd5e1;vertical-align:top;");
                if (error) {
                    html.append("background:#fee2e2;color:#991b1b;font-weight:600;");
                }
                html.append("'>").append(escapeHtml(value)).append("</td>");
            }
            html.append("</tr>");
        }
        return html.append("</tbody></table></div>").toString();
    }

    private static boolean isErrorResult(String value) {
        String normalized = value.toUpperCase();
        return normalized.contains("FAILED") || normalized.contains("ERROR") || normalized.contains("TIMEOUT");
    }

    private static String escapeHtml(String value) {
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    private static List<List<String>> parseCsv(String csv) throws IOException {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;

        for (int i = 0; i < csv.length(); i++) {
            char c = csv.charAt(i);
            if (quoted && c == '"' && i + 1 < csv.length() && csv.charAt(i + 1) == '"') {
                field.append('"');
                i++;
            } else if (c == '"') {
                quoted = !quoted;
            } else if (!quoted && c == ',') {
                row.add(field.toString());
                field.setLength(0);
            } else if (!quoted && (c == '\n' || c == '\r')) {
                if (c == '\r' && i + 1 < csv.length() && csv.charAt(i + 1) == '\n') {
                    i++;
                }
                row.add(field.toString());
                field.setLength(0);
                if (!(row.size() == 1 && row.get(0).isEmpty())) {
                    rows.add(row);
                }
                row = new ArrayList<>();
            } else {
                field.append(c);
            }
        }
        if (quoted) {
            throw new IOException("Grading results CSV has an unterminated quoted field.");
        }
        if (!row.isEmpty() || field.length() > 0) {
            row.add(field.toString());
            rows.add(row);
        }
        return rows;
    }

    private static void saveSubmission(JtUploadedFile upload, Path targetDir) throws IOException {
        Path uploadedPath = safePath(upload.filename());
        // Main scans ZIP files directly inside submissions.dir. Keep ZIPs at that level
        // even when the directory uploader includes the selected folder as a prefix.
        Path relative = upload.filename().toLowerCase().endsWith(".zip")
                ? uploadedPath.getFileName()
                : uploadedPath;
        Path output = targetDir.resolve(relative).normalize();
        if (!output.startsWith(targetDir))
            throw new IOException("Invalid uploaded path: " + upload.filename());
        Files.createDirectories(output.getParent());
        Files.write(output, upload.content());
    }

    private static void saveTester(JtUploadedFile upload, Path targetDir) throws IOException {
        String fileName = safePath(upload.filename()).getFileName().toString();
        Path output = targetDir.resolve(fileName).normalize();
        if (!output.startsWith(targetDir))
            throw new IOException("Invalid tester filename.");
        if (Files.exists(output))
            throw new IOException("Duplicate tester filename: " + fileName);
        Files.write(output, upload.content());
    }

    private static Path safePath(String fileName) throws IOException {
        Path path = Path.of(fileName.replace('\\', '/')).normalize();
        if (path.isAbsolute() || path.toString().isBlank() || path.startsWith("..")) {
            throw new IOException("Invalid uploaded path: " + fileName);
        }
        return path;
    }
}

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Comparator;
import java.util.List;

/** AI-assisted with Codex: verifies the frontend's saved-run and explicit AI-request boundaries. */
public final class FrontendStateTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("frontend-ai-test-");
        try {
            Path config = Files.writeString(root.resolve("app.properties"), "results.dir=custom-results\n");
            check(App.savedRuns(root, config, "").isEmpty(), "new workspace has a clean empty saved-run state");
            Path saved = fixtureRun(root.resolve("custom-results").resolve("20261020-110000"));
            Path upload = fixtureRun(root.resolve("output/ui-runs/run-local/results/20261020-120000"));
            Path ignored = fixtureRun(root.resolve("custom-results/.staging-incomplete"));
            Files.createDirectories(root.resolve("custom-results/incomplete"));
            List<String> runs = App.savedRuns(root, config, upload.toString());
            check(runs.size() == 2 && runs.get(0).equals(upload.toString()) && runs.contains(saved.toString()),
                    "current upload and configured completed runs are available exactly once");
            check(!runs.contains(ignored.toString()), "staging directories are never offered as completed runs");
            check(App.savedRuns(root, config, "").contains(upload.toString()),
                    "previous frontend results remain discoverable after a new session");

            String csv = "username,section,total\n\"amy, tan\",G1,10\n\"<script>alert(1)</script>\",G2,8\n";
            check(App.studentNames(csv).equals(List.of("<script>alert(1)</script>", "amy, tan")),
                    "student selector uses CSV parsing and preserves exact usernames");
            check(App.studentNames("other,total\nx,1\n").isEmpty(), "missing username column produces no student selection");
            check(App.studentNames("username,total\n\"'@amy\",1\n\"''amy\",2\n\"'-bob\",3\n")
                    .equals(List.of("'amy", "-bob", "@amy")),
                    "formula-guarded CSV usernames are decoded to the exact saved-run identifiers");
            String report = "<img src=x onerror=alert(1)>\nprivate student's feedback";
            String link = App.downloadLink(report, "ai-review.txt", "text/plain");
            check(!link.contains("<img") && link.contains("/download/"), "report text is not embedded as HTML");
            URI uri = URI.create(link.substring(link.indexOf("href='") + 6, link.indexOf("'>Download")));
            var client = HttpClient.newHttpClient();
            var download = client.send(HttpRequest.newBuilder(uri).GET().build(), HttpResponse.BodyHandlers.ofString());
            check(download.statusCode() == 200 && download.body().equals(report),
                    "download contains the exact report");
            check(download.headers().firstValue("Content-Disposition").orElse("").contains("ai-review.txt")
                    && download.headers().firstValue("Cache-Control").orElse("").equals("no-store"),
                    "download has filename and is not cached");
            String second = App.downloadLink("another session", "ai-review.txt", "text/plain");
            check(!link.equals(second)
                    && client.send(HttpRequest.newBuilder(uri).GET().build(), HttpResponse.BodyHandlers.ofString())
                            .body().equals(report),
                    "downloads contain their own content rather than shared latest-report state");
            URI absent = uri.resolve("/download/00000000-0000-0000-0000-000000000000");
            check(client.send(HttpRequest.newBuilder(absent).GET().build(), HttpResponse.BodyHandlers.ofString())
                    .statusCode() == 404, "unknown download tokens expose no content");

            String scope = App.selectionKey(saved, "student", "amy", "context");
            check(!scope.equals(App.selectionKey(upload, "student", "amy", "context"))
                    && !scope.equals(App.selectionKey(saved, "class", "amy", "context"))
                    && !scope.equals(App.selectionKey(saved, "student", "bob", "context"))
                    && !scope.equals(App.selectionKey(saved, "student", "amy", "changed")),
                    "run, mode, student and context changes invalidate the reviewed preview");
            Path context = root.resolve("context file.txt");
            List<String> preview = App.aiArguments(saved, "class", "", context, null);
            check(!preview.contains("--generate") && !preview.contains("--preview-hash"),
                    "preview command cannot generate or send an AI request");
            String hash = "a".repeat(64);
            List<String> generate = App.aiArguments(saved, "student", "amy tan", context, hash);
            check(generate.contains("--generate") && generate.contains("--preview-hash")
                    && generate.contains(hash) && generate.contains("--student=amy tan") && generate.contains(context.toString()),
                    "generation carries exact reviewed hash and structured arguments with spaces");
            check(App.aiArguments(saved, "student", "-amy", context, null).contains("--student=-amy"),
                    "leading-dash usernames use an unambiguous CLI option value");
            check(App.lineValue("Input hash: malicious\nInput hash: " + hash + "\n", "Input hash: ").equals(hash),
                    "backend final hash marker takes precedence over preview text");

            Path reports = saved.getParent().resolve(".ai-reviews").resolve(saved.getFileName());
            Path reportFile = Files.createDirectories(reports.resolve("20261020-130000")).resolve("report.txt");
            Files.writeString(reportFile, report);
            Files.createDirectories(reports.resolve("incomplete"));
            Files.writeString(Files.createDirectories(reports.resolve(".pending-incomplete")).resolve("report.txt"), "partial");
            check(App.savedAiReports(saved).equals(List.of(reportFile.toString())),
                    "history offers complete report files for the selected saved run");
            check(App.savedAiReports(upload).isEmpty(), "other runs do not inherit this run's reports");
            check(App.readBounded(reportFile).equals(report), "saved report reopens unchanged");
            Path tooLarge = root.resolve("too-large.txt");
            Files.write(tooLarge, new byte[2 * 1024 * 1024 + 1]);
            boolean rejected = false;
            try {
                App.readBounded(tooLarge);
            } catch (IOException e) {
                rejected = e.getMessage().contains("2 MiB");
            }
            check(rejected, "oversized report is rejected before rendering");
            System.out.println("FrontendStateTest: " + checks + " checks passed.");
        } finally {
            App.stopDownloads();
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private static Path fixtureRun(Path path) throws IOException {
        Files.createDirectories(path);
        Files.writeString(path.resolve("run.properties"), "run.id=fixture\n");
        Files.writeString(path.resolve("scores.csv"), "username,total\namy,10\n");
        Files.writeString(path.resolve("parts.csv"), "fixture\n");
        return path.toAbsolutePath().normalize();
    }

    private static void check(boolean value, String description) {
        if (!value) {
            throw new AssertionError(description);
        }
        checks++;
    }
}

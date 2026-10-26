package ui.javelit;

import csv.CsvCodec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** AI-assisted with Codex: real HTTP checks for complete report downloads and legacy exports. */
public final class ReportDownloadsTest {
    private static int checks;
    private static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("report-download-test-");
        try (ReportDownloads downloads = new ReportDownloads()) {
            largeFiles(root, downloads);
            legacyScores(root, downloads);
            replacedFiles(root, downloads);
            textLinks(downloads);
            plagiarism(root, downloads);
            invalidScores(root);
            System.out.println("ReportDownloadsTest: " + checks + " checks passed.");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path file : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(file);
                }
            }
        }
    }

    private static void largeFiles(Path root, ReportDownloads downloads) throws Exception {
        Path run = Files.createDirectory(root.resolve("large-run"));
        Files.writeString(run.resolve("run.properties"), "storage.version=3\n");
        String content = "username,detail\r\n" + "amy,large report entry\r\n".repeat(110000);
        Path file = Files.writeString(run.resolve("diagnostics.csv"), content);
        byte[] original = Files.readAllBytes(file);
        check(original.length > ReportFiles.PREVIEW_BYTES, "fixture exceeds the old download limit");
        ReportFiles.Report report = report(ReportFiles.list(run), "diagnostics.csv");
        check(report.available() && !report.previewAvailable() && report.content().isEmpty()
                && report.previewNotice().contains("Download the complete report"),
                "large report is downloadable without keeping its full text as a preview");
        String link = downloads.fileLink(report);
        check(downloads.fileLink(report).equals(link), "unchanged report reuses its download token");
        HttpResponse<byte[]> response = get(uri(link));
        check(response.statusCode() == 200 && Arrays.equals(response.body(), original),
                "HTTP download streams every byte of a report larger than 2 MiB");
        check(response.headers().firstValue("Content-Disposition").orElse("").contains("diagnostics.csv")
                && response.headers().firstValue("Cache-Control").orElse("").equals("no-store"),
                "download has its filename and prevents browser cache reuse");
        check(Arrays.equals(Files.readAllBytes(file), original), "download leaves source bytes unchanged");
        URI unknown = URI.create(uri(link).toString().replaceFirst("/download/.*", "/download/not-a-token"));
        check(get(unknown).statusCode() == 404, "unknown token exposes no report");
        check(post(uri(link)).statusCode() == 404, "download rejects non-GET methods");
        check(get(URI.create(uri(link) + "/extra")).statusCode() == 404, "extra token path segments are rejected");
    }

    private static void legacyScores(Path root, ReportDownloads downloads) throws Exception {
        Path run = Files.createDirectory(root.resolve("legacy-run"));
        Files.writeString(run.resolve("run.properties"), "storage.version=2\n");
        StringBuilder source = new StringBuilder("\uFEFFusername,section,total,flags\r\n");
        StringBuilder expected = new StringBuilder("\uFEFFusername,total,flags\r\n");
        String flags = "First, line\r\nSecond \"quoted\" line; '=formula guard";
        for (int row = 0; row < 35000; row++) {
            String username = "'@student" + row;
            source.append(CsvCodec.row(List.of(username, "G1", "9.5", flags))).append("\r\n");
            expected.append(CsvCodec.row(List.of(username, "9.5", flags))).append("\r\n");
        }
        Path scores = Files.writeString(run.resolve("scores.csv"), source);
        byte[] original = Files.readAllBytes(scores);
        check(original.length > ReportFiles.PREVIEW_BYTES, "legacy fixture exceeds preview limit");
        ReportFiles.Report report = report(ReportFiles.list(run), "scores.csv");
        check(report.available() && report.omitSections() && !report.previewAvailable(),
                "large legacy scores are downloadable with section projection");
        HttpResponse<byte[]> response = get(uri(downloads.fileLink(report)));
        check(response.statusCode() == 200
                && Arrays.equals(response.body(), expected.toString().getBytes(StandardCharsets.UTF_8)),
                "large legacy download omits sections while preserving BOM, names, marks, quotes, newlines and guards");
        check(Arrays.equals(Files.readAllBytes(scores), original), "legacy source bundle remains unchanged");

        Path current = Files.writeString(root.resolve("current-scores.csv"),
                "\uFEFFUsername,total,flags\n\"#amy\",9.00,\"'=keep guard\"\n");
        ByteArrayOutputStream copied = new ByteArrayOutputStream();
        ReportFiles.copyScores(current, copied);
        check(Arrays.equals(copied.toByteArray(), Files.readAllBytes(current)),
                "section-free score projection preserves exact original formatting");
    }

    private static void replacedFiles(Path root, ReportDownloads downloads) throws Exception {
        Path file = Files.writeString(root.resolve("editable.csv"), "old report\n");
        String before = downloads.fileLink(file, "editable.csv", false);
        Files.writeString(file, "replacement with a different size\n");
        check(get(uri(before)).statusCode() == 404, "old token refuses a changed-size report");
        String after = downloads.fileLink(file, "editable.csv", false);
        check(!after.equals(before) && new String(get(uri(after)).body(), StandardCharsets.UTF_8)
                .equals(Files.readString(file)), "edited report receives a new usable link");
        long originalModified = Files.getLastModifiedTime(file).toMillis();
        Files.setLastModifiedTime(file, FileTime.fromMillis(originalModified + 2000));
        check(get(uri(after)).statusCode() == 404, "old token refuses a changed modification time");
        String deleted = downloads.fileLink(file, "editable.csv", false);
        Files.delete(file);
        check(get(uri(deleted)).statusCode() == 404, "deleted report produces a clean 404");
    }

    private static void textLinks(ReportDownloads downloads) throws Exception {
        String first = downloads.textLink("first\n", "ai-review.txt", "text/plain");
        check(downloads.textLink("first\n", "ai-review.txt", "text/plain").equals(first),
                "same text reuses its cached token");
        String second = downloads.textLink("second\n", "ai-review.txt", "text/plain");
        check(!first.equals(second), "different generated reports have different tokens");
        check(new String(get(uri(first)).body(), StandardCharsets.UTF_8).equals("first\n")
                && new String(get(uri(second)).body(), StandardCharsets.UTF_8).equals("second\n"),
                "another generated report never replaces a prior token's content");
        try {
            downloads.textLink("test", "../escape.txt", "text/plain");
            throw new AssertionError("unsafe download filename accepted");
        } catch (IOException expected) {
            check(expected.getMessage().contains("Unsupported"), "unsafe download filename is rejected");
        }
    }

    private static void plagiarism(Path root, ReportDownloads downloads) throws Exception {
        Path folder = Files.createDirectory(root.resolve("plagiarism"));
        Files.writeString(folder.resolve("index.html"), "<p>report index</p>");
        Files.writeString(folder.resolve("pair-1.html"), "<p>pair details</p>");
        String pairs = "left,right\n" + "amy,bob\n".repeat(300000);
        Files.writeString(folder.resolve("pairs.csv"), pairs);
        Files.writeString(root.resolve("secret.txt"), "not a report");
        String link = downloads.reportLink(folder);
        check(downloads.reportLink(folder).equals(link), "same plagiarism report reuses its token");
        URI index = uri(link);
        String prefix = index.toString().substring(0, index.toString().lastIndexOf('/') + 1);
        HttpResponse<byte[]> response = get(index);
        check(response.statusCode() == 200 && new String(response.body(), StandardCharsets.UTF_8)
                .equals("<p>report index</p>"), "plagiarism index is available");
        check(response.headers().firstValue("Content-Security-Policy").orElse("")
                .contains("default-src 'none'"), "HTML report retains its restrictive content policy");
        check(get(URI.create(prefix + "pair-1.html")).statusCode() == 200, "allowed pair report remains available");
        HttpResponse<byte[]> large = get(URI.create(prefix + "pairs.csv"));
        check(large.statusCode() == 200 && Arrays.equals(large.body(), pairs.getBytes(StandardCharsets.UTF_8)),
                "large plagiarism CSV streams completely");
        for (String path : List.of("../secret.txt", "%2e%2e/secret.txt", "%2e%2e%2fsecret.txt", "secret.txt", "pair-1.html/extra")) {
            check(get(URI.create(prefix + path)).statusCode() == 404, "plagiarism route rejects path: " + path);
        }
        check(post(index).statusCode() == 404, "plagiarism route rejects non-GET methods");
        check(get(URI.create(index.toString().replaceFirst("/plagiarism/[^/]+/", "/plagiarism/unknown/")))
                .statusCode() == 404, "unknown plagiarism token exposes no file");
    }

    private static void invalidScores(Path root) throws Exception {
        Path folder = Files.createDirectory(root.resolve("invalid-scores"));
        Files.writeString(folder.resolve("run.properties"), "storage.version=2\n");
        Path scores = folder.resolve("scores.csv");
        for (String row : List.of("amy,G1,\"unterminated", "am\"y,G1,9", "\"amy\"text,G1,9", "amy,G1")) {
            Files.writeString(scores, "username,section,total\n" + row);
            check(!report(ReportFiles.list(folder), "scores.csv").available(),
                    "invalid legacy scores are rejected before a streaming export is offered");
        }
        Files.writeString(scores, "\uFEFF");
        check(ReportFiles.list(folder).size() == 5, "BOM-only scores do not prevent discovery of other reports");
    }

    private static ReportFiles.Report report(List<ReportFiles.Report> reports, String filename) {
        return reports.stream().filter(value -> value.filename().equals(filename)).findFirst().orElseThrow();
    }

    private static URI uri(String anchor) {
        int start = anchor.indexOf("href='") + 6;
        return URI.create(anchor.substring(start, anchor.indexOf('\'', start)));
    }

    private static HttpResponse<byte[]> get(URI uri) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    private static HttpResponse<byte[]> post(URI uri) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) { throw new AssertionError(message); }
    }
}

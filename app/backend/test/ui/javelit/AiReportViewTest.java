package ui.javelit;

import ai.AiReport;
import ai.AiTask;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** AI-assisted with Codex: safe rendering and historical report attribution checks. */
public final class AiReportViewTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        currentReport();
        historicalReports();
        unreadableHistory();
        System.out.println("AiReportViewTest: " + checks + " checks passed.");
    }

    private static void currentReport() {
        AiReport report = report("grading-assistant-v5");
        String html = AiReportView.findingsHtml(report);
        check(html.contains("Recorded observations (Java)") && html.contains("Suggested check (AI)"),
                "current report distinguishes local observations from model advice");
        check(!html.contains("<script>") && !html.contains("<img")
                        && html.contains("&lt;script&gt;") && html.contains("&lt;img")
                        && html.contains("&amp;") && html.contains("&quot;") && html.contains("&#39;"),
                "titles, observations and advice are escaped as plain text");
        check(html.contains("white-space:pre-wrap") && html.contains("overflow-wrap:anywhere")
                        && html.contains("First line\nSecond line"),
                "multiline advice and long values remain readable");
        check(!html.contains(report.inputHash()) && !html.contains(report.observedFacts())
                        && !html.contains(report.model()),
                "cards exclude provenance and the separate full fact block");
        String date = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm:ss", Locale.ENGLISH)
                .withZone(ZoneId.systemDefault()).format(report.generatedAt());
        check(AiReportView.label(report).equals(date + " · Class review · test-model"),
                "history label combines the local generation time, task and model");
        check(AiReportView.limitations(report).size() == 5
                        && AiReportView.limitations(report).stream().allMatch(report.text()::contains),
                "current UI limitations agree with the downloaded report");
    }

    private static void historicalReports() {
        for (int version = 1; version <= 4; version++) {
            AiReport report = report("grading-assistant-v" + version);
            String html = AiReportView.findingsHtml(report);
            check(html.contains("AI interpretation") && html.contains("Suggested next step (AI)")
                            && !html.contains("Recorded observations (Java)"),
                    "v" + version + " never presents old AI prose as Java-calculated observations");
            check(html.contains("Evidence references") && html.contains("E0001"),
                    "historical evidence references remain available");
            check(AiReportView.limitations(report).size() == 4
                            && AiReportView.limitations(report).stream().allMatch(report.text()::contains),
                    "historical limitations agree with the original downloaded report");
        }
    }

    private static void unreadableHistory() throws Exception {
        Path root = Files.createTempDirectory("ai-view-test-");
        try {
            Path directory = Files.createDirectory(root.resolve("2026-10-30T12-34-56.123Z-test"));
            Path file = Files.writeString(directory.resolve("report.txt"), "Unvalidated private text <script>");
            String label = AiReportView.historyLabel(file);
            check(label.startsWith("Unreadable report · ") && !label.contains("Unvalidated")
                            && !label.contains(root.toString()) && !label.contains("test"),
                    "unreadable history labels show only a safe date, without file text or local paths");
            try {
                AiReportView.load(file);
                throw new AssertionError("unvalidated report must not open");
            } catch (IOException expected) { checks++; }
            check(AiReportView.historyLabel(root.resolve("missing.txt")).equals("Unreadable report"),
                    "unrecognised folders use a generic unreadable label");
        } finally {
            try (var files = Files.walk(root)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) { Files.deleteIfExists(file); }
            }
        }
    }

    private static AiReport report(String version) {
        return new AiReport(AiTask.CLASS_REVIEW, "test-run", "", "test-model", "Groq",
                Instant.parse("2026-10-30T12:34:56Z"), "private-input-hash", "Summary",
                List.of(new AiReport.Finding("Title <script>", "Observation <img src='x'>",
                        "First line\nSecond line & \"quoted\"", "low", List.of("E0001"))),
                List.of("Original model limitation"), version, "Separate full fact list");
    }

    private static void check(boolean condition, String message) {
        if (!condition) { throw new AssertionError(message); }
        checks++;
    }
}

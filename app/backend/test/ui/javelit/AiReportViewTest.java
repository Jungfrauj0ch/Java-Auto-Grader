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
        currentReport("grading-assistant-v11");
        currentReport("grading-assistant-v9");
        currentReport("grading-assistant-v10");
        currentReport("grading-assistant-v8");
        currentReport("grading-assistant-v7");
        currentReport("grading-assistant-v6");
        currentReport("grading-assistant-v5");
        codeRatings("grading-assistant-v9");
        codeRatings("grading-assistant-v10");
        codeRatings("grading-assistant-v8");
        codeRatings("grading-assistant-v7");
        descriptiveStudentFeedback();
        historicalReports();
        unreadableHistory();
        System.out.println("AiReportViewTest: " + checks + " checks passed.");
    }

    private static void currentReport(String version) {
        AiReport report = report(version);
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
        check(AiReportView.limitations(report).size() == (AiReport.usesSourceReview(version) ? 1 : 5)
                        && AiReportView.limitations(report).stream().allMatch(report.text()::contains),
                "current UI limitations agree with the downloaded report");
        check(AiReportView.ratingsHtml(report).isEmpty(), "class reviews have no student code ratings");
    }

    private static void codeRatings(String version) {
        List<AiReport.Rating> ratings = List.of(
                new AiReport.Rating("code_quality", 4, "Clear names <script>alert(1)</script> & readable methods.",
                        List.of("E0002"), "[E0002] Q1/Utility.java, lines 1–40 <img src='x'>"),
                new AiReport.Rating("problem_solving", 0, "Add the question requirements before assessing the approach.",
                        List.of(), ""),
                new AiReport.Rating("java_usage", 3, "Prefer a typed collection in the reviewed method.",
                        List.of("E0002"), "[E0002] Q1/Utility.java, lines 1–40"));
        List<String> limitations = List.of(AiReport.usesFullSourceReview(version)
                ? "Complete available Java files were reviewed after identity redaction."
                : "Only the previewed excerpts were reviewed.");
        AiReport report = new AiReport(AiTask.STUDENT_FEEDBACK, "test-run", "student", "test-model", "Groq",
                Instant.parse("2026-10-30T12:34:56Z"), "private-input-hash", "Summary", List.of(),
                limitations, version, "Separate full fact list", ratings,
                AiReport.usesQuestionReview(version) ? "Q1 <scope>" : "");
        String html = AiReportView.ratingsHtml(report);
        check(html.contains("Code quality") && html.contains("Problem-solving approach") && html.contains("Java usage"),
                "student report presents the three fixed code review categories");
        check(html.contains("4 / 5") && html.contains("3 / 5") && html.contains("Not assessed")
                        && !html.contains("0 / 5"), "insufficient evidence is not displayed as a failing score");
        check(html.contains("Reason and advice (AI)") && html.contains("Cited evidence (Java)")
                        && html.contains("do not change course marks") && html.contains("reviewed code only"),
                "ratings distinguish advisory estimates from source references and grading");
        check(!html.contains("<script>") && !html.contains("<img") && html.contains("&lt;script&gt;")
                        && html.contains("&lt;img") && html.contains("&amp;"),
                "AI reasons and source labels are escaped as plain text");
        check(!html.contains(report.inputHash()) && !html.contains(report.observedFacts()),
                "ratings do not duplicate technical metadata or the full results summary");
        check(AiReportView.limitations(report).equals(limitations)
                        && !AiReportView.limitations(report).contains("No student source code or full process logs were supplied."),
                "source review displays its actual coverage limitations instead of denying source was supplied");
        check(report.text().contains("Code quality") && report.text().contains("Not assessed"),
                "student text download includes ratings and insufficient-evidence outcomes");
        if (AiReport.usesQuestionReview(version)) {
            check(html.contains("Q1 &lt;scope&gt; only.") && !html.contains("Q1 <scope>")
                            && html.contains("not an overall submission rating"),
                    "question scope is explicit beside ratings and safely escaped");
            check(AiReportView.label(report).contains(" · Q1 <scope> only · ")
                            && report.text().contains("Question: Q1 <scope> only")
                            && report.text().contains("not an overall submission rating"),
                    "history labels and downloads preserve the selected question scope");
        } else {
            check(!html.contains("overall submission rating") && !report.text().contains("\nQuestion:"),
                    "historical student reports do not acquire question scope labels");
        }
    }

    private static void descriptiveStudentFeedback() {
        String advice = "The getTotal method uses clear names <script> & a direct loop; no change is needed.";
        AiReport report = new AiReport(AiTask.STUDENT_FEEDBACK, "test-run", "student", "test-model", "Groq",
                Instant.parse("2026-11-02T12:34:56Z"), "private-input-hash", "1 feedback note for instructor review.",
                List.of(new AiReport.Finding("Code feedback", "[E0002] Q1/Utility.java, lines 1-20", advice,
                        "", List.of("E0002"))),
                List.of("Feedback covers Q1 only; AI advice requires review."), "grading-assistant-v11",
                "Separate full fact list", List.of(), "Q1");
        String html = AiReportView.findingsHtml(report);
        check(html.contains("Code feedback") && html.contains("Feedback (AI)")
                        && html.contains("Recorded observations (Java)"),
                "descriptive feedback separates the AI opinion from Java observations");
        check(html.contains("no change is needed") && !html.contains("Suggested check (AI)"),
                "a source-grounded strength can be shown without implying that a fix is required");
        check(!html.contains("<script>") && html.contains("&lt;script&gt;") && html.contains("&amp;"),
                "descriptive feedback remains escaped plain text");
        check(AiReportView.ratingsHtml(report).isEmpty() && !html.contains(" / 5")
                        && !report.text().contains(" / 5") && !report.text().contains("Scale:"),
                "new student reports have no numerical AI ratings in the UI or download");
        check(report.text().contains(advice) && report.text().contains("Feedback (AI)")
                        && AiReportView.label(report).contains(" · Q1 only · "),
                "new student downloads and history retain descriptive feedback and the question scope");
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
        AiReport old = report("grading-assistant-v6");
        AiReport tests = new AiReport(AiTask.TEST_IDEAS, old.runId(), old.student(), old.model(), old.provider(),
                old.generatedAt(), old.inputHash(), old.summary(), old.findings(), old.limitations(),
                old.promptVersion(), old.observedFacts());
        check(AiReportView.label(tests).contains("Test ideas")
                        && AiReportView.findingsHtml(tests).contains("Suggested check (AI)")
                        && AiReportView.ratingsHtml(tests).isEmpty(),
                "historical test-idea reports remain displayable without new code ratings");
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

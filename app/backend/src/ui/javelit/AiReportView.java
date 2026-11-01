package ui.javelit;

import ai.AiReport;
import ai.AiReviewService;
import ai.AiTask;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import static ui.javelit.ScoreTable.escapeHtml;

/** AI-assisted with Codex: display helpers for validated, read-only AI reports. */
public final class AiReportView {
    private static final DateTimeFormatter DATE = DateTimeFormatter
            .ofPattern("d MMM yyyy, HH:mm:ss", Locale.ENGLISH).withZone(ZoneId.systemDefault());
    private static final Pattern FOLDER_DATE = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2})T(\\d{2})-(\\d{2})-(\\d{2})(\\.\\d+)?Z-.*$");

    private AiReportView() { }

    public static AiReport load(Path file) throws IOException {
        return AiReviewService.loadReportData(file);
    }

    public static String label(AiReport report) {
        return DATE.format(report.generatedAt()) + " · " + report.task().label()
                + (report.question().isBlank() ? "" : " · " + report.question() + " only") + " · " + report.model();
    }

    public static String historyLabel(Path file) {
        try {
            return label(load(file));
        } catch (IOException | IllegalArgumentException error) {
            // Never show unvalidated report contents or an exception's local path in a label.
            var folder = file.getParent();
            if (folder != null && folder.getFileName() != null) {
                var match = FOLDER_DATE.matcher(folder.getFileName().toString());
                if (match.matches()) {
                    try {
                        String fraction = match.group(5) == null ? "" : match.group(5);
                        Instant date = Instant.parse(match.group(1) + "T" + match.group(2) + ":"
                                + match.group(3) + ":" + match.group(4) + fraction + "Z");
                        return "Unreadable report · " + DATE.format(date);
                    } catch (java.time.DateTimeException invalidDate) {
                        // An invalid folder date is not useful to the user.
                    }
                }
            }
            return "Unreadable report";
        }
    }

    public static String findingsHtml(AiReport report) {
        boolean javaObservations = AiReport.usesJavaObservations(report.promptVersion());
        boolean descriptiveFeedback = AiReport.usesDescriptiveFeedback(report.promptVersion())
                && report.task() == AiTask.STUDENT_FEEDBACK;
        StringBuilder html = new StringBuilder();
        for (int i = 0; i < report.findings().size(); i++) {
            AiReport.Finding finding = report.findings().get(i);
            html.append("<section style='border:1px solid #80808055;border-radius:10px;padding:16px;margin:0 0 16px;overflow-wrap:anywhere'>")
                    .append("<h3 style='font-size:1.1rem;margin:0 0 12px'>")
                    .append(i + 1).append(". ").append(escapeHtml(finding.title())).append("</h3>");
            appendText(html, javaObservations ? "Recorded observations (Java)" : "AI interpretation",
                    finding.explanation());
            appendText(html, descriptiveFeedback ? "Feedback (AI)"
                    : javaObservations ? "Suggested check (AI)" : "Suggested next step (AI)",
                    finding.nextStep());
            if (!javaObservations) {
                appendText(html, "Evidence references", String.join(", ", finding.evidenceIds()));
            }
            html.append("</section>");
        }
        return html.toString();
    }

    /** Preserve the ratings originally shown in historical v7-v10 reports. */
    public static String ratingsHtml(AiReport report) {
        if (report.ratings().isEmpty()) { return ""; }
        StringBuilder html = new StringBuilder("<h3>Code review — AI estimates</h3>")
                .append("<p>For the reviewed code only. These ratings do not change course marks.</p>");
        if (!report.question().isBlank()) {
            html.append("<p><strong>").append(escapeHtml(report.question()))
                    .append(" only.</strong> This is not an overall submission rating.</p>");
        }
        html
                .append("<p>1: Serious issues · 2: Needs improvement · 3: Adequate · 4: Good · 5: Strong. ")
                .append("Not assessed means there is insufficient evidence.</p>")
                .append("<div style='display:grid;grid-template-columns:repeat(auto-fit,minmax(240px,1fr));gap:16px;margin-bottom:20px'>");
        for (AiReport.Rating rating : report.ratings()) {
            html.append("<section style='border:1px solid #80808055;border-radius:10px;padding:16px;overflow-wrap:anywhere'>")
                    .append("<h4 style='font-size:1.1rem;margin:0 0 10px'>")
                    .append(escapeHtml(rating.categoryLabel())).append("</h4>")
                    .append("<p style='font-size:1.35rem;font-weight:600;margin:0 0 14px'>")
                    .append(rating.score() == 0 ? "Not assessed" : rating.score() + " / 5").append("</p>");
            appendText(html, "Reason and advice (AI)", rating.reason());
            if (!rating.observations().isBlank()) {
                appendText(html, "Cited evidence (Java)", rating.observations());
            }
            html.append("</section>");
        }
        return html.append("</div>").toString();
    }

    private static void appendText(StringBuilder html, String heading, String text) {
        html.append("<strong>").append(heading).append("</strong>")
                .append("<p style='white-space:pre-wrap;margin:6px 0 14px'>")
                .append(escapeHtml(text)).append("</p>");
    }

    /** The fixed limitations match the original text export for each report version. */
    public static List<String> limitations(AiReport report) {
        if (AiReport.usesSourceReview(report.promptVersion())) { return report.limitations(); }
        List<String> limitations = new ArrayList<>();
        limitations.add("No student source code or full process logs were supplied.");
        if (AiReport.usesJavaObservations(report.promptVersion())) {
            limitations.add("AI suggestions may be mistaken; evidence references do not validate a diagnosis or requirement.");
            limitations.add("Samples are limited examples. Missing samples do not mean a program produced no output.");
            limitations.add("Counts across tests or diagnostic codes cannot identify the same students or establish causes.");
            limitations.add("Suggested checks and tests have not been executed and do not prove correctness.");
        } else {
            limitations.add("Evidence references are validated identifiers, not a guarantee of factual accuracy.");
            limitations.add("Suggested tests have not been executed and do not prove coverage or correctness.");
            limitations.addAll(report.limitations());
        }
        return List.copyOf(limitations);
    }
}

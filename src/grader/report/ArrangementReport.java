package grader.report;

import grader.model.Anomaly;
import grader.model.AnomalyType;
import grader.model.Submission;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

public class ArrangementReport {

    private static final String CSV_HEADER = "username,anomaly,detail,auto_fixed";

    private final PrintStream out;

    public ArrangementReport(PrintStream out) {
        this.out = out;
    }

    public void printSubmission(int index, int total, Submission submission) {
        out.printf("[%d/%d] %-25s %s%n", index, total, submission.getUsername(), status(submission));
        for (Anomaly a : submission.getAnomalies()) {
            out.printf("        %s %s%s%n",
                    a.autoFixed() ? "fixed:" : "ERROR:",
                    a.type().description(),
                    a.detail().isEmpty() ? "" : " (" + a.detail() + ")");
        }
    }

    public void printSummary(List<Submission> submissions) {
        long clean = submissions.stream().filter(s -> s.getAnomalies().isEmpty()).count();
        long attention = submissions.stream().filter(Submission::needsAttention).count();
        out.println();
        out.println("===== Step 1 summary =====");
        out.printf("Submissions: %d | clean: %d | auto-fixed: %d | need attention: %d%n",
                submissions.size(), clean, submissions.size() - clean - attention, attention);

        Map<AnomalyType, Integer> counts = new EnumMap<>(AnomalyType.class);
        submissions.forEach(s -> s.getAnomalies().forEach(a -> counts.merge(a.type(), 1, Integer::sum)));
        counts.forEach((type, count) -> out.printf("  %3d x %s%n", count, type.description()));
    }

    public void writeCsv(List<Submission> submissions, Path file) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add(CSV_HEADER);
        for (Submission s : submissions) {
            if (s.getAnomalies().isEmpty()) {
                lines.add(csv(s.getUsername()) + ",OK,,");
            }
            for (Anomaly a : s.getAnomalies()) {
                lines.add(String.join(",", csv(s.getUsername()), a.type().name(), csv(a.detail()),
                        a.autoFixed() ? "yes" : "no"));
            }
        }
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        Files.write(file, lines);
    }

    private static String status(Submission s) {
        if (s.getAnomalies().isEmpty()) {
            return "OK";
        }
        return s.needsAttention() ? "NEEDS ATTENTION" : "AUTO-FIXED";
    }

    private static String csv(String value) {
        String safe = value == null ? "" : value;
        return safe.contains(",") || safe.contains("\"") || safe.contains("\n")
                ? "\"" + safe.replace("\"", "\"\"") + "\""
                : safe;
    }
}

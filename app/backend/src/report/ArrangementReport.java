package report;

import java.util.*;
import model.*;

import java.io.*;
import java.nio.file.*;

public class ArrangementReport {

    public static final String FILE_NAME = "issues-report.csv";
    public static final String LEGACY_FILE_NAME = "arrangement-report.csv";

    private static final String CSV_HEADER = "username,anomaly,detail,auto_fixed";

    private final PrintStream out;

    public ArrangementReport(PrintStream out) {
        this.out = out;
    }

    /** New runs use issues-report.csv; older saved runs keep their original file. */
    public static Path savedFile(Path run) {
        Path report = run.resolve(FILE_NAME);
        if (Files.exists(report)) {
            return report;
        }
        return run.resolve(LEGACY_FILE_NAME);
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
        long clean = 0;
        long attention = 0;
        for (Submission submission : submissions) {
            if (submission.getAnomalies().isEmpty()) {
                clean++;
            }
            if (submission.needsAttention()) {
                attention++;
            }
        }
        out.println();
        out.println("===== Step 1 summary =====");
        out.printf("Submissions: %d | clean: %d | auto-fixed: %d | need attention: %d%n",
                submissions.size(), clean, submissions.size() - clean - attention, attention);

        Map<AnomalyType, Integer> counts = new EnumMap<>(AnomalyType.class);
        for (Submission submission : submissions) {
            for (Anomaly anomaly : submission.getAnomalies()) {
                AnomalyType type = anomaly.type();
                counts.put(type, counts.getOrDefault(type, 0) + 1);
            }
        }
        for (var entry : counts.entrySet()) {
            out.printf("  %3d x %s%n", entry.getValue(), entry.getKey().description());
        }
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

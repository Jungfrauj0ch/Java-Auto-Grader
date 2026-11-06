package report;

import csv.CsvCodec;
import model.Anomaly;
import model.Submission;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Writes submission anomalies as CSV, including automatically corrected problems. */
public final class ArrangementReport {

    public static final String FILE_NAME = "issues-report.csv";
    public static final String LEGACY_FILE_NAME = "arrangement-report.csv";

    private static final String CSV_HEADER = "username,anomaly,detail,auto_fixed";

    private ArrangementReport() {
    }

    /** New runs use issues-report.csv; older saved runs keep their original file. */
    public static Path savedFile(Path run) {
        Path report = run.resolve(FILE_NAME);
        if (Files.exists(report)) {
            return report;
        }
        return run.resolve(LEGACY_FILE_NAME);
    }

    public static void writeCsv(List<Submission> submissions, Path file) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add(CSV_HEADER);
        for (Submission submission : submissions) {
            if (submission.getAnomalies().isEmpty()) {
                lines.add(CsvCodec.row(List.of(submission.getUsername(), "OK", "", "")));
            }
            for (Anomaly anomaly : submission.getAnomalies()) {
                lines.add(CsvCodec.row(List.of(submission.getUsername(), anomaly.type().name(), anomaly.detail(),
                        anomaly.autoFixed() ? "yes" : "no")));
            }
        }
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        Files.write(file, lines);
    }
}

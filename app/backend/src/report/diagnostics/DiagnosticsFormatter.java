package report.diagnostics;

import java.nio.charset.StandardCharsets;

/* Validates the text report in older saved runs. New runs store structured records only. */
final class DiagnosticsFormatter {
    private DiagnosticsFormatter() { }

    private static String summary(RunDiagnostics report) {
        var counts = report.severityCounts();
        return report.entries().size() + " diagnostic records: " + counts.get(DiagnosticEntry.Severity.ERROR)
                + " error, " + counts.get(DiagnosticEntry.Severity.WARNING) + " warning, "
                + counts.get(DiagnosticEntry.Severity.INFO) + " informational; "
                + report.affectedStudents().size() + " students referenced";
    }

    static String format(RunDiagnostics report) {
        StringBuilder out = new StringBuilder("Grading diagnostics\n");
        field(out, "Attempt", report.attemptId().isEmpty() ? "Unavailable" : report.attemptId());
        field(out, "Saved run", report.runId().isEmpty() ? "None" : report.runId());
        field(out, "Outcome", report.outcome().name());
        field(out, "Started", report.startedAt() == null ? "Unavailable" : report.startedAt().toString());
        field(out, "Finished", report.finishedAt() == null ? "Unavailable" : report.finishedAt().toString());
        field(out, "Source", report.source());
        out.append('\n').append(summary(report)).append('\n');
        out.append("Records may describe different aspects of the same problem.\n");
        long fixes = 0;
        for (DiagnosticEntry entry : report.entries()) {
            if (Boolean.TRUE.equals(entry.autoFixed())) {
                fixes++;
            }
        }
        out.append("Automatic fixes recorded: ").append(fixes).append('\n');
        switch (report.coverage()) {
            case UNAVAILABLE -> out.append("Diagnostics are unavailable. Missing records do not establish that this run was clean.\n");
            case PARTIAL -> out.append("Evidence is partial. Additional diagnostics or original output may be unavailable.\n");
            case COMPLETE -> {
                out.append("All captured evidence is included; output remains subject to the execution capture limits.\n");
                if (report.severityCounts().get(DiagnosticEntry.Severity.ERROR) == 0
                        && report.severityCounts().get(DiagnosticEntry.Severity.WARNING) == 0) {
                    out.append("No warnings or errors were recorded.\n");
                }
            }
        }
        if (report.entries().isEmpty()) {
            return out.append("No diagnostic records were captured.\n").toString();
        }
        out.append("\nRecord counts by code:\n");
        for (var entry : report.codeCounts().entrySet()) {
            out.append("  ").append(entry.getKey()).append(": ").append(entry.getValue()).append('\n');
        }
        for (int i = 0; i < report.entries().size(); i++) {
            DiagnosticEntry e = report.entries().get(i);
            out.append('\n').append('[').append(i + 1).append("] ").append(e.severity())
                    .append(" / ").append(e.stage()).append(" / ").append(e.code()).append('\n');
            optional(out, "Student", e.student());
            optional(out, "Question", e.question());
            optional(out, "Part", e.part());
            optional(out, "Tester", e.tester());
            optional(out, "Source", e.source());
            optional(out, "Detail", e.detail());
            if (e.autoFixed() != null) { field(out, "Automatically fixed", e.autoFixed().toString()); }
            optional(out, "Execution status", e.executionStatus());
            optional(out, "Grade status", e.gradeStatus());
            if (e.exitCode() != null) { field(out, "Exit code", e.exitCode().toString()); }
            if (e.durationMillis() != null) { field(out, "Duration (ms)", e.durationMillis().toString()); }
            if (e.outputTruncated() != null) { field(out, "Captured output truncated", e.outputTruncated().toString()); }
            int channel = 0;
            for (var evidence : e.evidence().entrySet()) {
                out.append("  Evidence ").append(evidence.getKey()).append(": ")
                        .append(DiagnosticsIO.evidencePath(i + 1, ++channel)).append(" (")
                        .append(evidence.getValue().getBytes(StandardCharsets.UTF_8).length).append(" UTF-8 bytes)\n");
            }
        }
        return out.toString();
    }

    private static void optional(StringBuilder out, String label, String value) {
        if (!value.isEmpty()) { field(out, label, value); }
    }

    private static void field(StringBuilder out, String label, String value) {
        out.append(label).append(": ").append(value.replace("\n", "\n  ")).append('\n');
    }
}

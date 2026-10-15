package ui.gui;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import report.diagnostics.DiagnosticEntry;
import report.diagnostics.DiagnosticsFormatter;
import report.diagnostics.RunDiagnostics;

/** AI-assisted with Codex: a read-only diagnostic view with original record numbering and explicit unknowns. */
final class DiagnosticsViewModel {
    enum Resolution {
        ALL("All resolutions"), AUTO_FIXED("Auto-fixed"), NOT_FIXED("Not auto-fixed"),
        UNKNOWN("Not applicable / unavailable");

        private final String label;
        Resolution(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    record Row(int number, DiagnosticEntry entry) { }

    private final RunDiagnostics report;
    private final Path folder;
    private final String context;

    DiagnosticsViewModel(RunDiagnostics report, Path folder, String context) {
        this.report = java.util.Objects.requireNonNull(report);
        this.folder = java.util.Objects.requireNonNull(folder).toAbsolutePath().normalize();
        this.context = java.util.Objects.requireNonNull(context);
    }

    List<String> students() {
        return report.entries().stream().map(DiagnosticEntry::student).filter(s -> !s.isBlank()).distinct().sorted().toList();
    }

    List<String> stages() {
        return report.entries().stream().map(DiagnosticEntry::stage).filter(s -> !s.isBlank()).distinct().toList();
    }

    // Null filters mean all records. Usernames are literal identifiers, including any archive term prefix.
    List<Row> rows(String student, String stage, Resolution resolution) {
        List<Row> selected = new ArrayList<>();
        for (int i = 0; i < report.entries().size(); i++) {
            DiagnosticEntry entry = report.entries().get(i);
            if ((student == null || entry.student().equals(student))
                    && (stage == null || entry.stage().equals(stage)) && matches(entry, resolution)) {
                selected.add(new Row(i + 1, entry));
            }
        }
        return List.copyOf(selected);
    }

    private static boolean matches(DiagnosticEntry entry, Resolution resolution) {
        return switch (resolution) {
            case ALL -> true;
            case AUTO_FIXED -> Boolean.TRUE.equals(entry.autoFixed());
            case NOT_FIXED -> Boolean.FALSE.equals(entry.autoFixed());
            case UNKNOWN -> entry.autoFixed() == null;
        };
    }

    static String resolution(DiagnosticEntry entry) {
        return entry.autoFixed() == null ? Resolution.UNKNOWN.toString()
                : entry.autoFixed() ? Resolution.AUTO_FIXED.toString() : Resolution.NOT_FIXED.toString();
    }

    String details(Row row) {
        return "Record " + row.number() + "\n" + DiagnosticsFormatter.entryDetails(row.entry());
    }

    String context() {
        String coverage = switch (report.coverage()) {
            case UNAVAILABLE -> "Diagnostics are unavailable. Missing records do not establish that this run was clean.";
            case PARTIAL -> "Evidence is partial. Additional diagnostics or original output may be unavailable.";
            case COMPLETE -> "All captured evidence is included; output remains subject to execution capture limits.";
        };
        String clean = report.coverage() == RunDiagnostics.Coverage.COMPLETE
                && report.severityCounts().get(DiagnosticEntry.Severity.ERROR) == 0
                && report.severityCounts().get(DiagnosticEntry.Severity.WARNING) == 0
                        ? "\nNo warnings or errors were recorded." : "";
        return context + "\nFolder: " + folder + "\nSaved run: " + known(report.runId())
                + " | Attempt: " + known(report.attemptId())
                + "\nOutcome: " + report.outcome() + " | Coverage: " + report.coverage()
                + "\nStarted: " + known(report.startedAt()) + " | Finished: " + known(report.finishedAt())
                + "\nSource: " + report.source() + "\n" + DiagnosticsFormatter.summary(report)
                + "\n" + coverage + clean
                + "\nFilters affect this viewer only; grading results and saved reports remain unchanged.";
    }

    private static String known(Object value) {
        return value == null || value.toString().isEmpty() ? "Unavailable" : value.toString();
    }
}

package report.diagnostics;

import java.util.*;
import java.time.Instant;

/* Captured evidence for one attempt; coverage describes evidence availability, not whether grading passed. */
// Immutable sorted snapshots have stable reports and explicit legacy limitations.
public record RunDiagnostics(String attemptId, String runId, Outcome outcome, Coverage coverage,
        Instant startedAt, Instant finishedAt, String source, List<DiagnosticEntry> entries) {

    public enum Outcome { RUNNING, COMPLETED, FAILED, CANCELLED }
    public enum Coverage { COMPLETE, PARTIAL, UNAVAILABLE }

    public RunDiagnostics {
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(coverage, "coverage");
        attemptId = attemptId == null ? "" : attemptId;
        if (coverage != Coverage.UNAVAILABLE && attemptId.isBlank()) {
            throw new IllegalArgumentException("Attempt id must not be blank when diagnostics are available");
        }
        runId = runId == null ? "" : runId;
        if (coverage != Coverage.UNAVAILABLE) { Objects.requireNonNull(startedAt, "startedAt"); }
        if (coverage != Coverage.UNAVAILABLE && outcome != Outcome.RUNNING && finishedAt == null) {
            throw new IllegalArgumentException("A terminal diagnostic report requires a finish time");
        }
        if (startedAt != null && finishedAt != null && finishedAt.isBefore(startedAt)) {
            throw new IllegalArgumentException("Diagnostic finish time precedes its start");
        }
        source = source == null ? "" : source;
        List<DiagnosticEntry> sorted = new ArrayList<>(List.copyOf(entries));
        sorted.sort(DiagnosticEntry.ordering());
        entries = List.copyOf(sorted);
    }

    /* Old saved runs do not reveal attempt identity or exact instants; do not manufacture them. */
    public static RunDiagnostics unavailable(String runId, String source) {
        return new RunDiagnostics("", runId, Outcome.COMPLETED, Coverage.UNAVAILABLE, null, null, source, List.of());
    }

    public RunDiagnostics withRunId(String value) {
        return new RunDiagnostics(attemptId, value, outcome, coverage, startedAt, finishedAt, source, entries);
    }

    public RunDiagnostics withOutcome(Outcome value, Instant finished) {
        return new RunDiagnostics(attemptId, runId, value, coverage, startedAt, finished, source, entries);
    }

    public RunDiagnostics withCoverage(Coverage value) {
        return new RunDiagnostics(attemptId, runId, outcome, value, startedAt, finishedAt, source, entries);
    }

    public Map<DiagnosticEntry.Severity, Long> severityCounts() {
        Map<DiagnosticEntry.Severity, Long> counts = new EnumMap<>(DiagnosticEntry.Severity.class);
        for (var severity : DiagnosticEntry.Severity.values()) { counts.put(severity, 0L); }
        for (DiagnosticEntry entry : entries) {
            counts.put(entry.severity(), counts.get(entry.severity()) + 1);
        }
        return Collections.unmodifiableMap(counts);
    }

    public Map<String, Long> codeCounts() {
        List<String> codes = new ArrayList<>();
        for (DiagnosticEntry entry : entries) {
            codes.add(entry.code());
        }
        Collections.sort(codes);
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String code : codes) {
            counts.put(code, counts.getOrDefault(code, 0L) + 1);
        }
        return Collections.unmodifiableMap(counts);
    }

    /* Distinct nonblank student identities mentioned in this report; excludes batch-only messages. */
    public Set<String> affectedStudents() {
        Set<String> students = new TreeSet<>();
        for (DiagnosticEntry entry : entries) {
            if (!entry.student().isBlank()) {
                students.add(entry.student());
            }
        }
        return Collections.unmodifiableSet(students);
    }
}

package report.diagnostics;

import java.time.Instant;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Captured evidence for one attempt; coverage describes evidence availability, not whether grading passed. */
// AI-assisted with Codex: immutable sorted snapshots have stable reports and explicit legacy limitations.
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
        entries = Objects.requireNonNull(entries, "entries").stream()
                .map(e -> Objects.requireNonNull(e, "diagnostic entry"))
                .sorted(DiagnosticEntry.ordering()).toList();
    }

    /** Old saved runs do not reveal attempt identity or exact instants; do not manufacture them. */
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
        entries.forEach(e -> counts.merge(e.severity(), 1L, Long::sum));
        return Collections.unmodifiableMap(counts);
    }

    public Map<String, Long> codeCounts() {
        Map<String, Long> counts = new TreeMap<>();
        entries.forEach(e -> counts.merge(e.code(), 1L, Long::sum));
        return Collections.unmodifiableMap(counts);
    }

    /** Distinct nonblank student identities mentioned in this report; excludes batch-only messages. */
    public Set<String> affectedStudents() {
        Set<String> students = new TreeSet<>();
        entries.stream().map(DiagnosticEntry::student).filter(s -> !s.isBlank()).forEach(students::add);
        return Collections.unmodifiableSet(students);
    }
}

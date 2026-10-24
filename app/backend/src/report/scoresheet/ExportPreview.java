package report.scoresheet;

import java.util.*;
import java.nio.file.Path;

/** Immutable reconciliation result. Only the exporter can construct a validated preview. */
public final class ExportPreview {
    public record Change(int rowNumber, String username, String before, String after) { }

    private final String runId;
    private final Path source;
    private final List<List<String>> rows;
    private final int matchedCount;
    private final List<Change> changes;
    private final List<String> warnings;
    private final List<String> conflicts;

    // AI-assisted with Codex: snapshot all values so preview and write use exactly the same result.
    ExportPreview(String runId, Path source, List<List<String>> rows, int matchedCount,
            List<Change> changes, List<String> warnings, List<String> conflicts) {
        this.runId = runId;
        this.source = source;
        List<List<String>> copiedRows = new ArrayList<>();
        for (List<String> row : rows) {
            copiedRows.add(List.copyOf(row));
        }
        this.rows = List.copyOf(copiedRows);
        this.matchedCount = matchedCount;
        this.changes = List.copyOf(changes);
        this.warnings = List.copyOf(warnings);
        this.conflicts = List.copyOf(conflicts);
    }

    public String runId() { return runId; }
    public Path source() { return source; }
    public int rowCount() { return rows.size(); }
    public int matchedCount() { return matchedCount; }
    public List<Change> changes() { return changes; }
    public List<String> warnings() { return warnings; }
    public List<String> conflicts() { return conflicts; }
    public boolean canExport() { return matchedCount > 0 && conflicts.isEmpty(); }
    List<List<String>> rows() { return rows; }
}

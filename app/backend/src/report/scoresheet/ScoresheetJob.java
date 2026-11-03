package report.scoresheet;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import config.AppConfig;
import grader.GraderSettings;
import marking.ResultStore;

/*
 * Fills one course scoresheet template in a separate JVM for the Javelit interface.
 * Arguments: config file, saved run (id or folder), template CSV, destination CSV.
 *
 * Prints the reconciliation preview, then writes the destination only when nothing conflicts.
 * The destination must not exist yet, and it may not sit inside the results folder or the run.
 * Exit codes: 0 written, 1 blocked or failed, 2 invalid arguments.
 */
public final class ScoresheetJob {

    private ScoresheetJob() {
    }

    public static void main(String[] args) {
        int code = execute(args, System.out, System.err);
        if (code != 0) {
            System.exit(code);
        }
    }

    public static int execute(String[] args, PrintStream out, PrintStream err) {
        if (args.length != 4) {
            err.println("Error: A scoresheet job requires config, run, template and destination paths.");
            return 2;
        }
        try {
            Path configFile = Path.of(args[0]);
            if (!Files.isRegularFile(configFile)) {
                throw new IOException("Config file not found: " + configFile.toAbsolutePath());
            }
            AppConfig config = AppConfig.load(configFile);
            ResultStore store = new ResultStore(GraderSettings.from(config).resultsDir());
            Path run = store.resolveRun(args[1]);
            ScoresheetExporter exporter = new ScoresheetExporter();
            ExportPreview preview = exporter.preview(store.load(run), ScoresheetTemplate.load(Path.of(args[2])));
            printPreview(preview, out, err);
            if (!preview.canExport()) {
                err.println("Course scoresheet export blocked by conflicts; no file was written.");
                return 1;
            }
            Path destination = Path.of(args[3]);
            exporter.write(preview, destination, List.of(store.root(), run), false);
            out.println("Course scoresheet for run " + preview.runId() + " written to " + destination.toAbsolutePath());
            return 0;
        } catch (IOException | IllegalStateException | IllegalArgumentException e) {
            err.println("Error: " + e.getMessage());
            return 1;
        }
    }

    // Every proposed mark change is listed before anything is written.
    private static void printPreview(ExportPreview preview, PrintStream out, PrintStream err) {
        out.println("Course scoresheet preview for run " + preview.runId());
        out.println("Template: " + preview.source());
        out.println("Scope: matching students in the existing scoresheet rows. No new rows are added.");
        out.printf("Template rows: %d | matched: %d | changes: %d%n",
                preview.rowCount(), preview.matchedCount(), preview.changes().size());
        for (ExportPreview.Change change : preview.changes()) {
            out.printf("  Row %d %s: %s -> %s%n", change.rowNumber(), visibleCell(change.username()),
                    visibleCell(change.before()), visibleCell(change.after()));
        }
        for (String warning : preview.warnings()) {
            out.println("Warning: " + warning);
        }
        for (String conflict : preview.conflicts()) {
            err.println("Conflict: " + conflict);
        }
    }

    private static String visibleCell(String value) {
        return value.isEmpty() ? "(blank)" : "\"" + value.replace("\\", "\\\\")
                .replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t")
                .replace("\"", "\\\"") + "\"";
    }
}

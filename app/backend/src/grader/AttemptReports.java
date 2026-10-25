package grader;

import java.util.*;
import java.io.IOException;
import java.nio.file.*;

import filesystem.FileTree;
import report.diagnostics.*;

final class AttemptReports {
    private AttemptReports() {
    }

    @FunctionalInterface
    interface Writer {
        void write(RunDiagnostics report, Path folder) throws IOException;
    }

    @FunctionalInterface
    interface TemporaryFolder {
        Path create() throws IOException;
    }

    static Path save(RunDiagnostics report, Path validatedResults) throws IOException {
        return save(report, validatedResults, new AttemptReports.Writer() {
            @Override
            public void write(RunDiagnostics report, Path folder) throws IOException {
                DiagnosticsIO.write(report, folder);
            }
        }, new AttemptReports.TemporaryFolder() {
            @Override
            public Path create() throws IOException {
                return Files.createTempDirectory("autograder-attempt-");
            }
        });
    }

    /**
     * Test boundaries permit real I/O failure checks without relying on platform
     * permission behaviour.
     */
    static Path save(RunDiagnostics report, Path validatedResults, Writer writer, TemporaryFolder temporary)
            throws IOException {
        IOException preferredFailure = null;
        if (validatedResults != null) {
            Path stage = null;
            try {
                Path root = PreparedInputs.canonical(validatedResults);
                if (!root.equals(validatedResults)) {
                    throw new IOException("Validated results location changed: " + validatedResults);
                }
                Files.createDirectories(root);
                Path attempts = root.resolve(".attempts");
                Files.createDirectories(attempts);
                // A link into another results child is still outside this attempt directory's
                // ownership.
                if (!Files.isDirectory(attempts, LinkOption.NOFOLLOW_LINKS)
                        || !attempts.toRealPath().equals(attempts)) {
                    throw new IOException(
                            "Attempt-report directory is not the dedicated validated location: " + attempts);
                }
                stage = Files.createTempDirectory(attempts, ".pending-");
                writer.write(report, stage);
                Path destination = attempts.resolve(UUID.randomUUID().toString());
                Files.move(stage, destination, StandardCopyOption.ATOMIC_MOVE);
                return destination;
            } catch (IOException failure) {
                preferredFailure = failure;
                if (stage != null) {
                    try {
                        FileTree.deleteRecursively(stage);
                    } catch (IOException cleanup) {
                        failure.addSuppressed(cleanup);
                    }
                }
            }
        }
        Path fallback = null;
        try {
            fallback = temporary.create();
            var entries = new ArrayList<>(report.entries());
            entries.add(DiagnosticEntry.message("SAVING", "DIAGNOSTIC_TEMPORARY_FALLBACK",
                    DiagnosticEntry.Severity.WARNING, preferredFailure == null
                            ? "Results storage was not validated; this attempt report is retained in temporary storage"
                            : "Could not save attempt diagnostics in results storage: " + preferredFailure));
            RunDiagnostics withLocation = new RunDiagnostics(report.attemptId(), report.runId(), report.outcome(),
                    report.coverage(), report.startedAt(), report.finishedAt(), report.source(), entries);
            writer.write(withLocation, fallback);
            return fallback;
        } catch (IOException failure) {
            if (preferredFailure != null) {
                failure.addSuppressed(preferredFailure);
            }
            if (fallback != null) {
                try {
                    FileTree.deleteRecursively(fallback);
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw failure;
        }
    }
}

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

    static Path save(RunDiagnostics report, Path resultsDirectory) throws IOException {
        Writer writer = new Writer() {
            @Override
            public void write(RunDiagnostics report, Path folder) throws IOException {
                DiagnosticsIO.write(report, folder);
            }
        };
        TemporaryFolder temporaryFolder = new TemporaryFolder() {
            @Override
            public Path create() throws IOException {
                return Files.createTempDirectory("autograder-attempt-");
            }
        };
        return save(report, resultsDirectory, writer, temporaryFolder);
    }

    /**
     * Test boundaries permit real I/O failure checks without relying on platform
     * permission behaviour.
     */
    static Path save(RunDiagnostics report, Path resultsDirectory, Writer writer, TemporaryFolder temporaryFolder)
            throws IOException {
        IOException resultsSaveError = null;
        if (resultsDirectory != null) {
            Path pendingFolder = null;
            try {
                Path resolvedResultsDirectory = PreparedInputs.resolveRealPath(resultsDirectory);
                if (!resolvedResultsDirectory.equals(resultsDirectory)) {
                    throw new IOException("Validated results location changed: " + resultsDirectory);
                }

                Path attemptsDirectory = resultsDirectory.resolve(".attempts");
                Files.createDirectories(attemptsDirectory);
                // Keep attempt reports out of other folders, including saved grading runs.
                if (!Files.isDirectory(attemptsDirectory, LinkOption.NOFOLLOW_LINKS)
                        || !attemptsDirectory.toRealPath().equals(attemptsDirectory)) {
                    throw new IOException(
                            "Attempt-report directory is not the dedicated validated location: " + attemptsDirectory);
                }

                pendingFolder = Files.createTempDirectory(attemptsDirectory, ".pending-");
                writer.write(report, pendingFolder);
                Path savedFolder = attemptsDirectory.resolve(UUID.randomUUID().toString());
                Files.move(pendingFolder, savedFolder, StandardCopyOption.ATOMIC_MOVE);
                return savedFolder;
            } catch (IOException saveError) {
                resultsSaveError = saveError;
                deleteIncompleteReport(pendingFolder, saveError);
            }
        }

        Path temporaryReportFolder = null;
        try {
            temporaryReportFolder = temporaryFolder.create();
            String reason = "Results storage was not validated; this attempt report is retained in temporary storage";
            if (resultsSaveError != null) {
                reason = "Could not save attempt diagnostics in results storage: " + resultsSaveError;
            }

            List<DiagnosticEntry> entries = new ArrayList<>(report.entries());
            entries.add(DiagnosticEntry.message("SAVING", "DIAGNOSTIC_TEMPORARY_FALLBACK",
                    DiagnosticEntry.Severity.WARNING, reason));
            RunDiagnostics temporaryReport = new RunDiagnostics(report.attemptId(), report.runId(), report.outcome(),
                    report.coverage(), report.startedAt(), report.finishedAt(), report.source(), entries);
            writer.write(temporaryReport, temporaryReportFolder);
            return temporaryReportFolder;
        } catch (IOException saveError) {
            if (resultsSaveError != null) {
                saveError.addSuppressed(resultsSaveError);
            }
            deleteIncompleteReport(temporaryReportFolder, saveError);
            throw saveError;
        }
    }

    private static void deleteIncompleteReport(Path folder, IOException saveError) {
        if (folder == null) {
            return;
        }
        try {
            FileTree.deleteRecursively(folder);
        } catch (IOException cleanupError) {
            saveError.addSuppressed(cleanupError);
        }
    }
}

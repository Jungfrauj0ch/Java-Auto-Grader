package ui.javelit;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/**
 * Exports a course template through the backend scoresheet job, preserving
 * inputs and cleaning temporary files.
 */
public final class CourseScoresheetExporter {
    private final BackendRunner backend;
    private final Path scratchDirectory;
    private final long timeoutSeconds;

    public CourseScoresheetExporter(BackendRunner backend, Path scratchDirectory, long timeoutSeconds) {
        this.backend = backend;
        this.scratchDirectory = scratchDirectory;
        this.timeoutSeconds = timeoutSeconds;
    }

    /**
     * Checks the file type, content and fixed preview-size boundary before export.
     */
    public static void validateScoresheetTemplate(String filename, byte[] templateBytes) throws IOException {
        if (filename == null || !filename.toLowerCase(Locale.ROOT).endsWith(".csv")) {
            throw new IOException("The template must be a .csv file.");
        }
        if (templateBytes == null || templateBytes.length == 0) {
            throw new IOException("The template is empty.");
        }
        if (templateBytes.length > ReportFiles.PREVIEW_BYTES) {
            throw new IOException("The template exceeds the 2 MiB upload limit.");
        }
    }

    /**
     * Identifies a run and exact uploaded template so previous exports cannot leak
     * into a new selection.
     */
    public static String scoresheetSelectionKey(Path run, String filename, byte[] templateBytes) {
        try {
            String digest = Base64.getUrlEncoder().withoutPadding().encodeToString(
                    java.security.MessageDigest.getInstance("SHA-256").digest(templateBytes));
            return run.toAbsolutePath().normalize() + "\u0000" + filename + "\u0000" + digest;
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Builds the scoresheet job's run, template and destination arguments without
     * shell interpolation.
     */
    public static List<String> scoresheetArguments(Path run, Path template, Path destination) {
        return List.of(run.toAbsolutePath().normalize().toString(),
                template.toAbsolutePath().normalize().toString(),
                destination.toAbsolutePath().normalize().toString());
    }

    /**
     * Exports a snapshot of the upload; temporary files are removed even when
     * execution fails.
     */
    public CourseScoresheet exportCourseScoresheet(Path savedRun, String filename, byte[] templateBytes)
            throws IOException, InterruptedException {
        validateScoresheetTemplate(filename, templateBytes);
        byte[] snapshot = templateBytes.clone();
        Path scratch = Files.createTempDirectory(
                Files.createDirectories(scratchDirectory), "export-");
        Path template = scratch.resolve("template.csv");
        Path destination = scratch.resolve("course-scoresheet.csv");
        Path logFile = scratch.resolve("export.log");
        Throwable failure = null;
        try {
            Files.write(template, snapshot);
            String log = backend.job("report.scoresheet.ScoresheetJob",
                    scoresheetArguments(savedRun, template, destination), logFile, timeoutSeconds);
            return new CourseScoresheet(ReportFiles.readBounded(destination), log);
        } catch (IOException | InterruptedException | RuntimeException | Error e) {
            failure = e;
            throw e;
        } finally {
            cleanupScoresheetFiles(failure, template, destination, logFile, scratch);
        }
    }

    /**
     * Attempts every deletion and preserves the original failure with suppressed
     * cleanup errors.
     */
    public static void cleanupScoresheetFiles(Throwable primaryFailure, Path... paths) throws IOException {
        IOException cleanupFailure = null;
        for (Path path : paths) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException | RuntimeException e) {
                IOException failure = e instanceof IOException io ? io : new IOException("Could not remove " + path, e);
                if (cleanupFailure == null) {
                    cleanupFailure = failure;
                } else {
                    cleanupFailure.addSuppressed(failure);
                }
            }
        }
        if (cleanupFailure != null) {
            if (primaryFailure != null) {
                primaryFailure.addSuppressed(cleanupFailure);
            } else {
                throw cleanupFailure;
            }
        }
    }

    public record CourseScoresheet(String csv, String log) {
    }
}

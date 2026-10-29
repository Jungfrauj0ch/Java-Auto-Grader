package grader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/*
 * Keeps one small file holding the latest progress as "done total message", for the web interface to
 * poll while the batch runs. Each write replaces the whole file, so a reader never sees half a line.
 * Progress is best effort: a failed write never stops grading.
 */
final class ProgressFile {
    /* Matches ui.javelit.BackendRunner.PROGRESS_PROPERTY, which sets it when starting this job. */
    static final String PROPERTY = "autograder.progress";

    private final Path file;

    private ProgressFile(Path file) {
        this.file = file;
    }

    /* The file named by the system property, or null when the job was started without one. */
    static ProgressFile fromSystemProperty() {
        String path = System.getProperty(PROPERTY, "");
        return path.isBlank() ? null : new ProgressFile(Path.of(path));
    }

    synchronized void write(int done, int total, String message) {
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.writeString(temporary, done + " " + total + " " + message.replace('\n', ' '), StandardCharsets.UTF_8);
            try {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            // Leave the previous progress in place; grading carries on.
        }
    }
}

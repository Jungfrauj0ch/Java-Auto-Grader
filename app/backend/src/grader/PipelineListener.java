package grader;

import grading.StudentResult;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;

/**
 * Progress callbacks from {@link GradingPipeline}. Methods may be called from
 * worker threads, so implementations must be thread-safe (the CLI synchronises its printing).
 */
public interface PipelineListener {

    /** Typed stage callback; existing text listeners remain compatible. */
    default void stage(PipelineStage stage) {
        stage(stage.displayName());
    }

    /** A new stage started, e.g. "Arranging submissions". */
    default void stage(String name) {
    }

    /** {@code done} of {@code total} steps in the current stage are finished. */
    default void progress(int done, int total, String message) {
    }

    default void log(String message) {
    }

    default void warn(String message) {
    }

    /** A stable diagnostic code; old UI listeners still receive the readable message. */
    default void warn(String code, String message) { warn(message); }

    /** A completed report folder, including diagnostic-only failed/cancelled attempts. */
    default void diagnosticsSaved(Path folder) { log("Diagnostics saved to " + folder.toAbsolutePath()); }

    /** A student finished grading. */
    default void graded(StudentResult result, int done, int total) {
    }

    /** Polled between steps; return true to stop the run. */
    default boolean isCancelled() {
        return false;
    }

    default void checkCancelled() {
        if (Thread.currentThread().isInterrupted() || isCancelled()) {
            throw new CancellationException("Grading was cancelled");
        }
    }

    PipelineListener NONE = new PipelineListener() {
    };
}

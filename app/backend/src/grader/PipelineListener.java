package grader;

import grading.StudentResult;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;

/*
 * Progress updates from GradingPipeline. Callbacks are delivered one at a time.
 */
public interface PipelineListener {

    /* A new stage started, such as arranging submissions. */
    default void stage(PipelineStage stage) {
        stage(stage.displayName());
    }

    /* Existing CLI listeners receive the readable stage name. */
    default void stage(String name) {
    }

    /* done of total steps in the current stage are finished. */
    default void progress(int done, int total, String message) {
    }

    default void log(String message) {
    }

    default void warn(String message) {
    }

    /* A stable diagnostic code; old UI listeners still receive the readable message. */
    default void warn(String code, String message) {
        warn(message);
    }

    /* A completed report folder, including diagnostic-only failed/cancelled attempts. */
    default void diagnosticsSaved(Path folder) {
        log("Diagnostics saved to " + folder.toAbsolutePath());
    }

    /* A student finished grading. */
    default void graded(StudentResult result, int done, int total) {
    }

    /* Polled between steps; return true to stop the run. */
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

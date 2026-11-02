package grader;

import marking.StudentResult;
import java.util.concurrent.CancellationException;

/**
 * Receives grading progress, messages and completed-student counts.
 * UploadedGradingJob uses these callbacks to update the browser's progress file.
 * Callbacks run one at a time; failures are recorded without discarding saved marks.
 * Default methods do nothing so callers can implement only the updates they need.
 */
public interface PipelineListener {

    /* A new stage started, such as arranging submissions. */
    default void stage(PipelineStage stage) {
    }

    /* done of total steps in the current stage are finished. */
    default void progress(int done, int total, String message) {
    }

    default void log(String message) {
    }

    default void warn(String message) {
    }

    /* Diagnostic reports keep the code; a UI may display just the message. */
    default void warn(String code, String message) {
        warn(message);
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

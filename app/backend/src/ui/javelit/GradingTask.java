package ui.javelit;

import java.nio.file.Path;
import java.util.function.Consumer;

/** One session's cancellable job. The worker never accesses Javelit's thread-local state. */
public final class GradingTask {
    /** Where the worker reports how far it has got. accept(message) starts a step with no count. */
    @FunctionalInterface
    public interface Progress extends Consumer<String> {
        /** done of total items in the current step, e.g. 23 of 60 students; total 0 means no count. */
        void update(String message, int done, int total);

        @Override
        default void accept(String message) {
            update(message, 0, 0);
        }
    }

    @FunctionalInterface
    public interface Work {
        Result run(Progress progress) throws Exception;
    }

    public record Result(Path run, String log, String similarityError) {}

    /** One snapshot of progress, replaced as a whole so a reader never mixes two steps. */
    public record Status(String message, int done, int total) {
        public boolean counted() { return total > 0; }
    }

    private final Thread worker;
    private volatile Status status = new Status("Preparing the uploaded files...", 0, 0);
    private volatile boolean cancellationRequested;
    private volatile boolean done;
    private volatile Result result;
    private volatile Exception failure;

    public GradingTask(Work work) {
        worker = new Thread(() -> {
            try {
                result = work.run((message, done, total) -> status = new Status(message, done, total));
            } catch (Exception error) {
                failure = error;
            } finally {
                done = true;
            }
        }, "uploaded-grading");
        worker.setDaemon(true);
        worker.start();
    }

    public synchronized void cancel() {
        if (!done && !cancellationRequested) {
            cancellationRequested = true;
            worker.interrupt();
        }
    }

    public String message() { return status().message(); }

    /** The latest progress; while cancelling, a message saying so without a count. */
    public Status status() {
        return cancellationRequested && !done ? new Status("Cancelling grading. Please wait...", 0, 0) : status;
    }
    public boolean cancellationRequested() { return cancellationRequested; }
    public boolean done() { return done; }
    public Result result() { return result; }
    public Exception failure() { return failure; }
}

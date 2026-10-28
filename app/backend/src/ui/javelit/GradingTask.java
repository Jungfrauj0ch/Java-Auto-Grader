package ui.javelit;

import java.nio.file.Path;
import java.util.function.Consumer;

/** One session's cancellable job. The worker never accesses Javelit's thread-local state. */
public final class GradingTask {
    @FunctionalInterface
    public interface Work {
        Result run(Consumer<String> progress) throws Exception;
    }

    public record Result(Path run, String log, String similarityError) {}

    private final Thread worker;
    private volatile String message = "Preparing the uploaded files...";
    private volatile boolean cancellationRequested;
    private volatile boolean done;
    private volatile Result result;
    private volatile Exception failure;

    public GradingTask(Work work) {
        worker = new Thread(() -> {
            try {
                result = work.run(stage -> message = stage);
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

    public String message() { return cancellationRequested && !done ? "Cancelling grading. Please wait..." : message; }
    public boolean cancellationRequested() { return cancellationRequested; }
    public boolean done() { return done; }
    public Result result() { return result; }
    public Exception failure() { return failure; }
}

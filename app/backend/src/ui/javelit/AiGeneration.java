package ui.javelit;

import java.io.IOException;
import java.nio.file.Path;

/**
 * One session's AI request, run off the render thread so the page can show progress.
 * Kept outside App.java: it is stored in session state, and a class defined in App.java is
 * redefined on every Javelit hot reload, which breaks the cast of an object stored earlier.
 */
public final class AiGeneration {
    @FunctionalInterface
    public interface Work {
        String run() throws IOException, InterruptedException;
    }

    private final Path run;
    private final String selection;
    private final long timeoutSeconds;
    private final long started = System.nanoTime();
    private final Thread worker;
    private volatile boolean done;
    private volatile boolean cancellationRequested;
    private volatile String response;
    private volatile Exception failure;

    public AiGeneration(Path run, String selection, long timeoutSeconds, Work work) {
        this.run = run;
        this.selection = selection;
        this.timeoutSeconds = timeoutSeconds;
        worker = new Thread(() -> {
            try {
                response = work.run();
            } catch (Exception error) {
                failure = error;
            } finally {
                done = true;
            }
        }, "ai-review");
        worker.setDaemon(true);
        worker.start();
    }

    public Path run() { return run; }
    public String selection() { return selection; }
    public long timeoutSeconds() { return timeoutSeconds; }
    public boolean done() { return done; }
    public boolean cancellationRequested() { return cancellationRequested; }
    /** The backend output; null until done, or if the request failed. */
    public String response() { return response; }
    /** Why the request failed; null if it succeeded or is still running. */
    public Exception failure() { return failure; }
    public long elapsedSeconds() { return (System.nanoTime() - started) / 1_000_000_000L; }

    public synchronized void cancel() {
        if (!done && !cancellationRequested) {
            cancellationRequested = true;
            worker.interrupt(); // BackendRunner stops the backend process when interrupted.
        }
    }
}

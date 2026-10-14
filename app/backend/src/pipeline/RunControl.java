package pipeline;

import java.util.concurrent.CancellationException;

/** AI-assisted with Codex: one-use cancellation token with an atomic boundary before persistence. */
public final class RunControl {
    private boolean started;
    private boolean cancelled;
    private boolean saving;
    private boolean finished;
    private Thread owner;

    /** Returns false once saving or a terminal outcome has begun. */
    public synchronized boolean requestCancellation() {
        if (saving || finished) { return false; }
        cancelled = true;
        if (owner != null) { owner.interrupt(); }
        return true;
    }

    public synchronized boolean isCancellationRequested() { return cancelled; }
    public synchronized boolean isSaving() { return saving && !finished; }

    synchronized void start() {
        if (started) { throw new IllegalStateException("A RunControl can only be used for one run"); }
        started = true;
        owner = Thread.currentThread();
    }

    synchronized void beginSaving() {
        if (cancelled || Thread.currentThread().isInterrupted()) { throw new CancellationException("Grading was cancelled"); }
        saving = true;
    }

    synchronized void finish() { finished = true; owner = null; }
}

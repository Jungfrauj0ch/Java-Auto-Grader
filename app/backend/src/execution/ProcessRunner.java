package execution;

import java.util.*;
import java.io.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.function.BiConsumer;

import model.ProcessEvidence;

/*
 * Starts a command, collects its output, and stops it when its time limit
 * expires.
 */
public class ProcessRunner {
    private static final int NO_EXIT_CODE = -1;
    private static final long POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(25);
    private static final long CLEANUP_NANOS = TimeUnit.SECONDS.toNanos(3);
    private static final Map<Process, Set<ProcessHandle>> RUNNING = new ConcurrentHashMap<>();

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(
                new Runnable() {
                    @Override
                    public void run() {
                        for (var entry : RUNNING.entrySet()) {
                            stopAndWait(entry.getKey(), entry.getValue());
                        }
                    }
                }, "kill-grader-processes"));
    }

    private final long timeoutNanos;
    private final int maxOutputBytes;

    public ProcessRunner(Duration timeout, int maxOutputBytes) {
        Objects.requireNonNull(timeout, "timeout");
        try {
            timeoutNanos = timeout.toNanos();
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("Process timeout is too large", e);
        }
        if (timeoutNanos <= 0 || maxOutputBytes <= 0) {
            throw new IllegalArgumentException("Process timeout and output limit must be positive");
        }
        this.maxOutputBytes = maxOutputBytes;
    }

    public ExecutionResult run(List<String> command, Path workingDir) {
        return run(command, workingDir, null);
    }

    /*
     * Runs a command and notifies an optional observer after cleanup, even if the
     * command fails.
     * Interruption cancels the run; launch and cleanup errors abort grading.
     */
    // Simplified execution flow while preserving timeouts and cleanup.
    public ExecutionResult run(List<String> command, Path workingDir,
            BiConsumer<String, ExecutionResult> observer) {
        if (command == null || command.isEmpty()) {
            throw new IllegalArgumentException("A subprocess command is required");
        }
        if (Thread.currentThread().isInterrupted()) {
            throw cancelled(null);
        }

        long start = System.nanoTime();
        Process process = null;
        Set<ProcessHandle> children = ConcurrentHashMap.newKeySet();
        ProcessOutput stdout = new ProcessOutput(maxOutputBytes);
        ProcessOutput stderr = new ProcessOutput(maxOutputBytes);
        int exitCode = NO_EXIT_CODE;
        boolean timedOut = false;
        boolean captureIncomplete = false;
        Throwable failure = null;

        try {
            process = new ProcessBuilder(command).directory(workingDir.toFile()).start();
            RUNNING.put(process, children);
            stdout.start(process.getInputStream());
            stderr.start(process.getErrorStream());
            process.getOutputStream().close(); // Input requests receive EOF instead of waiting forever.

            timedOut = !waitForExit(process, children);
            if (!timedOut) {
                exitCode = process.exitValue();
            }
        } catch (IOException e) {
            failure = new IllegalStateException("Could not launch or prepare subprocess "
                    + command.get(0) + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failure = cancelled(e);
        } catch (RuntimeException | Error e) {
            failure = e;
        } finally {
            if (process != null) {
                captureIncomplete = true;
                try {
                    boolean stopped = stopAndWait(process, children);
                    boolean stdoutFinished = stdout.finish();
                    boolean stderrFinished = stderr.finish();
                    captureIncomplete = !stdoutFinished || !stderrFinished;

                    if (!stopped) {
                        throw new IllegalStateException(
                                "Could not stop the subprocess within the cleanup deadline (PID " + process.pid()
                                        + ")");
                    }
                    if (captureIncomplete) {
                        throw new IllegalStateException(
                                "Could not finish draining subprocess output after closing its streams");
                    }
                } catch (RuntimeException | Error cleanupFailure) {
                    if (failure == null) {
                        failure = cleanupFailure;
                    } else if (cleanupFailure != failure) {
                        failure.addSuppressed(cleanupFailure);
                    }
                }
            }
        }

        if (failure == null && Thread.currentThread().isInterrupted()) {
            failure = cancelled(null);
        }
        ExecutionResult result = new ExecutionResult(exitCode, stdout.text(), stderr.text(), timedOut,
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start),
                captureIncomplete || stdout.truncated() || stderr.truncated());
        if (observer != null) {
            try {
                observer.accept(outcomeOf(failure, process != null, timedOut, exitCode), result);
            } catch (RuntimeException | Error observerFailure) {
                if (failure == null) {
                    failure = observerFailure;
                } else if (observerFailure != failure) {
                    failure.addSuppressed(observerFailure);
                }
            }
        }

        if (failure instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        return result;
    }

    /*
     * Records child processes while waiting, including children whose parent exits
     * first.
     */
    private boolean waitForExit(Process process, Set<ProcessHandle> children) throws InterruptedException {
        long start = System.nanoTime();
        while (true) {
            try (var descendants = process.descendants()) {
                var iterator = descendants.iterator();
                while (iterator.hasNext()) {
                    children.add(iterator.next());
                }
            }
            long remaining = timeoutNanos - (System.nanoTime() - start);
            if (remaining <= 0) {
                return !process.isAlive();
            }
            if (process.waitFor(Math.min(remaining, POLL_NANOS), TimeUnit.NANOSECONDS)) {
                return true;
            }
        }
    }

    /*
     * Stops the program and its children, even when grading has been interrupted.
     */
    private static boolean stopAndWait(Process process, Set<ProcessHandle> children) {
        boolean interrupted = Thread.interrupted();
        long start = System.nanoTime();
        try {
            try (var descendants = process.descendants()) {
                var iterator = descendants.iterator();
                while (iterator.hasNext()) {
                    children.add(iterator.next());
                }
            }
            for (ProcessHandle child : children) {
                child.destroyForcibly();
            }
            if (process.isAlive()) {
                process.destroyForcibly();
            }

            // Wait for Java to record the main process's exit status.
            while (process.isAlive()) {
                long remaining = CLEANUP_NANOS - (System.nanoTime() - start);
                if (remaining <= 0) {
                    return false;
                }
                try {
                    process.waitFor(remaining, TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            // Child processes share the same cleanup deadline.
            for (ProcessHandle child : children) {
                while (child.isAlive()) {
                    long remaining = CLEANUP_NANOS - (System.nanoTime() - start);
                    if (remaining <= 0) {
                        return false;
                    }
                    try {
                        child.onExit().get(remaining, TimeUnit.NANOSECONDS);
                    } catch (InterruptedException e) {
                        interrupted = true;
                    } catch (ExecutionException | TimeoutException e) {
                        return false;
                    }
                }
            }
            RUNNING.remove(process);
            return true;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static String outcomeOf(Throwable failure, boolean started, boolean timedOut, int exitCode) {
        if (!started) {
            return ProcessEvidence.NOT_STARTED;
        }
        if (failure instanceof CancellationException) {
            return ProcessEvidence.CANCELLED;
        }
        if (failure != null) {
            return ProcessEvidence.FAILED;
        }
        if (timedOut) {
            return ProcessEvidence.TIMEOUT;
        }
        return exitCode == 0 ? ProcessEvidence.COMPLETED : ProcessEvidence.FAILED;
    }

    private static CancellationException cancelled(Throwable cause) {
        CancellationException cancelled = new CancellationException("Subprocess execution was cancelled");
        if (cause != null) {
            cancelled.initCause(cause);
        }
        return cancelled;
    }
}

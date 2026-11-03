package execution;

import java.util.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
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

    /** Output and completion status of one operating-system process. */
    public record Result(int exitCode, String stdout, String stderr,
            boolean timedOut, long durationMs, boolean outputTruncated) {
        public boolean succeeded() {
            return !timedOut && exitCode == 0;
        }
    }

    private static final int NO_EXIT_CODE = -1;
    // Check often enough to discover children before their parent exits.
    private static final Duration CHILD_PROCESS_CHECK_INTERVAL = Duration.ofMillis(25);
    // Bound the time spent waiting for terminated processes to stop.
    private static final Duration PROCESS_STOP_TIMEOUT = Duration.ofSeconds(3);
    private static final Map<Process, Set<ProcessHandle>> ACTIVE_PROCESS_TREES = new ConcurrentHashMap<>();

    static {
        // Java runs this thread during JVM shutdown to stop tracked compilers and testers.
        Thread shutdownCleanup = new Thread(new Runnable() {
            @Override
            public void run() {
                for (var entry : ACTIVE_PROCESS_TREES.entrySet()) {
                    stopProcessTree(entry.getKey(), entry.getValue());
                }
            }
        }, "stop-grading-processes-on-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdownCleanup);
    }

    private final long executionTimeoutNanos;

    public ProcessRunner(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        try {
            executionTimeoutNanos = timeout.toNanos();
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("Process timeout is too large", e);
        }
        if (executionTimeoutNanos <= 0) {
            throw new IllegalArgumentException("Process timeout must be positive");
        }
    }

    public Result run(List<String> command, Path workingDirectory) {
        return run(command, workingDirectory, null);
    }

    /*
     * Runs a command and notifies an optional observer after cleanup, even if the
     * command fails.
     * Interruption cancels the run; launch and cleanup errors abort grading.
     */
    public Result run(List<String> command, Path workingDirectory,
            BiConsumer<String, Result> observer) {
        if (command == null || command.isEmpty()) {
            throw new IllegalArgumentException("A subprocess command is required");
        }
        if (Thread.currentThread().isInterrupted()) {
            throw cancellationException(null);
        }

        // Measure elapsed time with a monotonic clock, unaffected by clock adjustments.
        long executionStartNanos = System.nanoTime();
        Process process = null;
        Set<ProcessHandle> childProcesses = ConcurrentHashMap.newKeySet();
        ProcessOutput stdout = new ProcessOutput();
        ProcessOutput stderr = new ProcessOutput();
        int exitCode = NO_EXIT_CODE;
        boolean timedOut = false;
        boolean captureIncomplete = false;
        Throwable failure = null;

        try {
            process = new ProcessBuilder(command).directory(workingDirectory.toFile()).start();
            ACTIVE_PROCESS_TREES.put(process, childProcesses);
            stdout.start(process.getInputStream());
            stderr.start(process.getErrorStream());
            process.getOutputStream().close(); // Input requests receive EOF instead of waiting forever.

            long waitStartNanos = System.nanoTime();
            while (true) {
                // Track children before the parent exits so cleanup can still stop them.
                try (var descendants = process.descendants()) {
                    var iterator = descendants.iterator();
                    while (iterator.hasNext()) {
                        childProcesses.add(iterator.next());
                    }
                }
                long remainingNanos = executionTimeoutNanos - (System.nanoTime() - waitStartNanos);
                if (remainingNanos <= 0) {
                    timedOut = process.isAlive();
                    break;
                }
                long nextCheckNanos = Math.min(remainingNanos, CHILD_PROCESS_CHECK_INTERVAL.toNanos());
                if (process.waitFor(nextCheckNanos, TimeUnit.NANOSECONDS)) {
                    break;
                }
            }
            if (!timedOut) {
                exitCode = process.exitValue();
            }
        } catch (IOException e) {
            failure = new IllegalStateException("Could not launch or prepare subprocess "
                    + command.get(0) + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failure = cancellationException(e);
        } catch (RuntimeException | Error e) {
            failure = e;
        } finally {
            if (process != null) {
                captureIncomplete = true;
                try {
                    boolean stopped = stopProcessTree(process, childProcesses);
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
                                "Could not finish reading process output");
                    }
                } catch (RuntimeException | Error cleanupFailure) {
                    failure = keepOriginalFailure(failure, cleanupFailure);
                }
            }
        }

        if (failure == null && Thread.currentThread().isInterrupted()) {
            failure = cancellationException(null);
        }
        Result result = new Result(exitCode, stdout.text(), stderr.text(), timedOut,
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - executionStartNanos),
                captureIncomplete || stdout.truncated() || stderr.truncated());
        if (observer != null) {
            try {
                String outcome;
                if (process == null) {
                    outcome = ProcessEvidence.NOT_STARTED;
                } else if (failure instanceof CancellationException) {
                    outcome = ProcessEvidence.CANCELLED;
                } else if (failure != null) {
                    outcome = ProcessEvidence.FAILED;
                } else if (timedOut) {
                    outcome = ProcessEvidence.TIMEOUT;
                } else if (exitCode == 0) {
                    outcome = ProcessEvidence.COMPLETED;
                } else {
                    outcome = ProcessEvidence.FAILED;
                }
                observer.accept(outcome, result);
            } catch (RuntimeException | Error observerFailure) {
                failure = keepOriginalFailure(failure, observerFailure);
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
     * Stops the program and its children, even when grading has been interrupted.
     */
    private static boolean stopProcessTree(Process process, Set<ProcessHandle> childProcesses) {
        boolean interrupted = Thread.interrupted();
        long stopStartNanos = System.nanoTime();
        try {
            try (var descendants = process.descendants()) {
                var iterator = descendants.iterator();
                while (iterator.hasNext()) {
                    childProcesses.add(iterator.next());
                }
            }
            for (ProcessHandle child : childProcesses) {
                child.destroyForcibly();
            }
            if (process.isAlive()) {
                process.destroyForcibly();
            }

            // Wait for Java to record the main process's exit status.
            while (process.isAlive()) {
                long remainingNanos = PROCESS_STOP_TIMEOUT.toNanos() - (System.nanoTime() - stopStartNanos);
                if (remainingNanos <= 0) {
                    return false;
                }
                try {
                    process.waitFor(remainingNanos, TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            // Child processes share the same cleanup deadline.
            for (ProcessHandle child : childProcesses) {
                while (child.isAlive()) {
                    long remainingNanos = PROCESS_STOP_TIMEOUT.toNanos() - (System.nanoTime() - stopStartNanos);
                    if (remainingNanos <= 0) {
                        return false;
                    }
                    try {
                        child.onExit().get(remainingNanos, TimeUnit.NANOSECONDS);
                    } catch (InterruptedException e) {
                        interrupted = true;
                    } catch (ExecutionException | TimeoutException e) {
                        return false;
                    }
                }
            }
            ACTIVE_PROCESS_TREES.remove(process);
            return true;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // Keep the original error; cleanup and observer errors remain available as context.
    private static Throwable keepOriginalFailure(Throwable original, Throwable additional) {
        if (original == null) {
            return additional;
        }
        if (original != additional) {
            original.addSuppressed(additional);
        }
        return original;
    }

    private static CancellationException cancellationException(Throwable cause) {
        CancellationException cancellation = new CancellationException("Subprocess execution was cancelled");
        if (cause != null) {
            cancellation.initCause(cause);
        }
        return cancellation;
    }

    /* Keeps a bounded prefix while continuing to read all output, so the child cannot block on a full pipe. */
    private static final class ProcessOutput {
        private static final int BUFFER_SIZE = 8192;
        private static final int MAX_OUTPUT_BYTES = 1_000_000;
        private static final long OUTPUT_WAIT_MILLIS = 1000;

        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private InputStream input;
        private Thread reader;
        private volatile boolean truncated;

        void start(InputStream input) {
            this.input = input;
            reader = new Thread(new Runnable() {
                @Override
                public void run() {
                    byte[] chunk = new byte[BUFFER_SIZE];
                    try (InputStream stream = ProcessOutput.this.input) {
                        int count;
                        while ((count = stream.read(chunk)) != -1) {
                            int room = MAX_OUTPUT_BYTES - buffer.size();
                            buffer.write(chunk, 0, Math.min(room, count));
                            if (count > room) {
                                truncated = true;
                            }
                        }
                    } catch (IOException ignored) {
                    }
                }
            }, "grader-process-output");
            reader.setDaemon(true);
            reader.start();
        }

        String text() {
            return buffer.toString(StandardCharsets.UTF_8);
        }

        boolean truncated() {
            return truncated;
        }

        boolean finish() {
            if (reader == null || waitForThread(reader)) {
                return true;
            }
            // Closing a pipe can also block, so do it on a separate daemon thread.
            Thread closer = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        input.close();
                    } catch (IOException ignored) {
                        // The process may already have closed the pipe.
                    }
                }
            }, "close-grader-process-output");
            closer.setDaemon(true);
            closer.start();
            waitForThread(reader);
            waitForThread(closer);
            return false;
        }

        private static boolean waitForThread(Thread thread) {
            boolean interrupted = Thread.interrupted();
            long start = System.nanoTime();
            try {
                while (thread.isAlive()) {
                    long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                    long remaining = OUTPUT_WAIT_MILLIS - elapsed;
                    if (remaining <= 0) {
                        return false;
                    }
                    try {
                        thread.join(remaining);
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
                return true;
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
}

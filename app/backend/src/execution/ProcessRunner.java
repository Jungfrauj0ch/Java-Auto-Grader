package execution;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Runs a subprocess with bounded captured output and a wall-clock timeout. */
public class ProcessRunner {
    private static final int NO_EXIT_CODE = -1;
    private static final long POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(25);
    private static final long CLEANUP_NANOS = TimeUnit.SECONDS.toNanos(3);
    private static final long DRAIN_NANOS = TimeUnit.SECONDS.toNanos(1);
    private static final Set<ProcessTree> LIVE = ConcurrentHashMap.newKeySet();

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(
                () -> LIVE.forEach(ProcessTree::stopAndWait), "kill-grader-processes"));
    }

    private final long timeoutNanos;
    private final int maxOutputBytes;

    public ProcessRunner(Duration timeout, int maxOutputBytes) {
        Objects.requireNonNull(timeout, "timeout");
        try {
            this.timeoutNanos = timeout.toNanos();
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("Process timeout is too large", e);
        }
        if (timeoutNanos <= 0 || maxOutputBytes <= 0) {
            throw new IllegalArgumentException("Process timeout and output limit must be positive");
        }
        this.maxOutputBytes = maxOutputBytes;
    }

    /**
     * @throws CancellationException when interrupted, after bounded subprocess cleanup
     * @throws IllegalStateException for launch or cleanup failures, which must not become student marks
     */
    // AI-assisted with Codex: bounded concurrent draining, process-tree cleanup and cancellation.
    public ExecutionResult run(List<String> command, Path workingDir) {
        if (command == null || command.isEmpty()) {
            throw new IllegalArgumentException("A subprocess command is required");
        }
        checkCancellation();
        long start = System.nanoTime();
        ProcessTree tree = null;
        OutputCollector out = null;
        OutputCollector err = null;
        boolean finished = false;
        int exitCode = NO_EXIT_CODE;
        try {
            Process process = new ProcessBuilder(command).directory(workingDir.toFile()).start();
            tree = new ProcessTree(process);
            LIVE.add(tree);
            out = OutputCollector.start(process.getInputStream(), maxOutputBytes);
            err = OutputCollector.start(process.getErrorStream(), maxOutputBytes);
            process.getOutputStream().close(); // Student input sees EOF instead of waiting for the UI.
            long waitStart = System.nanoTime();
            while (true) {
                tree.captureDescendants();
                long remaining = timeoutNanos - (System.nanoTime() - waitStart);
                if (remaining <= 0) {
                    finished = !process.isAlive();
                    break;
                }
                if (process.waitFor(Math.min(remaining, POLL_NANOS), TimeUnit.NANOSECONDS)) {
                    finished = true;
                    break;
                }
            }
            if (finished) {
                exitCode = process.exitValue();
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not launch or prepare subprocess "
                    + command.get(0) + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (tree != null) {
                String cleanupFailure = tree.stopAndWait();
                // Give readers time for EOF, then close inherited pipes without an unbounded join.
                boolean outFinished = out == null || out.finish();
                boolean errFinished = err == null || err.finish();
                if (cleanupFailure == null) {
                    LIVE.remove(tree);
                }
                if (cleanupFailure != null || !outFinished || !errFinished) {
                    throw new IllegalStateException(cleanupFailure != null ? cleanupFailure
                            : "Could not finish draining subprocess output after closing its streams");
                }
            }
        }
        checkCancellation();
        return new ExecutionResult(exitCode, out == null ? "" : out.text(), err == null ? "" : err.text(),
                !finished, elapsedMillis(start),
                (out != null && out.truncated) || (err != null && err.truncated));
    }

    private static void checkCancellation() {
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Subprocess execution was cancelled");
        }
    }

    private static long elapsedMillis(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    private static boolean awaitThread(Thread thread, long timeoutNanos) {
        boolean interrupted = Thread.interrupted();
        long start = System.nanoTime();
        try {
            while (thread.isAlive()) {
                long remaining = timeoutNanos - (System.nanoTime() - start);
                if (remaining <= 0) {
                    return false;
                }
                try {
                    TimeUnit.NANOSECONDS.timedJoin(thread, remaining);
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

    private static final class ProcessTree {
        private final Process process;
        private final Set<ProcessHandle> descendants = ConcurrentHashMap.newKeySet();

        ProcessTree(Process process) {
            this.process = process;
        }

        void captureDescendants() {
            process.descendants().forEach(descendants::add);
        }

        // AI-assisted with Codex: finish cleanup even if the caller has been interrupted.
        String stopAndWait() {
            boolean interrupted = Thread.interrupted();
            long start = System.nanoTime();
            try {
                captureDescendants();
                descendants.forEach(ProcessHandle::destroyForcibly);
                if (process.isAlive()) {
                    process.destroyForcibly();
                }
                while (process.isAlive()) {
                    long remaining = CLEANUP_NANOS - (System.nanoTime() - start);
                    if (remaining <= 0) {
                        break;
                    }
                    try {
                        process.waitFor(remaining, TimeUnit.NANOSECONDS);
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
                for (ProcessHandle child : descendants) {
                    while (child.isAlive()) {
                        child.destroyForcibly();
                        long remaining = CLEANUP_NANOS - (System.nanoTime() - start);
                        if (remaining <= 0) {
                            break;
                        }
                        try {
                            child.onExit().get(remaining, TimeUnit.NANOSECONDS);
                        } catch (InterruptedException e) {
                            interrupted = true;
                        } catch (ExecutionException | TimeoutException e) {
                            break;
                        }
                    }
                }
                return process.isAlive() || descendants.stream().anyMatch(ProcessHandle::isAlive)
                        ? "Could not stop the subprocess tree within the cleanup deadline (PID " + process.pid() + ")"
                        : null;
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    /** Keeps only the configured prefix while draining all bytes to avoid a full pipe. */
    private static final class OutputCollector {
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private final InputStream input;
        private final Thread thread;
        private boolean truncated;

        private OutputCollector(InputStream input, int limit) {
            this.input = input;
            thread = new Thread(() -> drain(input, limit), "grader-process-output");
            thread.setDaemon(true);
        }

        static OutputCollector start(InputStream input, int limit) {
            OutputCollector collector = new OutputCollector(input, limit);
            collector.thread.start();
            return collector;
        }

        private void drain(InputStream input, int limit) {
            byte[] chunk = new byte[8192];
            try (input) {
                int count;
                while ((count = input.read(chunk)) != -1) {
                    int room = limit - buffer.size();
                    buffer.write(chunk, 0, Math.min(room, count));
                    truncated |= count > room;
                }
            } catch (IOException ignored) {
                // A forced process exit can close its pipe; retain all bytes already read.
            }
        }

        String text() {
            return buffer.toString(StandardCharsets.UTF_8);
        }

        boolean finish() {
            if (awaitThread(thread, DRAIN_NANOS)) {
                return true;
            }
            // Some process-pipe implementations serialize close with read. Bound that close too.
            Thread closer = new Thread(() -> {
                try {
                    input.close();
                } catch (IOException ignored) {
                    // A terminated process may already have closed the pipe.
                }
            }, "close-grader-process-output");
            closer.setDaemon(true);
            closer.start();
            awaitThread(thread, DRAIN_NANOS);
            awaitThread(closer, DRAIN_NANOS);
            // Forced closure cannot prove a complete capture; abort instead of grading incomplete output.
            return false;
        }
    }
}

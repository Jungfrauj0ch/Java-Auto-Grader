package execution;

import java.util.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.function.BiConsumer;

import model.ProcessEvidence;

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
     * @throws CancellationException when interrupted, after bounded subprocess
     *                               cleanup
     * @throws IllegalStateException for launch or cleanup failures, which must not
     *                               become student marks
     */
    // AI-assisted with Codex: bounded concurrent draining, process-tree cleanup and
    // cancellation.
    public ExecutionResult run(List<String> command, Path workingDir) {
        return run(command, workingDir, (outcome, evidence) -> {
        });
    }

    /**
     * Observes one bounded snapshot after cleanup, including unsuccessful attempts,
     * before returning
     * or propagating failure. Outcomes are COMPLETED, FAILED, TIMEOUT, CANCELLED or
     * NOT_STARTED.
     * Observer failures never replace an existing subprocess failure.
     */
    // AI-assisted with Codex: preserve phase evidence even when an interrupted
    // process has no return value.
    public ExecutionResult run(List<String> command, Path workingDir,
            BiConsumer<String, ExecutionResult> observer) {
        Objects.requireNonNull(observer, "observer");
        if (command == null || command.isEmpty()) {
            throw new IllegalArgumentException("A subprocess command is required");
        }
        checkCancellation();
        long start = System.nanoTime();
        ProcessTree tree = null;
        OutputCollector out = null;
        OutputCollector err = null;
        boolean timedOut = false;
        boolean captureIncomplete = false;
        int exitCode = NO_EXIT_CODE;
        Throwable failure = null;
        try {
            Process process = new ProcessBuilder(command).directory(workingDir.toFile()).start();
            tree = new ProcessTree(process);
            LIVE.add(tree);
            out = OutputCollector.start(process.getInputStream(), maxOutputBytes);
            err = OutputCollector.start(process.getErrorStream(), maxOutputBytes);
            process.getOutputStream().close(); // Student input sees EOF instead of waiting for the UI.
            if (waitForExit(process, tree)) {
                exitCode = process.exitValue();
            } else {
                timedOut = true;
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
            if (tree != null) {
                Cleanup cleanup = cleanUp(tree, out, err);
                captureIncomplete = cleanup.captureIncomplete();
                failure = retainFailure(failure, cleanup.failure());
            }
        }
        if (failure == null && Thread.currentThread().isInterrupted()) {
            failure = cancelled(null);
        }
        ExecutionResult captured = new ExecutionResult(exitCode, textOf(out), textOf(err), timedOut,
                elapsedMillis(start), captureIncomplete || truncated(out) || truncated(err));
        try {
            observer.accept(outcomeOf(failure, tree != null, timedOut, exitCode), captured);
        } catch (RuntimeException | Error observerFailure) {
            failure = retainFailure(failure, observerFailure);
        }
        throwIfFailed(failure);
        return captured;
    }

    /**
     * Returns true when the process exits, false on timeout; records descendants
     * while it runs.
     */
    private boolean waitForExit(Process process, ProcessTree tree) throws InterruptedException {
        long waitStart = System.nanoTime();
        while (true) {
            tree.captureDescendants();
            long remaining = remainingNanos(waitStart, timeoutNanos);
            if (remaining <= 0) {
                return !process.isAlive();
            }
            if (process.waitFor(Math.min(remaining, POLL_NANOS), TimeUnit.NANOSECONDS)) {
                return true;
            }
        }
    }

    private record Cleanup(boolean captureIncomplete, Throwable failure) {
    }

    private static Cleanup cleanUp(ProcessTree tree, OutputCollector out, OutputCollector err) {
        try {
            boolean stopped = tree.stopAndWait();
            // Give readers time for EOF, then close inherited pipes without an unbounded
            // join.
            boolean outFinished = out == null || out.finish();
            boolean errFinished = err == null || err.finish();
            boolean captureIncomplete = !outFinished || !errFinished;
            if (!stopped) {
                return new Cleanup(captureIncomplete, new IllegalStateException(
                        "Could not stop the subprocess tree within the cleanup deadline (PID " + tree.pid() + ")"));
            }
            LIVE.remove(tree);
            if (captureIncomplete) {
                return new Cleanup(true, new IllegalStateException(
                        "Could not finish draining subprocess output after closing its streams"));
            }
            return new Cleanup(false, null);
        } catch (RuntimeException | Error cleanupFailure) {
            return new Cleanup(true, cleanupFailure);
        }
    }

    private static String outcomeOf(Throwable failure, boolean started, boolean timedOut, int exitCode) {
        if (failure != null) {
            return failureOutcome(failure, started);
        }
        if (timedOut) {
            return ProcessEvidence.TIMEOUT;
        }
        return exitCode == 0 ? ProcessEvidence.COMPLETED : ProcessEvidence.FAILED;
    }

    private static String failureOutcome(Throwable failure, boolean started) {
        if (!started) {
            return ProcessEvidence.NOT_STARTED;
        }
        if (failure instanceof CancellationException) {
            return ProcessEvidence.CANCELLED;
        }
        return ProcessEvidence.FAILED;
    }

    private static Throwable retainFailure(Throwable original, Throwable additional) {
        if (original == null) {
            return additional;
        }
        if (additional != null && original != additional) {
            original.addSuppressed(additional);
        }
        return original;
    }

    private static void throwIfFailed(Throwable failure) {
        if (failure instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (failure instanceof Error error) {
            throw error;
        }
    }

    private static CancellationException cancelled(Throwable cause) {
        CancellationException cancelled = new CancellationException("Subprocess execution was cancelled");
        if (cause != null) {
            cancelled.initCause(cause);
        }
        return cancelled;
    }

    private static void checkCancellation() {
        if (Thread.currentThread().isInterrupted()) {
            throw cancelled(null);
        }
    }

    private static String textOf(OutputCollector collector) {
        return collector == null ? "" : collector.text();
    }

    private static boolean truncated(OutputCollector collector) {
        return collector != null && collector.truncated;
    }

    private static long remainingNanos(long startNanos, long budgetNanos) {
        return budgetNanos - (System.nanoTime() - startNanos);
    }

    private static long elapsedMillis(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    private static boolean awaitThread(Thread thread, long timeoutNanos) {
        boolean interrupted = Thread.interrupted();
        long start = System.nanoTime();
        try {
            while (thread.isAlive()) {
                long remaining = remainingNanos(start, timeoutNanos);
                if (remaining <= 0) {
                    return false;
                }
                interrupted |= joinThread(thread, remaining);
            }
            return true;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static boolean joinThread(Thread thread, long timeoutNanos) {
        try {
            TimeUnit.NANOSECONDS.timedJoin(thread, timeoutNanos);
            return false;
        } catch (InterruptedException e) {
            return true;
        }
    }

    private static final class ProcessTree {
        private final Process process;
        private final Set<ProcessHandle> descendants = ConcurrentHashMap.newKeySet();

        ProcessTree(Process process) {
            this.process = process;
        }

        long pid() {
            return process.pid();
        }

        void captureDescendants() {
            // ProcessHandle exposes descendants only through this JDK API.
            try (var children = process.descendants()) {
                var iterator = children.iterator();
                while (iterator.hasNext()) {
                    descendants.add(iterator.next());
                }
            }
        }

        /** Returns true when the whole tree stopped within the cleanup deadline. */
        // AI-assisted with Codex: finish cleanup even if the caller has been
        // interrupted.
        boolean stopAndWait() {
            boolean interrupted = Thread.interrupted();
            long start = System.nanoTime();
            try {
                killAll();
                interrupted |= awaitExit(start);
                if (process.isAlive()) {
                    return false;
                }
                for (ProcessHandle child : descendants) {
                    if (child.isAlive()) {
                        return false;
                    }
                }
                return true;
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        private void killAll() {
            captureDescendants();
            descendants.forEach(ProcessHandle::destroyForcibly);
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }

        /**
         * Waits for the process, then each descendant, until the deadline; returns
         * whether it was interrupted.
         */
        private boolean awaitExit(long start) {
            boolean interrupted = waitForProcessExit(start);
            boolean descendantsInterrupted = waitForDescendantsExit(start);
            return interrupted || descendantsInterrupted;
        }

        private boolean waitForProcessExit(long start) {
            boolean interrupted = false;
            while (process.isAlive()) {
                long remaining = remainingNanos(start, CLEANUP_NANOS);
                if (remaining <= 0) {
                    break;
                }
                try {
                    process.waitFor(remaining, TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            return interrupted;
        }

        private boolean waitForDescendantsExit(long start) {
            boolean interrupted = false;
            for (ProcessHandle child : descendants) {
                interrupted |= waitForDescendantExit(child, start);
            }
            return interrupted;
        }

        private boolean waitForDescendantExit(ProcessHandle child, long start) {
            boolean interrupted = false;
            while (child.isAlive()) {
                long remaining = remainingNanos(start, CLEANUP_NANOS);
                if (remaining <= 0) {
                    return interrupted;
                }
                try {
                    child.onExit().get(remaining, TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    interrupted = true;
                } catch (ExecutionException | TimeoutException e) {
                    break;
                }
            }
            return interrupted;
        }
    }

    /**
     * Keeps only the configured prefix while draining all bytes to avoid a full
     * pipe.
     */
    private static final class OutputCollector {
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private final InputStream input;
        private final Thread thread;
        private volatile boolean truncated;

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
            // Some process-pipe implementations serialize close with read. Bound that close
            // too.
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
            // Forced closure cannot prove a complete capture; abort instead of grading
            // incomplete output.
            return false;
        }
    }
}

package execution;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

/** Reads one output stream in the background, retaining only the configured number of bytes. */
final class ProcessOutput {
    private static final int BUFFER_SIZE = 8192;
    // Give the reader up to one second to collect the last output after the process stops.
    private static final long OUTPUT_WAIT_MILLIS = 1000;

    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    private final int limit;
    private InputStream input;
    private Thread reader;
    private volatile boolean truncated;

    ProcessOutput(int limit) {
        this.limit = limit;
    }

    void start(InputStream input) {
        this.input = input;
        reader = new Thread(new Runnable() {
            @Override
            public void run() {
                ProcessOutput.this.readOutput();
            }
        }, "grader-process-output");
        reader.setDaemon(true);
        reader.start();
    }

    // Keep draining after the limit so a full pipe cannot block the tester.
    private void readOutput() {
        byte[] chunk = new byte[BUFFER_SIZE];
        try (InputStream stream = input) {
            int count;
            while ((count = stream.read(chunk)) != -1) {
                int room = limit - buffer.size();
                buffer.write(chunk, 0, Math.min(room, count));
                truncated |= count > room;
            }
        } catch (IOException ignored) {
            // Stopping a process can close its pipe; keep the output already captured.
        }
    }

    String text() {
        return buffer.toString(StandardCharsets.UTF_8);
    }

    boolean truncated() {
        return truncated;
    }

    /** Waits for EOF; returns false if output capture had to be interrupted. */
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

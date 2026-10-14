package execution;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

public class ProcessRunner {
    private static final int NO_EXIT_CODE = -1;
    private static final long KILL_WAIT_SECONDS = 5;

    private final Duration timeout;
    private final int maxOutputBytes;

    public ProcessRunner(Duration timeout, int maxOutputBytes) {
        this.timeout = timeout;
        this.maxOutputBytes = maxOutputBytes;
    }

    public ExecutionResult run(List<String> command, Path workingDir) {
        Path out = null;
        Path err = null;
        long start = System.nanoTime();
        try {
            out = Files.createTempFile("run-", ".out");
            err = Files.createTempFile("run-", ".err");
            Process process = new ProcessBuilder(command)
                    .directory(workingDir.toFile())
                    .redirectOutput(out.toFile())
                    .redirectError(err.toFile())
                    .start();
            process.getOutputStream().close();
            boolean finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!finished) {
                kill(process);
            }
            return new ExecutionResult(finished ? process.exitValue() : NO_EXIT_CODE,
                    readCapped(out), readCapped(err), !finished, elapsedMillis(start));
        } catch (IOException e) {
            return new ExecutionResult(NO_EXIT_CODE, "",
                    "Could not run " + command.get(0) + ": " + e.getMessage(), false,
                    elapsedMillis(start));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new ExecutionResult(NO_EXIT_CODE, "", "Interrupted", false,
                    elapsedMillis(start));
        } finally {
            deleteQuietly(out);
            deleteQuietly(err);
        }
    }

    private static void kill(Process process) throws InterruptedException {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
        process.waitFor(KILL_WAIT_SECONDS, TimeUnit.SECONDS);
    }

    private String readCapped(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return new String(in.readNBytes(maxOutputBytes), StandardCharsets.UTF_8);
        }
    }

    private static long elapsedMillis(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    private static void deleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // Temporary files can be removed by the OS later.
        }
    }
}

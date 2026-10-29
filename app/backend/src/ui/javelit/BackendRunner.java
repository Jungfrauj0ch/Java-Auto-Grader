package ui.javelit;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Starts the compiled backend for the Javelit frontend and keeps its full log on disk. */
// AI-assisted with Codex: extracted from App so process handling can be tested independently of the UI.
public final class BackendRunner {
    public static final int MAX_LOG_BYTES = 2 * 1024 * 1024;
    private static final long CLEANUP_SECONDS = 5;

    private final Path root;
    private final Path classes;
    private final Path config;

    public BackendRunner(Path root, Path classes, Path config) {
        this.root = root.toAbsolutePath().normalize();
        this.classes = this.root.resolve(classes).normalize();
        this.config = this.root.resolve(config).normalize();
    }

    /** A class-size-dependent grading run has no fixed whole-batch deadline. */
    public String grade(Path submissions, Path testers, Path results, Path log)
            throws IOException, InterruptedException {
        // Compilation and individual testers already have limits inside the grading pipeline.
        return command("grader.UploadedGradingJob", List.of(config.toString(), submissions.toString(),
                testers.toString(), results.toString()), log, 0);
    }

    /** Runs a backend job whose first argument is this runner's configuration file. */
    public String job(String mainClass, List<String> arguments, Path log, long timeoutSeconds)
            throws IOException, InterruptedException {
        List<String> options = new ArrayList<>(List.of(config.toString()));
        options.addAll(arguments);
        return command(mainClass, options, log, timeoutSeconds);
    }

    /** A zero timeout waits for completion; a positive timeout bounds an auxiliary command. */
    public String command(String mainClass, List<String> arguments, Path log, long timeoutSeconds)
            throws IOException, InterruptedException {
        if (timeoutSeconds < 0) {
            throw new IllegalArgumentException("Backend timeout cannot be negative.");
        }
        Path mainFile = classes.resolve(mainClass.replace('.', '/') + ".class");
        if (!Files.isRegularFile(mainFile)) {
            throw new IOException("Compiled backend is missing (" + mainClass
                    + "). Start the application with run.bat or run.sh to compile it first.");
        }
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("Backend launch was interrupted.");
        }
        Path logFile = root.resolve(log).normalize();
        Files.createDirectories(logFile.getParent());
        String java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows")
                        ? "java.exe" : "java").toString();
        List<String> command = new ArrayList<>(List.of(java, "-Dfile.encoding=UTF-8",
                "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-cp", classes.toString(), mainClass));
        command.addAll(arguments);
        Process process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true)
                .redirectOutput(logFile.toFile()).start();
        try {
            // No interactive input is expected from a backend command.
            process.getOutputStream().close();
            if (timeoutSeconds == 0) {
                process.waitFor();
            } else if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                IOException timeout = new IOException("Backend operation timed out after " + timeoutSeconds
                        + " seconds. Previously saved grades remain available. Log: " + logFile);
                stop(process, timeout);
                throw timeout;
            }
        } catch (InterruptedException interrupted) {
            stopAfterInterruption(process, interrupted);
            throw interrupted;
        } catch (IOException failure) {
            if (process.isAlive()) {
                stop(process, failure);
            }
            throw failure;
        }

        String output = readLogTail(logFile, MAX_LOG_BYTES);
        if (process.exitValue() != 0) {
            throw new IOException("Backend failed (exit " + process.exitValue() + "):\n" + output);
        }
        return output;
    }

    /** Reads a bounded preview without rejecting a successful command with a large log. */
    public static String readLogTail(Path file, int maxBytes) throws IOException {
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("Log preview size must be positive.");
        }
        try (RandomAccessFile input = new RandomAccessFile(file.toFile(), "r")) {
            long length = input.length();
            int count = (int) Math.min(length, maxBytes);
            input.seek(length - count);
            byte[] bytes = new byte[count];
            input.readFully(bytes);
            int start = 0;
            if (length > count) {
                // The byte limit may begin in the middle of a UTF-8 character.
                while (start < bytes.length && (bytes[start] & 0xc0) == 0x80) {
                    start++;
                }
            }
            String text = new String(bytes, start, bytes.length - start, StandardCharsets.UTF_8);
            return length <= count ? text : "[Log preview truncated to the last " + count
                    + " bytes. Complete log: " + file.toAbsolutePath() + "]\n" + text;
        }
    }

    /** Stops the backend and its current children before an interrupted UI call returns. */
    public static void stopAfterInterruption(Process process, InterruptedException interruption) {
        stop(process, interruption);
    }

    private static void stop(Process process, Throwable failure) {
        boolean interrupted = Thread.interrupted();
        List<ProcessHandle> children = new ArrayList<>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(CLEANUP_SECONDS);
        try {
            try (var descendants = process.descendants()) {
                descendants.forEach(children::add);
            } catch (RuntimeException error) {
                failure.addSuppressed(error);
            }
            for (ProcessHandle child : children) {
                try { child.destroyForcibly(); }
                catch (RuntimeException error) { failure.addSuppressed(error); }
            }
            try { process.destroyForcibly(); }
            catch (RuntimeException error) { failure.addSuppressed(error); }
            while (process.isAlive() || anyAlive(children)) {
                if (System.nanoTime() >= deadline) {
                    failure.addSuppressed(new IOException("Backend processes did not stop within "
                            + CLEANUP_SECONDS + " seconds."));
                    break;
                }
                try { Thread.sleep(10); }
                catch (InterruptedException error) {
                    interrupted = true;
                    failure.addSuppressed(error);
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static boolean anyAlive(List<ProcessHandle> children) {
        for (ProcessHandle child : children) {
            if (child.isAlive()) {
                return true;
            }
        }
        return false;
    }
}

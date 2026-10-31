package ui.javelit;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Real JVM checks for the frontend's small process helper; no Javelit server or API key needed. */
// AI-assisted with Codex: verify bounded previews, command failures and process cleanup.
public final class BackendRunnerTest {
    private static int checks;
    private static final String MAIN = BackendRunnerTest.class.getName();

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("child")) {
            child(args);
            return;
        }
        Path root = Files.createTempDirectory("backend-runner-test-");
        Path classes = Path.of(BackendRunnerTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        BackendRunner runner = new BackendRunner(root, classes, root.resolve("unused.properties"));
        try {
            regularCommands(root, runner);
            previews(root);
            timeout(root, runner);
            interruption(root, runner, false);
            interruption(root, runner, true);
            cancellableTask(root, runner);
            progressReports(root, runner);
            missingClasses(root);
            if (List.of(args).contains("--long-run")) {
                System.out.println("Starting optional 125-second command; the grading wait must exceed the old 120-second limit.");
                long start = System.nanoTime();
                String output = runner.command(MAIN, List.of("child", "sleep", "125000"), root.resolve("long.log"), 0);
                check(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start) >= 125,
                        "unlimited grading wait survives more than 120 seconds");
                check(output.contains("Finished after sleep"), "long-running backend completes normally");
            }
            System.out.println("BackendRunnerTest: " + checks + " checks passed.");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private static void regularCommands(Path root, BackendRunner runner) throws Exception {
        Path log = root.resolve("regular.log");
        String output = runner.command(MAIN, List.of("child", "regular"), log, 10);
        check(output.contains("stdin=-1") && output.contains("stderr captured"),
                "backend receives EOF and combined output is preserved");
        check(output.equals(Files.readString(log)), "small logs are returned unchanged");
        String unlimited = runner.command(MAIN, List.of("child", "regular"), root.resolve("unlimited.log"), 0);
        check(unlimited.equals(output), "grading wait supports commands without a batch deadline");

        Path large = root.resolve("large.log");
        String preview = runner.command(MAIN, List.of("child", "large"), large, 10);
        check(Files.size(large) > BackendRunner.MAX_LOG_BYTES, "full backend output remains on disk");
        check(preview.startsWith("[Log preview truncated") && preview.endsWith("last output\n"),
                "large successful output becomes a labelled tail instead of a grading failure");
        check(preview.length() < BackendRunner.MAX_LOG_BYTES + 1000, "large log preview stays bounded");

        try {
            runner.command(MAIN, List.of("child", "failure"), root.resolve("failure.log"), 10);
            throw new AssertionError("nonzero backend exit was accepted");
        } catch (IOException expected) {
            check(expected.getMessage().contains("exit 7") && expected.getMessage().contains("intentional failure"),
                    "backend exit code and error output are reported");
        }
        try {
            runner.command(MAIN, List.of(), root.resolve("negative.log"), -1);
            throw new AssertionError("negative deadline was accepted");
        } catch (IllegalArgumentException expected) {
            check(!Files.exists(root.resolve("negative.log")), "invalid deadline does not start a process");
        }
    }

    private static void previews(Path root) throws Exception {
        Path unicode = root.resolve("unicode.log");
        Files.writeString(unicode, "prefix\uD83D\uDE00tail", StandardCharsets.UTF_8);
        String tail = BackendRunner.readLogTail(unicode, 6);
        check(tail.endsWith("\ntail") && !tail.contains("\uFFFD"),
                "truncation skips a partial UTF-8 character");
        check(Files.readString(unicode).equals("prefix\uD83D\uDE00tail"), "preview never rewrites full log");
        Path empty = Files.createFile(root.resolve("empty.log"));
        check(BackendRunner.readLogTail(empty, 10).isEmpty(), "empty log remains empty");
    }

    private static void timeout(Path root, BackendRunner runner) throws Exception {
        Path parent = root.resolve("timeout-parent.pid");
        Path child = root.resolve("timeout-child.pid");
        long start = System.nanoTime();
        try {
            runner.command(MAIN, List.of("child", "tree", parent.toString(), child.toString()),
                    root.resolve("timeout.log"), 2);
            throw new AssertionError("finite command did not time out");
        } catch (IOException expected) {
            check(expected.getMessage().contains("timed out after 2 seconds"), "auxiliary command retains its deadline");
            check(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start) < 10, "timeout cleanup is bounded");
        }
        check(stopped(parent) && stopped(child), "timeout stops both backend and its child");
    }

    private static void interruption(Path root, BackendRunner runner, boolean withProgress) throws Exception {
        String prefix = withProgress ? "cancel-progress" : "cancel";
        Path parent = root.resolve(prefix + "-parent.pid");
        Path child = root.resolve(prefix + "-child.pid");
        Path log = root.resolve(prefix + ".log");
        var progressSeen = new java.util.concurrent.CountDownLatch(1);
        AtomicReference<Throwable> result = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                List<String> arguments = List.of("child", "tree", parent.toString(), child.toString());
                if (withProgress) {
                    runner.command(MAIN, arguments, log, 0, root.resolve(prefix + ".txt"),
                            line -> progressSeen.countDown());
                } else {
                    runner.command(MAIN, arguments, log, 0);
                }
                result.set(new AssertionError("interrupted command completed"));
            } catch (Throwable failure) {
                result.set(failure);
            }
        });
        worker.start();
        try {
            waitForFile(child);
            if (withProgress) {
                check(progressSeen.await(10, TimeUnit.SECONDS),
                        "progress polling is active before interrupting the backend tree");
            }
            worker.interrupt();
            worker.join(8000);
            check(!worker.isAlive(), "interruption returns after bounded cleanup");
            check(result.get() instanceof InterruptedException, "interruption propagates to caller");
            check(stopped(parent) && stopped(child), "interruption stops backend and child");
            Files.delete(log);
            check(!Files.exists(log), "redirected log is released after interruption");
        } finally {
            worker.interrupt();
            worker.join(8000);
            stopIfPresent(parent);
            stopIfPresent(child);
        }
    }

    private static void missingClasses(Path root) throws Exception {
        BackendRunner missing = new BackendRunner(root, root.resolve("missing-classes"), root.resolve("unused"));
        try {
            missing.command(MAIN, List.of(), root.resolve("missing.log"), 0);
            throw new AssertionError("missing backend was accepted");
        } catch (IOException expected) {
            check(expected.getMessage().contains("run.bat or run.sh"), "missing compiled backend gives launcher guidance");
            check(!Files.exists(root.resolve("missing.log")), "missing classes fail before starting a backend");
        }
    }

    private static void cancellableTask(Path root, BackendRunner runner) throws Exception {
        Path parent = root.resolve("task-parent.pid");
        Path child = root.resolve("task-child.pid");
        GradingTask task = new GradingTask(progress -> {
            progress.accept("Grading fixture");
            String log = runner.command(MAIN, List.of("child", "tree", parent.toString(), child.toString()),
                    root.resolve("task.log"), 0);
            return new GradingTask.Result(root, log, "");
        });
        try {
            waitForFile(child);
            check(!task.done() && task.message().equals("Grading fixture"), "UI can read progress without waiting for the backend");
            task.cancel();
            task.cancel();
            awaitTask(task);
            check(task.cancellationRequested() && task.failure() instanceof InterruptedException,
                    "repeated Cancel requests interrupt one active grading task");
            check(stopped(parent) && stopped(child), "task cancellation stops the real backend and child process");
        } finally {
            task.cancel();
            awaitTask(task);
            stopIfPresent(parent);
            stopIfPresent(child);
        }

        GradingTask success = new GradingTask(progress -> new GradingTask.Result(root, "saved marks", ""));
        awaitTask(success);
        success.cancel();
        check(success.result().run().equals(root) && !success.cancellationRequested(),
                "cancelling an already completed task preserves its result and completion status");
        GradingTask failure = new GradingTask(progress -> { throw new IOException("read failure"); });
        awaitTask(failure);
        check(failure.failure() instanceof IOException && failure.result() == null,
                "a failed task exposes its error without manufacturing a completed result");
    }

    private static void awaitTask(GradingTask task) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!task.done() && System.nanoTime() < deadline) Thread.sleep(10);
        check(task.done(), "background task finishes within the cleanup deadline");
    }

    private static void progressReports(Path root, BackendRunner runner) throws Exception {
        List<String> lines = new java.util.concurrent.CopyOnWriteArrayList<>();
        Path progressFile = root.resolve("progress.txt");
        runner.command(MAIN, List.of("child", "progress"), root.resolve("progress.log"), 0, progressFile, lines::add);
        check(lines.contains("1 3 Grading students") && lines.contains("3 3 Grading students"),
                "progress lines written by the backend reach the frontend while it runs: " + lines);
        check(lines.indexOf("1 3 Grading students") < lines.indexOf("3 3 Grading students")
                        && lines.stream().distinct().count() == lines.size(),
                "progress arrives in order and an unchanged line is not repeated");

        GradingTask task = new GradingTask(progress -> {
            progress.update("Grading students", 2, 5);
            Thread.sleep(300);
            return new GradingTask.Result(root, "", "");
        });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!task.status().counted() && System.nanoTime() < deadline) Thread.sleep(10);
        check(task.status().equals(new GradingTask.Status("Grading students", 2, 5)) && task.message().equals("Grading students"),
                "a task exposes its count and message together");
        awaitTask(task);
    }

    private static void child(String[] args) throws Exception {
        switch (args[1]) {
            case "progress" -> {
                Path file = Path.of(System.getProperty(BackendRunner.PROGRESS_PROPERTY));
                for (int done = 1; done <= 3; done++) {
                    Files.writeString(file, done + " 3 Grading students");
                    Thread.sleep(700);
                }
            }
            case "regular" -> {
                System.out.println("stdin=" + System.in.read());
                System.err.println("stderr captured");
            }
            case "large" -> {
                System.out.print("x".repeat(3 * 1024 * 1024));
                System.out.print("last output\n");
            }
            case "failure" -> {
                System.err.println("intentional failure");
                System.exit(7);
            }
            case "sleep" -> {
                Thread.sleep(Long.parseLong(args[2]));
                System.out.println("Finished after sleep");
            }
            case "tree" -> {
                Files.writeString(Path.of(args[2]), Long.toString(ProcessHandle.current().pid()));
                String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
                Process spawned = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), MAIN,
                        "child", "sleep", "60000").inheritIO().start();
                Files.writeString(Path.of(args[3]), Long.toString(spawned.pid()));
                String progressFile = System.getProperty(BackendRunner.PROGRESS_PROPERTY, "");
                if (!progressFile.isBlank()) {
                    Files.writeString(Path.of(progressFile), "0 1 Grading fixture");
                }
                Thread.sleep(60000);
            }
            default -> throw new IllegalArgumentException("Unknown child fixture");
        }
    }

    private static void waitForFile(Path file) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!Files.isRegularFile(file) || Files.size(file) == 0) {
            if (System.nanoTime() >= deadline) {
                throw new AssertionError("child process did not become ready");
            }
            Thread.sleep(20);
        }
    }

    private static boolean stopped(Path file) throws IOException {
        return Files.isRegularFile(file)
                && ProcessHandle.of(Long.parseLong(Files.readString(file))).map(handle -> !handle.isAlive()).orElse(true);
    }

    private static void stopIfPresent(Path file) throws IOException {
        if (Files.isRegularFile(file) && Files.size(file) > 0) {
            ProcessHandle.of(Long.parseLong(Files.readString(file))).ifPresent(ProcessHandle::destroyForcibly);
        }
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}

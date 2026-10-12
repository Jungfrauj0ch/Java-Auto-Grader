package execution;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import model.ExecutionResult;
import model.ExecutionStatus;

/**
 * Baseline executor: copies the question folder into a scratch directory,
 * compiles the tester (javac pulls in only the student classes it references),
 * then runs it in a separate JVM with a timeout.
 *
 * <p>Skeleton for the Execution + Timeout module. It is complete enough for the
 * grading engine to be run end to end; the module owner can replace it with a
 * different isolation or timeout strategy behind {@link TestExecutor}.
 */
public class ProcessTestExecutor implements TestExecutor {

    private static final Pattern SUPERCLASS = Pattern.compile("class\\s+\\w+\\s+extends\\s+(\\w+)");
    private static final Object COMPILER_LOCK = new Object();

    /** Tester JVMs still running, killed if this program exits mid-run (Ctrl+C, window closed). */
    private static final Set<Process> LIVE = ConcurrentHashMap.newKeySet();

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> LIVE.forEach(p -> {
            p.descendants().forEach(ProcessHandle::destroyForcibly);
            p.destroyForcibly();
        }), "kill-testers"));
    }

    private final Duration runTimeout;
    private final Duration compileTimeout;
    private final int maxOutputBytes;

    public ProcessTestExecutor(Duration runTimeout, Duration compileTimeout, int maxOutputBytes) {
        this.runTimeout = runTimeout;
        this.compileTimeout = compileTimeout;
        this.maxOutputBytes = maxOutputBytes;
    }

    @Override
    public ExecutionResult execute(String username, Path questionDir, Path testerFile) {
        String testerName = testerFile.getFileName().toString().replaceFirst("\\.java$", "");
        long start = System.nanoTime();

        if (questionDir == null || !Files.isDirectory(questionDir)) {
            return ExecutionResult.notRun(username, testerName, ExecutionStatus.MISSING_SOURCE,
                    "Question folder not found: " + (questionDir == null ? "?" : questionDir.getFileName()));
        }

        Path sandbox = null;
        try {
            String required = requiredSource(testerFile);
            if (required != null && !Files.isRegularFile(questionDir.resolve(required + ".java"))) {
                return ExecutionResult.notRun(username, testerName, ExecutionStatus.MISSING_SOURCE,
                        required + ".java not found in " + questionDir.getFileName());
            }

            sandbox = Files.createTempDirectory("autograder-");
            prepareSandbox(questionDir, testerFile, sandbox);

            String compilerOutput = compile(sandbox, sandbox.resolve(testerFile.getFileName()));
            if (compilerOutput != null) {
                return new ExecutionResult(username, testerName, ExecutionStatus.COMPILE_ERROR, -1,
                        "", "", compilerOutput, elapsed(start), false);
            }

            return run(username, testerName, sandbox, start);

        } catch (IOException e) {
            return new ExecutionResult(username, testerName, ExecutionStatus.RUNTIME_ERROR, -1,
                    "", "Could not run tester: " + e.getMessage(), "", elapsed(start), false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ExecutionResult.notRun(username, testerName, ExecutionStatus.NOT_RUN, "Run was cancelled");
        } finally {
            deleteQuietly(sandbox);
        }
    }

    /** The student class the tester extends, e.g. {@code Q1a} for {@code Q1aTester extends Q1a}. */
    private static String requiredSource(Path testerFile) throws IOException {
        Matcher m = SUPERCLASS.matcher(Files.readString(testerFile, StandardCharsets.UTF_8));
        return m.find() ? m.group(1) : null;
    }

    private static void prepareSandbox(Path questionDir, Path testerFile, Path sandbox) throws IOException {
        try (Stream<Path> files = Files.list(questionDir)) {
            for (Path file : files.filter(Files::isRegularFile).collect(Collectors.toList())) {
                Files.copy(file, sandbox.resolve(file.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        // Stale .class files the student compiled themselves must not shadow their source.
        try (Stream<Path> files = Files.list(sandbox)) {
            for (Path classFile : files.filter(f -> f.toString().endsWith(".class")).collect(Collectors.toList())) {
                String base = classFile.getFileName().toString().replaceFirst("(\\$.*)?\\.class$", "");
                if (Files.exists(sandbox.resolve(base + ".java"))) {
                    Files.delete(classFile);
                }
            }
        }
        Files.copy(testerFile, sandbox.resolve(testerFile.getFileName()), StandardCopyOption.REPLACE_EXISTING);
    }

    /** Returns null on success, otherwise the compiler diagnostics. */
    private String compile(Path sandbox, Path tester) throws IOException, InterruptedException {
        List<String> options = List.of(
                "-d", sandbox.toString(),
                "-cp", sandbox.toString(),
                "-sourcepath", sandbox.toString(),
                "-encoding", "UTF-8",
                "-proc:none", "-nowarn", "-Xlint:none");

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler != null) {
            StringWriter diagnostics = new StringWriter();
            boolean ok;
            synchronized (COMPILER_LOCK) {
                var fileManager = compiler.getStandardFileManager(null, Locale.ROOT, StandardCharsets.UTF_8);
                try (fileManager) {
                    ok = compiler.getTask(diagnostics, fileManager, null, options, null,
                            fileManager.getJavaFileObjects(tester.toFile())).call();
                }
            }
            return ok ? null : withoutSandboxPath(diagnostics.toString(), sandbox);
        }

        List<String> command = new ArrayList<>();
        command.add("javac");
        command.addAll(options);
        command.add(tester.toString());
        Process javac = new ProcessBuilder(command).directory(sandbox.toFile()).redirectErrorStream(true).start();
        javac.getOutputStream().close();
        OutputCollector out = OutputCollector.start(javac.getInputStream(), maxOutputBytes);
        if (!javac.waitFor(compileTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
            javac.destroyForcibly();
            return "javac did not finish within " + compileTimeout.toSeconds() + "s";
        }
        out.join();
        return javac.exitValue() == 0 ? null : withoutSandboxPath(out.text(), sandbox);
    }

    /** Diagnostics name files relative to the question folder rather than the scratch directory. */
    private static String withoutSandboxPath(String diagnostics, Path sandbox) {
        return diagnostics.replace(sandbox.toString() + File.separator, "").trim();
    }

    private ExecutionResult run(String username, String testerName, Path sandbox, long start)
            throws IOException, InterruptedException {

        List<String> command = List.of(
                javaExecutable(),
                "-Xmx256m",
                "-Djava.awt.headless=true",
                "-Dfile.encoding=UTF-8",
                "-Dstdout.encoding=UTF-8",
                "-Dstderr.encoding=UTF-8",
                "-cp", sandbox.toString(),
                testerName);

        // Working directory is the sandbox so testers can open data files such as personstester.txt.
        Process process = new ProcessBuilder(command).directory(sandbox.toFile()).start();
        LIVE.add(process);
        try {
            return awaitTester(username, testerName, process, start);
        } finally {
            LIVE.remove(process);
        }
    }

    private ExecutionResult awaitTester(String username, String testerName, Process process, long start)
            throws IOException, InterruptedException {
        process.getOutputStream().close(); // student code reading System.in sees EOF instead of hanging

        OutputCollector out = OutputCollector.start(process.getInputStream(), maxOutputBytes);
        OutputCollector err = OutputCollector.start(process.getErrorStream(), maxOutputBytes);

        boolean finished;
        try {
            finished = process.waitFor(runTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            throw e;
        }
        if (!finished) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            process.waitFor(5, TimeUnit.SECONDS);
        }
        out.join();
        err.join();

        ExecutionStatus status = !finished ? ExecutionStatus.TIMEOUT
                : process.exitValue() == 0 ? ExecutionStatus.COMPLETED
                : ExecutionStatus.RUNTIME_ERROR;

        return new ExecutionResult(username, testerName, status, finished ? process.exitValue() : -1,
                out.text(), err.text(), "", elapsed(start), out.truncated() || err.truncated());
    }

    private static String javaExecutable() {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        Path java = Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java");
        return Files.isExecutable(java) ? java.toString() : "java";
    }

    private static long elapsed(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null) {
            return;
        }
        // A killed JVM can hold its class files open for a moment on Windows, so retry briefly.
        for (int attempt = 0; attempt < 3 && Files.exists(dir); attempt++) {
            try (Stream<Path> paths = Files.walk(dir)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).collect(Collectors.toList())) {
                    Files.deleteIfExists(path);
                }
            } catch (IOException e) {
                try {
                    Thread.sleep(200);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /** Drains a stream on its own thread, keeping at most {@code limit} bytes. */
    private static final class OutputCollector {
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private final Thread thread;
        private volatile boolean truncated;

        private OutputCollector(InputStream in, int limit) {
            thread = new Thread(() -> drain(in, limit), "tester-output");
            thread.setDaemon(true);
        }

        static OutputCollector start(InputStream in, int limit) {
            OutputCollector collector = new OutputCollector(in, limit);
            collector.thread.start();
            return collector;
        }

        private void drain(InputStream in, int limit) {
            byte[] chunk = new byte[8192];
            try (in) {
                int n;
                while ((n = in.read(chunk)) != -1) {
                    int room = limit - buffer.size();
                    if (room > 0) {
                        buffer.write(chunk, 0, Math.min(room, n));
                    }
                    if (n > room) {
                        truncated = true; // keep reading so the child never blocks on a full pipe
                    }
                }
            } catch (IOException ignored) {
                // stream closes when the process is killed
            }
        }

        void join() throws InterruptedException {
            thread.join(2000);
        }

        boolean truncated() {
            return truncated;
        }

        String text() {
            synchronized (buffer) {
                return buffer.toString(StandardCharsets.UTF_8);
            }
        }
    }
}

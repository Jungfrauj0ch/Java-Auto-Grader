package ui.cli;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** AI-assisted with Codex: launcher compatibility without launching a GUI or grading user files. */
public final class LaunchArgumentsTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        same(LaunchArguments.forBatch(new String[0]), "run");
        same(LaunchArguments.forBatch(new String[] {"custom folder/config.properties"}),
                "run", "--config", "custom folder/config.properties");
        same(LaunchArguments.forBatch(new String[] {"--config", "custom file", "--submissions", "my ZIPs"}),
                "run", "--config", "custom file", "--submissions", "my ZIPs");
        same(LaunchArguments.forBatch(new String[] {"--config", "custom file", "report", "--section", "G1"}),
                "--config", "custom file", "report", "--section", "G1");
        same(LaunchArguments.forBatch(new String[] {"help"}), "help");
        same(LaunchArguments.forBatch(new String[] {"RUN"}), "RUN");
        same(LaunchArguments.forBatch(new String[] {"--run", "saved id"}), "run", "--run", "saved id");
        same(LaunchArguments.forGui(new String[0]), "gui");
        same(LaunchArguments.forGui(new String[] {"custom folder/config.properties"}),
                "gui", "--config", "custom folder/config.properties");
        same(LaunchArguments.forGui(new String[] {"--config", "custom file", "--results", "my results"}),
                "gui", "--config", "custom file", "--results", "my results");
        String[] original = {"report", "--run", "saved"};
        String[] normalized = LaunchArguments.forBatch(original);
        normalized[0] = "run";
        check(original[0].equals("report"), "normalization does not expose the caller's mutable array");
        check(invoke(LaunchArguments.forBatch(new String[] {"--help"})) == 0, "batch help succeeds without config");
        check(invoke(LaunchArguments.forGui(new String[] {"--help"})) == 0, "GUI help does not launch a window");
        check(invoke(LaunchArguments.forBatch(new String[] {"--config"})) == 2, "missing option value remains usage error");
        check(invoke(LaunchArguments.forBatch(new String[] {"--unknown"})) == 2, "unknown flag remains usage error");
        check(process("Main", "help").code() == 0, "real Main delegates help without grading");
        check(process("Main", "--unknown").code() == 2, "real Main propagates usage status");
        Path missing = Files.createTempDirectory("launcher-missing-config-");
        try {
            check(process("Main", missing.resolve("absent.properties").toString()).code() == 1,
                    "real legacy Main config argument propagates file failure");
        } finally {
            Files.deleteIfExists(missing);
        }
        check(process("ui.cli.GuiLauncher", "--help").code() == 0,
                "real GUI launcher help exits without constructing a window");
        ProcessResult headless = process("ui.cli.GuiLauncher");
        check(headless.code() == 1 && headless.output().contains("needs a desktop"),
                "headless GUI launch has a clear failure and process status");
        System.out.println("LaunchArgumentsTest: " + checks + " checks passed");
    }

    private record ProcessResult(int code, String output) { }

    private static ProcessResult process(String entryPoint, String... args) throws Exception {
        String binary = System.getProperty("os.name").toLowerCase().contains("win") ? "java.exe" : "java";
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", binary).toString(),
                "-Djava.awt.headless=true", "-cp", System.getProperty("java.class.path"), entryPoint));
        command.addAll(Arrays.asList(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        if (!process.waitFor(20, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("Launcher did not exit: " + entryPoint);
        }
        return new ProcessResult(process.exitValue(), new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
    }

    private static int invoke(String[] args) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        PrintStream stream = new PrintStream(output, true, StandardCharsets.UTF_8);
        return new GraderCli(stream, stream).execute(args);
    }

    private static void same(String[] actual, String... expected) {
        check(Arrays.equals(actual, expected), "expected " + Arrays.toString(expected) + " got " + Arrays.toString(actual));
    }

    private static void check(boolean condition, String description) {
        if (!condition) { throw new AssertionError(description); }
        checks++;
    }
}

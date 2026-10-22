package ui.cli;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.net.BindException;
import java.nio.channels.UnresolvedAddressException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Stream;

import ui.LaunchOptions;

/** The serve command, its options and launchers, checked through an injected starter; no port is ever bound. */
public final class ServeCliTest {
    private static int checks;

    private ServeCliTest() { }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("serve-cli-");
        InputStream originalIn = System.in;
        try {
            // An accidental fall-through into the interactive menu must end at once, not wait for input.
            System.setIn(new ByteArrayInputStream(new byte[0]));
            Path config = root.resolve("absent folder").resolve("app.properties");
            forwarding(config);
            usageErrors(config);
            startFailures(config);
            launchArguments(config);
            help();
            menu(config);
            launchers();
            loopback();
            check(!Files.exists(config.getParent()), "the CLI leaves config loading to the server and creates nothing");
        } finally {
            System.setIn(originalIn);
            delete(root);
        }
        System.out.println("ServeCliTest: " + checks + " checks passed.");
    }

    private static void forwarding(Path config) {
        Recorder starter = new Recorder();
        Result started = invoke(starter, "serve", "--config", config.toString(), "--submissions", "student inputs",
                "--testers", "tester inputs.zip", "--results", "saved results", "--host", "127.0.0.1", "--port", "8091");
        check(started.code() == 0 && started.err().isEmpty(), "serve with every named option is accepted");
        check(starter.calls.size() == 1, "the server is started exactly once");
        Call call = starter.calls.get(0);
        check(call.options().configPath().equals(config), "config path forwarded");
        check(call.options().submissions().equals(Path.of("student inputs")), "submissions override forwarded");
        check(call.options().testers().equals(Path.of("tester inputs.zip")), "testers override forwarded");
        check(call.options().results().equals(Path.of("saved results")), "results override forwarded");
        check("127.0.0.1".equals(call.host()) && Integer.valueOf(8091).equals(call.port()), "host and port forwarded");
        check(started.keepsAlive(), "a started server keeps the JVM alive instead of calling System.exit");

        Recorder defaults = new Recorder();
        Result plain = invoke(defaults, "serve");
        check(plain.code() == 0 && defaults.calls.size() == 1, "serve needs no options");
        Call defaultCall = defaults.calls.get(0);
        check(defaultCall.host() == null && defaultCall.port() == null,
                "without --host or --port the server falls back to web.host and web.port");
        check(defaultCall.options().configPath().equals(Path.of(LaunchOptions.DEFAULT_CONFIG))
                && defaultCall.options().submissions() == null && defaultCall.options().testers() == null
                && defaultCall.options().results() == null, "default config and no overrides");

        Recorder ordered = new Recorder();
        check(invoke(ordered, "--port", "8092", "--config", config.toString(), "SERVE").code() == 0
                && Integer.valueOf(8092).equals(ordered.calls.get(0).port()),
                "options may precede the command, which is case-insensitive");
        Recorder bounds = new Recorder();
        check(invoke(bounds, "serve", "--port", "0").code() == 0
                && invoke(bounds, "serve", "--port", "65535").code() == 0
                && bounds.calls.get(0).port() == 0 && bounds.calls.get(1).port() == 65535,
                "ports 0 (any free port) and 65535 are accepted");
    }

    private static void usageErrors(Path config) {
        Recorder never = new Recorder();
        String arabicIndic80 = "" + (char) 0x0668 + (char) 0x0660; // digits Integer.parseInt would accept
        List<String[]> misuse = List.of(new String[] {"--port", "8090"}, new String[] {"run", "--port", "8090"},
                new String[] {"report", "--host", "127.0.0.1"}, new String[] {"gui", "--port", "8090"},
                new String[] {"menu", "--host", "127.0.0.1"}, new String[] {"help", "--port", "8090"},
                new String[] {"serve", "--port", "65536"}, new String[] {"serve", "--port", "99999999999"},
                new String[] {"serve", "--port", "abc"}, new String[] {"serve", "--port", "80a"},
                new String[] {"serve", "--port", "+80"}, new String[] {"serve", "--port", " 80"},
                new String[] {"serve", "--port", ""}, new String[] {"serve", "--port", "-1"},
                new String[] {"serve", "--port", arabicIndic80}, new String[] {"serve", "--port"},
                new String[] {"serve", "--host"}, new String[] {"serve", "--host", " "},
                new String[] {"serve", "extra"}, new String[] {"serve", "8090"},
                new String[] {"serve", "--check"}, new String[] {"serve", "--details"},
                new String[] {"serve", "--student", "someone.2025"});
        for (String[] bad : misuse) {
            Result rejected = invoke(never, withConfig(config, bad));
            check(rejected.code() == 2 && rejected.err().contains("Error:") && !rejected.keepsAlive(),
                    "usage rejected: " + Arrays.toString(bad));
        }
        check(never.calls.isEmpty(), "no rejected invocation reaches the server");
        check(invoke(never, "run", "--port", "8090").err().contains("only valid with serve"),
                "web options outside serve name the command they need");
        check(invoke(never, "serve", "--port", "70000").err().contains("0 to 65535"), "bad port states the range");
        check(invoke(never, "serve", "extra").err().contains("serve accepts named options"),
                "positional argument is explained");
        check(never.calls.isEmpty(), "message checks do not start a server either");
    }

    private static void startFailures(Path config) {
        Recorder busy = new Recorder();
        busy.failure = new BindException("Address already in use: bind");
        Result inUse = invoke(busy, "--config", config.toString(), "serve", "--port", "8090");
        check(inUse.code() == 1 && busy.calls.size() == 1, "a port already in use is an operational failure");
        check(inUse.err().contains("Error:") && inUse.err().contains("Address already in use")
                && inUse.err().contains("--port"), "bind failure names the cause and suggests --port");
        check(!inUse.keepsAlive(), "a failed start lets the process exit");

        Recorder wrapped = new Recorder();
        wrapped.failure = new IOException("Port 8090 is busy", new BindException("in use"));
        Result wrappedResult = invoke(wrapped, "serve");
        check(wrappedResult.code() == 1 && wrappedResult.err().contains("Port 8090 is busy")
                && wrappedResult.err().contains("--port"), "a wrapped bind failure still suggests --port");

        Recorder missing = new Recorder();
        missing.failure = new IOException("Config file not found: " + config.toAbsolutePath());
        Result absent = invoke(missing, "--config", config.toString(), "serve");
        check(absent.code() == 1 && absent.err().contains("Config file not found"), "config failures are reported as is");
        check(!absent.err().contains("--port 0"), "non-network failures do not suggest another port");

        Recorder broken = new Recorder();
        broken.runtimeFailure = new IllegalStateException("Static folder missing");
        Result invalid = invoke(broken, "serve");
        check(invalid.code() == 1 && invalid.err().contains("Static folder missing") && !invalid.keepsAlive(),
                "invalid server settings fail with a readable message");

        Recorder unresolved = new Recorder();
        unresolved.runtimeFailure = new UnresolvedAddressException();
        Result typo = invoke(unresolved, "serve", "--host", "no-such-host.invalid");
        check(typo.code() == 1 && typo.err().contains("cannot resolve the host 'no-such-host.invalid'")
                && !typo.err().contains("null") && !typo.keepsAlive(), "an unknown host is named, never 'Error: null'");
        Result configured = invoke(unresolved, "serve");
        check(configured.code() == 1 && configured.err().contains("web.host"),
                "an unknown configured host points at web.host");

        Recorder unchecked = new Recorder();
        unchecked.runtimeFailure = new UncheckedIOException(new BindException("Address already in use: bind"));
        Result uncheckedResult = invoke(unchecked, "serve");
        check(uncheckedResult.code() == 1 && uncheckedResult.err().contains("Address already in use")
                && uncheckedResult.err().contains("--port") && !uncheckedResult.keepsAlive(),
                "an unchecked I/O failure is reported like a checked one");
    }

    private static void launchArguments(Path config) {
        same(LaunchArguments.forBatch(new String[] {"serve"}), "serve");
        same(LaunchArguments.forBatch(new String[] {"SERVE"}), "SERVE");
        same(LaunchArguments.forBatch(new String[] {"serve", "--port", "8090"}), "serve", "--port", "8090");
        same(LaunchArguments.forBatch(new String[] {"--port", "8090", "serve"}), "--port", "8090", "serve");
        same(LaunchArguments.forBatch(new String[] {"--config", "custom file", "--host", "127.0.0.1", "serve"}),
                "--config", "custom file", "--host", "127.0.0.1", "serve");
        // Documented: web options without a command keep the batch default (run), which then rejects them.
        same(LaunchArguments.forBatch(new String[] {"--port", "8090"}), "run", "--port", "8090");
        same(LaunchArguments.forBatch(new String[] {"--host", "127.0.0.1"}), "run", "--host", "127.0.0.1");
        Recorder batch = new Recorder();
        Result batchResult = invoke(batch, LaunchArguments.forBatch(
                new String[] {"--config", config.toString(), "--port", "8090"}));
        check(batchResult.code() == 2 && batchResult.err().contains("only valid with serve") && batch.calls.isEmpty(),
                "run.bat --port 8090 is a usage error, never a grading run or a server");

        same(LaunchArguments.forServe(new String[0]), "serve");
        same(LaunchArguments.forServe(new String[] {"custom folder/config.properties"}),
                "serve", "--config", "custom folder/config.properties");
        same(LaunchArguments.forServe(new String[] {"--port", "8091", "--host", "127.0.0.1"}),
                "serve", "--port", "8091", "--host", "127.0.0.1");
        same(LaunchArguments.forServe(new String[] {"--help"}), "serve", "--help");
        String[] original = {"--port", "8091"};
        String[] normalized = LaunchArguments.forServe(original);
        normalized[1] = "changed";
        check(original[0].equals("--port") && original[1].equals("8091"),
                "serve normalization does not expose the caller's array");

        Recorder launched = new Recorder();
        Result viaLauncher = invoke(launched, LaunchArguments.forServe(
                new String[] {"--config", config.toString(), "--port", "8093"}));
        check(viaLauncher.code() == 0 && Integer.valueOf(8093).equals(launched.calls.get(0).port())
                && launched.calls.get(0).options().configPath().equals(config), "launcher arguments reach the server");
        Result legacy = invoke(launched, LaunchArguments.forServe(new String[] {config.toString()}));
        check(legacy.code() == 0 && launched.calls.get(1).options().configPath().equals(config),
                "a single legacy config path is honoured");
        Result launcherHelp = invoke(launched, LaunchArguments.forServe(new String[] {"--help"}));
        check(launcherHelp.code() == 0 && launched.calls.size() == 2 && !launcherHelp.keepsAlive(),
                "launcher help does not start a server");
    }

    private static void help() {
        Recorder never = new Recorder();
        Result help = invoke(never, "help");
        check(help.code() == 0 && help.out().contains("  serve ") && help.out().contains("Start the local web dashboard"),
                "help lists the serve command");
        check(help.out().contains("--port <n>") && help.out().contains("--host <address>")
                && help.out().contains("--host and --port require serve"), "help documents the web options");
        check(help.out().contains("grade serve --port"), "help shows a serve example");
        check(invoke(never, "serve", "--help").code() == 0 && never.calls.isEmpty(), "serve --help only prints usage");
    }

    private static void menu(Path config) {
        Recorder starter = new Recorder();
        Result menu = withInput("13\n\n12\n\n12\n\n0\n", () -> invoke(starter, "--config", config.toString(), "menu"));
        check(menu.code() == 0, "menu exits normally");
        check(menu.out().contains("  9) Open the GUI") && menu.out().contains(" 10) Export course scoresheet (CSV)")
                && menu.out().contains(" 11) View saved diagnostics") && menu.out().contains(" 12) Start the web dashboard"),
                "item 12 is appended without renumbering items 1 to 11");
        check(menu.err().contains("Please enter a number from 0 to 12."), "invalid choice names the new range");
        check(starter.calls.size() == 1 && starter.calls.get(0).host() == null && starter.calls.get(0).port() == null
                && starter.calls.get(0).options().configPath().equals(config), "menu starts the configured server once");
        check(menu.out().contains("keeps running after you exit the menu") && menu.out().contains("already running")
                && menu.out().contains("12) Start the web dashboard (running)"), "menu reports the running server");
        check(menu.out().contains("still running") && menu.keepsAlive(), "leaving the menu keeps the server alive");

        Recorder busy = new Recorder();
        busy.failure = new BindException("Address already in use: bind");
        Result failed = withInput("12\n\n0\n", () -> invoke(busy, "--config", config.toString(), "menu"));
        check(failed.code() == 0 && failed.err().contains("--port") && !failed.keepsAlive()
                && !failed.out().contains("still running"), "a failed menu start is reported and nothing keeps running");
    }

    private static void launchers() throws Exception {
        ProcessResult help = process("ui.cli.ServeLauncher", "--help");
        check(help.code() == 0 && help.output().contains("Start the local web dashboard"),
                "real serve launcher help exits without starting a server");
        ProcessResult badPort = process("ui.cli.ServeLauncher", "--port", "70000");
        check(badPort.code() == 2 && badPort.output().contains("0 to 65535"),
                "real serve launcher rejects a bad port with usage status");
        ProcessResult extra = process("Main", "serve", "extra");
        check(extra.code() == 2 && extra.output().contains("serve accepts named options"),
                "real Main dispatches serve as a command");
    }

    private static void loopback() {
        for (String host : List.of("127.0.0.1", "127.1.2.3", "localhost", "LOCALHOST", "[::1]", "::1", "0:0:0:0:0:0:0:1")) {
            check(GraderCli.isLoopbackHost(host), "loopback: " + host);
        }
        for (String host : Arrays.asList("0.0.0.0", "192.168.1.20", "127.example.invalid", "[::]", "", null)) {
            check(!GraderCli.isLoopbackHost(host), "reachable from other machines: " + host);
        }
    }

    // ---------------------------------------------------------------- helpers

    private static final class Recorder implements GraderCli.ServerStarter {
        private final List<Call> calls = new ArrayList<>();
        private IOException failure;
        private RuntimeException runtimeFailure;

        @Override
        public void start(LaunchOptions options, String host, Integer port) throws IOException {
            calls.add(new Call(options, host, port));
            if (failure != null) {
                throw failure;
            }
            if (runtimeFailure != null) {
                throw runtimeFailure;
            }
        }
    }

    private record Call(LaunchOptions options, String host, Integer port) { }

    private record Result(int code, String out, String err, boolean keepsAlive) { }

    private record ProcessResult(int code, String output) { }

    private static Result invoke(GraderCli.ServerStarter starter, String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        try (PrintStream out = new PrintStream(stdout, true, StandardCharsets.UTF_8);
                PrintStream err = new PrintStream(stderr, true, StandardCharsets.UTF_8)) {
            GraderCli cli = new GraderCli(out, err, options -> {
                throw new AssertionError("serve must never open the GUI");
            }, starter);
            int code = cli.execute(args);
            return new Result(code, stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8),
                    cli.keepsJvmAlive());
        }
    }

    private static Result withInput(String input, Supplier<Result> action) {
        InputStream previous = System.in;
        try {
            System.setIn(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)));
            return action.get();
        } finally {
            System.setIn(previous);
        }
    }

    private static String[] withConfig(Path config, String[] args) {
        List<String> all = new ArrayList<>(List.of("--config", config.toString()));
        all.addAll(Arrays.asList(args));
        return all.toArray(String[]::new);
    }

    private static ProcessResult process(String entryPoint, String... args) throws Exception {
        String binary = System.getProperty("os.name").toLowerCase().contains("win") ? "java.exe" : "java";
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", binary).toString(),
                "-Djava.awt.headless=true", "-cp", System.getProperty("java.class.path"), entryPoint));
        command.addAll(Arrays.asList(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        if (!process.waitFor(20, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("Launcher did not exit: " + entryPoint + " " + Arrays.toString(args));
        }
        return new ProcessResult(process.exitValue(),
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
    }

    private static void delete(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static void same(String[] actual, String... expected) {
        check(Arrays.equals(actual, expected), "expected " + Arrays.toString(expected) + " got " + Arrays.toString(actual));
    }

    private static void check(boolean condition, String description) {
        if (!condition) {
            throw new AssertionError(description);
        }
        checks++;
    }
}

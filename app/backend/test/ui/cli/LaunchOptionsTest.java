package ui.cli;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import config.AppConfig;
import ui.LaunchOptions;

/** AI-assisted with Codex: exercise the real CLI-to-web boundary without binding a server port. */
public final class LaunchOptionsTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        AtomicReference<LaunchOptions> opened = new AtomicReference<>();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        PrintStream stream = new PrintStream(output, true, StandardCharsets.UTF_8);
        GraderCli cli = new GraderCli(stream, stream, (selected, host, port) -> opened.set(selected));
        int status = cli.execute(new String[] {"serve", "--config", "config folder/custom.properties",
                "--submissions", "student inputs", "--testers", "tester inputs.zip", "--results", "saved results",
                "--run", "20261012-195137", "--section", "G2"});
        check(status == 0, "Web command is accepted");
        LaunchOptions options = opened.get();
        check(options != null, "Web adapter receives one immutable request");
        check(options.configPath().equals(Path.of("config folder/custom.properties")), "config path preserved");
        check(options.submissions().equals(Path.of("student inputs")), "submissions override preserved");
        check(options.testers().equals(Path.of("tester inputs.zip")), "testers override preserved");
        check(options.results().equals(Path.of("saved results")), "results override preserved");
        check(options.runId().equals("20261012-195137"), "selected saved run preserved");
        check(options.section().equals("G2"), "section selection preserved");
        check(!Files.exists(options.configPath()), "Web dispatch does not perform config I/O on the caller thread");

        opened.set(null);
        GraderCli defaults = new GraderCli(stream, stream, (selected, host, port) -> opened.set(selected));
        check(defaults.execute(new String[] {"serve"}) == 0, "Web defaults dispatch");
        check(opened.get().configPath().equals(Path.of(LaunchOptions.DEFAULT_CONFIG)), "shared default config");
        check(opened.get().submissions() == null && opened.get().testers() == null
                && opened.get().results() == null, "missing overrides stay optional");

        GraderCli unavailable = new GraderCli(stream, stream, (optionsToOpen, host, port) -> {
            throw new IllegalStateException("Dashboard unavailable");
        });
        check(unavailable.execute(new String[] {"serve"}) == 1, "Web launch failure returns failure status");
        check(output.toString(StandardCharsets.UTF_8).contains("Dashboard unavailable"), "launch failure is actionable");
        GraderCli invalid = new GraderCli(stream, stream, (optionsToOpen, host, port) -> {
            throw new AssertionError("Invalid invocation must not start the web dashboard");
        });
        check(invalid.execute(new String[] {"serve", "extra"}) == 2, "unexpected Web positional argument is rejected");

        Path file = Files.createTempFile("launch-options-", ".properties");
        try {
            Files.writeString(file, "submissions.dir=base/submissions\nresults.dir=base/results\n"
                    + "scoresheet.template=does-not-exist.csv\n");
            LaunchOptions overridden = new LaunchOptions(file, Path.of("override/submissions"),
                    Path.of("override/testers"), Path.of("override/results"), null, null);
            AppConfig config = overridden.loadConfig();
            check(config.submissionsDir().equals(Path.of("override/submissions")), "submissions overrides base config");
            check(config.optional("results.dir", "").equals(Path.of("override/results").toString()),
                    "results overrides base config");
            check(config.optional("scoresheet.template", "").equals("does-not-exist.csv"),
                    "optional export template is not validated by web launch configuration");
            check(new LaunchOptions(file).loadConfig().submissionsDir().equals(Path.of("base/submissions")),
                    "no override leaves configured inputs intact");
        } finally {
            Files.deleteIfExists(file);
        }
        System.out.println("LaunchOptionsTest: " + checks + " checks passed");
    }

    private static void check(boolean condition, String description) {
        if (!condition) { throw new AssertionError(description); }
        checks++;
    }
}

package compile;

import execution.JavaToolchain;
import execution.ProcessRunner;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/** Compiles one prepared tester and its source dependencies under a process time limit. */
public final class TesterCompiler {
    private final ProcessRunner runner;

    public TesterCompiler(Duration timeout) {
        runner = new ProcessRunner(timeout);
    }

    // AI-generated (OpenAI Codex): scopes javac's source/class paths to the prepared folder;
    // ProcessRunner captures compiler output and enforces the compilation timeout.
    public ProcessRunner.Result compile(Path directory, Path tester) {
        return runner.run(List.of(
                JavaToolchain.executable("javac"),
                "-d", directory.toString(),
                "-cp", directory.toString(),
                "-sourcepath", directory.toString(),
                "-encoding", "UTF-8",
                "-nowarn", tester.toString()), directory);
    }
}

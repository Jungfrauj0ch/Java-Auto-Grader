package model;

import java.util.List;

/**
 * Everything the grading engine needs to know about one tester run against one
 * student's question folder.
 *
 * @param username        student the run belongs to
 * @param testerName      tester class name, e.g. {@code Q1aTester}
 * @param status          how the run ended
 * @param exitCode        process exit code, or -1 when no process was started or it was killed
 * @param stdout          everything the tester printed to standard output
 * @param stderr          standard error, or the reason the tester was not run
 * @param compilerOutput  javac diagnostics, empty when compilation succeeded
 * @param durationMillis  wall-clock time spent compiling and running
 * @param outputTruncated true when stdout/stderr hit the output cap and were cut short
 * @param evidence        separate bounded process evidence; empty for legacy or unstarted executions
 */
public record ExecutionResult(
        String username,
        String testerName,
        ExecutionStatus status,
        int exitCode,
        String stdout,
        String stderr,
        String compilerOutput,
        long durationMillis,
        boolean outputTruncated,
        List<ProcessEvidence> evidence) {

    public ExecutionResult {
        stdout = stdout == null ? "" : stdout;
        stderr = stderr == null ? "" : stderr;
        compilerOutput = compilerOutput == null ? "" : compilerOutput;
        evidence = List.copyOf(evidence);
    }

    // AI-assisted with Codex: existing executors and grading fixtures need no evidence contract changes.
    public ExecutionResult(String username, String testerName, ExecutionStatus status, int exitCode,
            String stdout, String stderr, String compilerOutput, long durationMillis, boolean outputTruncated) {
        this(username, testerName, status, exitCode, stdout, stderr, compilerOutput,
                durationMillis, outputTruncated, List.of());
    }

    /** A result for a tester that never started, e.g. because the question folder is missing. */
    public static ExecutionResult notRun(String username, String testerName, ExecutionStatus status, String reason) {
        return new ExecutionResult(username, testerName, status, -1, "", reason, "", 0, false);
    }
}

package model;

/**
 * Bounded output and process facts for one compiler or tester invocation.
 * Exit code -1 means no normal exit code was available (for example after cancellation or timeout).
 * The strings retain their original channels and are independent of grading's display-output cap.
 */
public record ProcessEvidence(String phase, String outcome, int exitCode, long durationMillis, boolean timedOut,
        boolean outputTruncated, String stdout, String stderr) {
    public static final String COMPILATION = "COMPILATION";
    public static final String EXECUTION = "EXECUTION";
    public static final String COMPLETED = "COMPLETED";
    public static final String TIMEOUT = "TIMEOUT";
    public static final String CANCELLED = "CANCELLED";
    public static final String FAILED = "FAILED";
    public static final String NOT_STARTED = "NOT_STARTED";

    // AI-assisted with Codex: validate phase identity and retain immutable, null-safe process evidence.
    public ProcessEvidence {
        if (!COMPILATION.equals(phase) && !EXECUTION.equals(phase)) {
            throw new IllegalArgumentException("Process evidence phase must be COMPILATION or EXECUTION: " + phase);
        }
        if (durationMillis < 0) {
            throw new IllegalArgumentException("Process evidence duration cannot be negative");
        }
        if (!COMPLETED.equals(outcome) && !TIMEOUT.equals(outcome) && !CANCELLED.equals(outcome)
                && !FAILED.equals(outcome) && !NOT_STARTED.equals(outcome)) {
            throw new IllegalArgumentException("Unknown process evidence outcome: " + outcome);
        }
        stdout = stdout == null ? "" : stdout;
        stderr = stderr == null ? "" : stderr;
    }

    /** A completed runner result; interrupted or unstarted phases must supply their explicit outcome. */
    public ProcessEvidence(String phase, int exitCode, long durationMillis, boolean timedOut,
            boolean outputTruncated, String stdout, String stderr) {
        this(phase, timedOut ? TIMEOUT : exitCode == 0 ? COMPLETED : FAILED,
                exitCode, durationMillis, timedOut, outputTruncated, stdout, stderr);
    }
}

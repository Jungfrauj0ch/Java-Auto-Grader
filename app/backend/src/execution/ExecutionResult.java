package execution;

// record is used, as a short way to write a class to hold data that never changes.
public record ExecutionResult(int exitCode, String stdout, String stderr,
        boolean timedOut, long durationMs, boolean outputTruncated) {

    // AI-assisted with Codex: preserve callers of the original runner result.
    public ExecutionResult(int exitCode, String stdout, String stderr, boolean timedOut, long durationMs) {
        this(exitCode, stdout, stderr, timedOut, durationMs, false);
    }

    public boolean succeeded() {
        return !timedOut && exitCode == 0;
    }
}

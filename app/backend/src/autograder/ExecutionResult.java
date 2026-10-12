package autograder;

// record is used, as a short way to write a class to hold data that never changes.
public record ExecutionResult(int exitCode, String stdout, String stderr,
        boolean timedOut, long durationMs) {

    public boolean succeeded() {
        return !timedOut && exitCode == 0;
    }
}

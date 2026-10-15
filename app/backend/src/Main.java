import ui.cli.GraderCli;
import ui.cli.LaunchArguments;

/**
 * Compatibility entry point for batch grading and the original Main [config]
 * invocation.
 */
public final class Main {
    private Main() {
    }

    // AI-assisted with Codex: every launcher delegates to the same command
    // dispatcher and pipeline.
    public static void main(String[] args) {
        GraderCli.main(LaunchArguments.forBatch(args));
    }
}

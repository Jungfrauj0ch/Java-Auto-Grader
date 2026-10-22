package ui.cli;

/** Script entry point for the local web dashboard; preserves named options and a legacy config path. */
public final class ServeLauncher {
    private ServeLauncher() { }

    /** Starts the dashboard through the shared CLI so options, exit codes and messages stay identical. */
    public static void main(String[] args) {
        GraderCli.main(LaunchArguments.forServe(args));
    }
}

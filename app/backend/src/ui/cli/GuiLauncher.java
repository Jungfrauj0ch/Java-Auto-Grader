package ui.cli;

/** Script entry point that preserves GUI options and legacy config-only arguments. */
public final class GuiLauncher {
    private GuiLauncher() { }

    // AI-assisted with Codex: GUI launch scripts share CLI parsing and its configuration overrides.
    public static void main(String[] args) {
        GraderCli.main(LaunchArguments.forGui(args));
    }
}

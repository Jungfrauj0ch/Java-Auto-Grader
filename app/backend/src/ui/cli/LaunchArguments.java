package ui.cli;

import java.util.Locale;
import java.util.Set;

/** Normalizes legacy launcher arguments without reading config or starting a grading run. */
public final class LaunchArguments {
    private static final Set<String> COMMANDS = Set.of("menu", "run", "report", "questions", "ranking",
            "student", "runs", "diagnostics", "ai-review", "ai-report", "export", "export-scoresheet", "gui", "serve", "help");
    private static final Set<String> VALUE_OPTIONS = Set.of("-c", "--config", "-s", "--submissions",
            "-t", "--testers", "-r", "--results", "--run", "--section", "--template", "--student", "--attempt",
            "--mode", "--context-file", "--preview-hash", "--port", "--host");

    private LaunchArguments() { }

    // AI-assisted with Codex: retain legacy config-only calls while accepting modern CLI flags/commands.
    public static String[] forBatch(String[] args) {
        if (args.length == 1 && !args[0].startsWith("-")
                && !COMMANDS.contains(args[0].toLowerCase(Locale.ROOT))) {
            return new String[] {"run", "--config", args[0]};
        }
        for (int i = 0; i < args.length; i++) {
            if (VALUE_OPTIONS.contains(args[i])) {
                i++;
            } else if (!args[i].startsWith("-")) {
                return args.clone();
            }
        }
        return prepend("run", args);
    }

    /** GUI launchers accept either one legacy config path or normal named CLI options. */
    public static String[] forGui(String[] args) {
        if (args.length == 1 && !args[0].startsWith("-")) {
            return new String[] {"gui", "--config", args[0]};
        }
        return prepend("gui", args);
    }

    /** Web dashboard launchers accept either one legacy config path or named options such as --port. */
    public static String[] forServe(String[] args) {
        if (args.length == 1 && !args[0].startsWith("-")) {
            return new String[] {"serve", "--config", args[0]};
        }
        return prepend("serve", args);
    }

    private static String[] prepend(String command, String[] args) {
        String[] result = new String[args.length + 1];
        result[0] = command;
        System.arraycopy(args, 0, result, 1, args.length);
        return result;
    }
}

package ui;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

import config.AppConfig;

/** Immutable command-line selections carried into a web dashboard session without rereading mutable CLI state. */
public record LaunchOptions(Path configPath, Path submissions, Path testers, Path results,
        String runId, String section) {
    public static final String DEFAULT_CONFIG = "app/backend/config/app.properties";

    public LaunchOptions {
        Objects.requireNonNull(configPath, "configPath");
    }

    public LaunchOptions(Path configPath) {
        this(configPath, null, null, null, null, null);
    }

    // AI-assisted with Codex: named overrides have the same precedence in CLI and web dashboard actions.
    public AppConfig loadConfig() throws IOException {
        return loadConfig(configPath);
    }

    public AppConfig loadConfig(Path selectedConfig) throws IOException {
        if (!Files.isRegularFile(selectedConfig)) {
            throw new IOException("Config file not found: " + selectedConfig.toAbsolutePath()
                    + " (run from the project folder, or pass --config <file>)");
        }
        AppConfig config = AppConfig.load(selectedConfig);
        if (submissions != null) { config = config.with("submissions.dir", submissions.toString()); }
        if (results != null) { config = config.with("results.dir", results.toString()); }
        return config;
    }
}

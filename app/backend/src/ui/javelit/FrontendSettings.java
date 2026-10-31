package ui.javelit;

import config.AppConfig;
import java.io.*;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/** Runtime options for the Javelit frontend, loaded from the shared properties file. */
public record FrontendSettings(
        Path runsDirectory,
        Path scoresheetDirectory,
        Path aiDirectory,
        String testerFolder,
        String testerSuffix,
        List<String> configuredQuestions,
        int commandTimeoutSeconds,
        int aiTimeoutSeconds,
        int similarityTimeoutSeconds,
        boolean checkPlagiarism) {

    /** Reads optional frontend keys; existing configurations retain their previous defaults. */
    public static FrontendSettings load(Path root, Path configuration) {
        try {
            AppConfig config = AppConfig.load(configuration);
            String checkPlagiarism = config.optional("ui.plagiarism.enabled", "true");
            if (!checkPlagiarism.equalsIgnoreCase("true") && !checkPlagiarism.equalsIgnoreCase("false")) {
                throw new IllegalStateException("Config value ui.plagiarism.enabled must be true or false.");
            }
            return new FrontendSettings(
                    root.resolve(config.optional("ui.runs.dir", "output/ui-runs")).toAbsolutePath().normalize(),
                    root.resolve(config.optional("ui.scoresheets.dir", "output/ui-scoresheets"))
                            .toAbsolutePath().normalize(),
                    root.resolve(config.optional("ui.ai.dir", "output/ui-ai")).toAbsolutePath().normalize(),
                    config.optional("tester.folder", "Tester-Files"),
                    config.optional("tester.suffix", "Tester.java"),
                    Arrays.stream(config.optional("questions", "").split(","))
                            .map(String::trim).filter(question -> !question.isEmpty()).toList(),
                    config.positiveInt("ui.command.timeout.seconds", 30),
                    config.positiveInt("ui.ai.timeout.seconds", 200),
                    config.positiveInt("ui.similarity.timeout.seconds", 120),
                    Boolean.parseBoolean(checkPlagiarism));
        } catch (IOException e) {
            throw new UncheckedIOException("Could not load frontend configuration: " + configuration, e);
        }
    }
}

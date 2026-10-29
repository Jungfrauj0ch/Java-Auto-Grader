package ai;

import config.AppConfig;
import java.util.function.Function;

/** Validated only when AI is used, so optional AI settings cannot prevent grading. */
public record AiSettings(String model, String keyEnvironment, int timeoutSeconds,
                         int maxOutputTokens, int maxInputCharacters) {
    public static AiSettings from(AppConfig config) {
        // Reject stale provider settings instead of silently sending an old key elsewhere.
        if (!config.optional("ai.provider", "groq").equalsIgnoreCase("groq")) {
            throw new IllegalArgumentException("Only Groq is supported. Remove ai.provider and configure GROQ_API_KEY.");
        }
        String model = config.optional("ai.model", "openai/gpt-oss-20b");
        String environment = config.optional("ai.api.key.env", "GROQ_API_KEY");
        if (environment.equalsIgnoreCase("OPENAI_API_KEY")) {
            throw new IllegalArgumentException("Set ai.api.key.env=GROQ_API_KEY; the old OpenAI key is not supported.");
        }
        if (!model.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,99}")) {
            throw new IllegalArgumentException("ai.model must be a valid model identifier.");
        }
        if (!environment.matches("[A-Za-z_][A-Za-z0-9_]{0,99}")) {
            throw new IllegalArgumentException("ai.api.key.env must name an environment variable.");
        }
        return new AiSettings(model, environment,
                bounded(config, "ai.timeout.seconds", 90, 5, 180),
                bounded(config, "ai.max.output.tokens", 3000, 512, 16000),
                bounded(config, "ai.max.input.characters", 16000, 4000, 64000));
    }

    private static int bounded(AppConfig config, String name, int fallback, int min, int max) {
        int number = config.positiveInt(name, fallback);
        if (number < min || number > max) {
            throw new IllegalArgumentException(name + " must be between " + min + " and " + max + ".");
        }
        return number;
    }

    /** Keep Qwen's output budget for its JSON answer; GPT-OSS requires a reasoning level. */
    public String reasoningEffort() {
        return switch (model) {
            case "qwen/qwen3.8-27b" -> "none";
            case "openai/gpt-oss-20b", "openai/gpt-oss-120b" -> "low";
            default -> ""; // Let other models use their own defaults.
        };
    }

    String key(Function<String, String> environment) {
        String key = environment.apply(keyEnvironment);
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("Set " + keyEnvironment
                    + " in the server environment, then restart the frontend. Preview works without an API key.");
        }
        if (key.length() > 1000 || key.chars().anyMatch(c -> c < 33 || c > 126)) {
            throw new IllegalStateException(keyEnvironment + " does not contain a valid API key.");
        }
        return key;
    }
}

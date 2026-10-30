package ai;

import config.AppConfig;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** Configuration checks use no credentials and never contact a provider. */
public final class AiSettingsTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        Path file = Files.createTempFile("ai-settings-", ".properties");
        try {
            AppConfig empty = AppConfig.load(file);
            AiSettings groq = AiSettings.from(empty);
            check(groq.model().equals("openai/gpt-oss-20b"),
                    "Groq has an explicit schema-capable default model");
            check(groq.keyEnvironment().equals("GROQ_API_KEY"), "Groq never defaults to the OpenAI key");
            check(groq.maxInputCharacters() == 16000 && groq.maxOutputTokens() == 3000,
                    "Groq uses smaller default request limits");
            check(groq.key(name -> name.equals("GROQ_API_KEY") ? "synthetic-key" : null).equals("synthetic-key"),
                    "only the selected credential source is read");
            try {
                groq.key(name -> name.equals("OPENAI_API_KEY") ? "synthetic-other-provider-key" : null);
                throw new AssertionError("missing Groq key must not fall back to OpenAI");
            } catch (IllegalStateException expected) {
                check(expected.getMessage().contains("GROQ_API_KEY"), "missing key explains which variable to set");
            }

            AiSettings overridden = AiSettings.from(empty.with(Map.of("ai.provider", "GROQ",
                    "ai.model", "openai/gpt-oss-120b", "ai.api.key.env", "EVALUATION_AI_KEY")));
            check(overridden.model().equals("openai/gpt-oss-120b")
                    && overridden.keyEnvironment().equals("EVALUATION_AI_KEY"), "explicit model and key overrides work");
            check(groq.reasoningEffort().equals("low") && overridden.reasoningEffort().equals("low"),
                    "both GPT-OSS models retain low reasoning effort");
            check(AiSettings.from(empty.with(Map.of("ai.model", "qwen/qwen3.8-27b"))).reasoningEffort().equals("none"),
                    "Qwen disables reasoning within the bounded completion budget");
            check(AiSettings.from(empty.with(Map.of("ai.model", "future/model"))).reasoningEffort().isEmpty(),
                    "unknown models do not receive an assumed reasoning setting");
            for (Map<String, String> invalid : java.util.List.of(
                    Map.of("ai.provider", "unknown"), Map.of("ai.provider", "openai"),
                    Map.of("ai.api.key.env", "OPENAI_API_KEY"), Map.of("ai.api.key.env", "openai_api_key"),
                    Map.of("ai.model", "bad model"),
                    Map.of("ai.api.key.env", "bad-name"), Map.of("ai.timeout.seconds", "181"),
                    Map.of("ai.max.output.tokens", "16001"), Map.of("ai.max.input.characters", "3999"))) {
                try {
                    AiSettings.from(empty.with(invalid));
                    throw new AssertionError("invalid configuration accepted: " + invalid.keySet());
                } catch (IllegalArgumentException expected) { checks++; }
            }
        } finally { Files.deleteIfExists(file); }
        System.out.println("AiSettingsTest: " + checks + " checks passed.");
    }

    private static void check(boolean valid, String message) {
        if (!valid) { throw new AssertionError(message); }
        checks++;
    }
}

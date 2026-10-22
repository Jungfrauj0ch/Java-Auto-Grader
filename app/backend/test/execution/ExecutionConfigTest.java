package execution;

import java.util.*;
import java.nio.file.*;

import config.AppConfig;
import grader.GraderSettings;

/** AI-assisted with Codex: shared execution defaults and legacy configuration. */
public final class ExecutionConfigTest {
    private static int assertionsPassed;

    public static void main(String[] args) throws Exception {
        Path temporaryConfigFile = Files.createTempFile("execution-config-", ".properties");
        try {
            AppConfig defaultConfig = AppConfig.load(temporaryConfigFile);
            checksOutputLimitConfig(defaultConfig);
            rejectsInvalidExecutionSettings(defaultConfig);
            verifiesGraderSettingsUseConfiguredValues(defaultConfig);
            System.out.println("ALL " + assertionsPassed + " EXECUTION CONFIG CHECKS PASSED");
        } finally {
            Files.deleteIfExists(temporaryConfigFile);
        }
    }

    private static void checksOutputLimitConfig(AppConfig defaultConfig) {
        assertCondition(defaultConfig.maxOutputBytes() == 512 * 1024, "missing output keys use 512 KiB");
        assertCondition(defaultConfig.testerTimeoutSeconds() == 3 && defaultConfig.compileTimeoutSeconds() == 30,
                "older configs keep timeout defaults");

        AppConfig legacyConfig = defaultConfig.with("execution.max.output.kb", "64");
        assertCondition(legacyConfig.maxOutputBytes() == 64 * 1024, "legacy KB cap is supported");
        assertCondition(legacyConfig.with("tester.max.output.bytes", " ").maxOutputBytes() == 64 * 1024,
                "blank canonical cap uses legacy fallback");

        AppConfig byteLimitConfig = legacyConfig.with("tester.max.output.bytes", "12345");
        assertCondition(byteLimitConfig.maxOutputBytes() == 12345,
                "explicit bytes take precedence over legacy KB");
        assertCondition(byteLimitConfig.with("execution.max.output.kb", "bad").maxOutputBytes() == 12345,
                "ignored legacy key cannot reject a valid explicit cap");
    }

    private static void rejectsInvalidExecutionSettings(AppConfig defaultConfig) {
        AppConfig legacyConfig = defaultConfig.with("execution.max.output.kb", "64");
        assertIllegalState(() -> legacyConfig.with("tester.max.output.bytes", "bad").maxOutputBytes(),
                "invalid explicit cap is rejected rather than silently falling back");
        assertIllegalState(() -> defaultConfig.with("execution.max.output.kb", "2147483647").maxOutputBytes(),
                "overflowing legacy cap is rejected");
        assertIllegalState(() -> defaultConfig.with("tester.max.output.bytes", "0").maxOutputBytes(),
                "zero cap is rejected");
        assertIllegalState(() -> defaultConfig.with("tester.timeout.seconds", "-1").testerTimeoutSeconds(),
                "negative run timeout is rejected");
        assertIllegalState(() -> defaultConfig.with("compile.timeout.seconds", "one").compileTimeoutSeconds(),
                "invalid compile timeout is rejected");
    }

    private static void verifiesGraderSettingsUseConfiguredValues(AppConfig defaultConfig) {
        AppConfig configuredRun = defaultConfig.with("tester.max.output.bytes", "12345")
                .with("tester.timeout.seconds", "7")
                .with("compile.timeout.seconds", "11");
        GraderSettings graderSettings = GraderSettings.from(configuredRun);

        assertCondition(graderSettings.maxOutputBytes() == 12345, "controller uses shared byte cap");
        assertCondition(graderSettings.runTimeout().toSeconds() == 7
                        && graderSettings.compileTimeout().toSeconds() == 11,
                "controller uses shared timeout getters");
    }

    private static void assertIllegalState(Runnable action, String message) {
        try {
            action.run();
        } catch (IllegalStateException expected) {
            assertCondition(expected.getMessage() != null && !expected.getMessage().isBlank(), message);
            return;
        }
        throw new AssertionError(message);
    }

    private static void assertCondition(boolean value, String message) {
        if (!value) {
            throw new AssertionError(message);
        }
        assertionsPassed++;
    }
}

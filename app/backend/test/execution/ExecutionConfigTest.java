package execution;

import java.util.*;
import java.nio.file.*;

import config.AppConfig;
import grader.GraderSettings;

/** AI-assisted with Codex: shared execution timeout defaults and configuration. */
public final class ExecutionConfigTest {
    private static int assertionsPassed;

    public static void main(String[] args) throws Exception {
        Path temporaryConfigFile = Files.createTempFile("execution-config-", ".properties");
        try {
            AppConfig defaultConfig = AppConfig.load(temporaryConfigFile);
            assertCondition(defaultConfig.testerTimeoutSeconds() == 3 && defaultConfig.compileTimeoutSeconds() == 30,
                    "older configs keep timeout defaults");

            try {
                defaultConfig.with("tester.timeout.seconds", "-1").testerTimeoutSeconds();
                throw new AssertionError("negative run timeout must be rejected");
            } catch (IllegalStateException expected) {
                assertCondition(expected.getMessage().contains("tester.timeout.seconds"),
                        "negative run timeout identifies the invalid setting");
            }
            try {
                defaultConfig.with("compile.timeout.seconds", "one").compileTimeoutSeconds();
                throw new AssertionError("invalid compile timeout must be rejected");
            } catch (IllegalStateException expected) {
                assertCondition(expected.getMessage().contains("compile.timeout.seconds"),
                        "invalid compile timeout identifies the invalid setting");
            }

            AppConfig configuredRun = defaultConfig.with("tester.timeout.seconds", "7")
                    .with("compile.timeout.seconds", "11");
            GraderSettings graderSettings = GraderSettings.from(configuredRun);
            assertCondition(graderSettings.runTimeout().toSeconds() == 7
                            && graderSettings.compileTimeout().toSeconds() == 11,
                    "controller uses shared timeout getters");
            System.out.println("ALL " + assertionsPassed + " EXECUTION CONFIG CHECKS PASSED");
        } finally {
            Files.deleteIfExists(temporaryConfigFile);
        }
    }

    private static void assertCondition(boolean value, String message) {
        if (!value) {
            throw new AssertionError(message);
        }
        assertionsPassed++;
    }
}

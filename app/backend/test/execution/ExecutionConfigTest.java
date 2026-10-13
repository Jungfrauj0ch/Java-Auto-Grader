package execution;

import java.nio.file.Files;
import java.nio.file.Path;

import config.AppConfig;
import pipeline.GraderSettings;

/** AI-assisted with Codex: shared defaults, legacy configuration and JVM-limit validation. */
public final class ExecutionConfigTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        Path file = Files.createTempFile("execution-config-", ".properties");
        try {
            AppConfig empty = AppConfig.load(file);
            check(empty.maxOutputBytes() == 512 * 1024, "missing output keys use 512 KiB");
            check(empty.testerTimeoutSeconds() == 3 && empty.compileTimeoutSeconds() == 30,
                    "older configs keep timeout defaults");
            check(empty.testerMaxHeap().equals("256m"), "older configs keep default heap");
            AppConfig legacy = empty.with("execution.max.output.kb", "64");
            check(legacy.maxOutputBytes() == 64 * 1024, "legacy KB cap is supported");
            check(legacy.with("tester.max.output.bytes", " ").maxOutputBytes() == 64 * 1024,
                    "blank canonical cap uses legacy fallback");
            AppConfig canonical = legacy.with("tester.max.output.bytes", "12345");
            check(canonical.maxOutputBytes() == 12345, "explicit bytes take precedence over legacy KB");
            check(canonical.with("execution.max.output.kb", "bad").maxOutputBytes() == 12345,
                    "ignored legacy key cannot reject a valid explicit cap");
            reject(() -> legacy.with("tester.max.output.bytes", "bad").maxOutputBytes(),
                    "invalid explicit cap is rejected rather than silently falling back");
            reject(() -> empty.with("execution.max.output.kb", "2147483647").maxOutputBytes(),
                    "overflowing legacy cap is rejected");
            reject(() -> empty.with("tester.max.output.bytes", "0").maxOutputBytes(), "zero cap is rejected");
            reject(() -> empty.with("tester.timeout.seconds", "-1").testerTimeoutSeconds(),
                    "negative run timeout is rejected");
            reject(() -> empty.with("compile.timeout.seconds", "one").compileTimeoutSeconds(),
                    "invalid compile timeout is rejected");
            check(empty.with("tester.max.heap", "64M").testerMaxHeap().equals("64m"),
                    "heap suffix accepts upper case and normalizes");
            check(empty.with("tester.max.heap", "67108864").testerMaxHeap().equals("67108864"),
                    "whole-byte JVM heap sizes are supported");
            for (String value : new String[] { "0m", "-1m", "64mb", "64m -Dother=true", "1", "1m", "999999999999999999g" }) {
                reject(() -> empty.with("tester.max.heap", value).testerMaxHeap(), "invalid heap rejected: " + value);
            }
            GraderSettings settings = GraderSettings.from(canonical.with("tester.max.heap", "64m")
                    .with("tester.timeout.seconds", "7").with("compile.timeout.seconds", "11"));
            check(settings.maxOutputBytes() == canonical.maxOutputBytes(), "controller uses shared byte cap");
            check(settings.maxHeap().equals("64m"), "controller exposes configured heap");
            check(settings.runTimeout().toSeconds() == 7 && settings.compileTimeout().toSeconds() == 11,
                    "controller uses shared timeout getters");
            System.out.println("ALL " + checks + " EXECUTION CONFIG CHECKS PASSED");
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static void reject(Runnable action, String message) {
        try {
            action.run();
        } catch (IllegalStateException expected) {
            check(expected.getMessage() != null && !expected.getMessage().isBlank(), message);
            return;
        }
        throw new AssertionError(message);
    }

    private static void check(boolean value, String message) {
        if (!value) {
            throw new AssertionError(message);
        }
        checks++;
    }
}

package config;

import java.util.*;
import java.io.*;
import java.nio.file.*;
import java.util.regex.Pattern;

public final class AppConfig {

    private final Properties props;

    private AppConfig(Properties props) {
        this.props = props;
    }

    public static AppConfig load(Path file) throws IOException {
        Properties props = new Properties();
        try (Reader reader = Files.newBufferedReader(file)) {
            props.load(reader);
        }
        return new AppConfig(props);
    }

    public Path submissionsDir() {
        return Path.of(required("submissions.dir"));
    }

    public Path workDir() {
        return Path.of(required("work.dir"));
    }

    public Path arrangedDir() {
        return Path.of(required("arranged.dir"));
    }

    public Path reportFile() {
        return Path.of(required("report.file"));
    }

    public Path gradingResultsFile() {
        String value = props.getProperty("grading.results.file", "output/grading-results.csv").trim();
        return Path.of(value.isEmpty() ? "output/grading-results.csv" : value);
    }

    public Path testerSearchDir() {
        return Path.of(required("tester.search.dir"));
    }

    public String testerFolderName() {
        return required("tester.folder");
    }

    public String testerSuffix() {
        return required("tester.suffix");
    }

    public int testerTimeoutSeconds() {
        return positiveInt("tester.timeout.seconds", 3);
    }

    public int compileTimeoutSeconds() {
        return positiveInt("compile.timeout.seconds", 30);
    }

    public int maxOutputBytes() {
        // Use one cap for both execution paths and retain legacy configs.
        if (!optional("tester.max.output.bytes", "").isEmpty()) {
            return positiveInt("tester.max.output.bytes", 512 * 1024);
        }
        int kilobytes = positiveInt("execution.max.output.kb", 512);
        try {
            return Math.multiplyExact(kilobytes, 1024);
        } catch (ArithmeticException e) {
            throw new IllegalStateException("Config value execution.max.output.kb is too large: " + kilobytes);
        }
    }

    public String placeholderFolder() {
        return required("placeholder.folder");
    }

    public Pattern usernamePattern() {
        return Pattern.compile(required("username.pattern"));
    }

    public String emailDomain() {
        String domain = required("email.domain");
        return domain.startsWith("@") ? domain.substring(1) : domain;
    }

    public int headerScanLines() {
        return Integer.parseInt(required("header.scan.lines"));
    }

    public List<String> questions() {
        return requiredList("questions");
    }

    public Map<String, List<String>> expectedFiles() {
        Map<String, List<String>> filesByQuestion = new LinkedHashMap<>();
        for (String question : questions()) {
            filesByQuestion.put(question, requiredList("question." + question));
        }
        return Map.copyOf(filesByQuestion);
    }

    /* Value for an optional key, or defaultValue when it is absent or blank. */
    public String optional(String key, String defaultValue) {
        String value = props.getProperty(key);
        return value == null || value.isBlank() ? defaultValue : value.trim();
    }

    /* Compatibility for CLI and per-run overrides. */
    public AppConfig with(String key, String value) {
        return with(Map.of(key, value));
    }

    /* Copies the configuration once and applies the settings for the current run. */
    public AppConfig with(Map<String, String> settings) {
        Properties copy = new Properties();
        copy.putAll(props);
        copy.putAll(settings);
        return new AppConfig(copy);
    }

    /* Uses the uploaded tester suite as the source of required question files for this run. */
    public AppConfig withExpectedFiles(Map<String, List<String>> expectedFiles) {
        Map<String, String> settings = new LinkedHashMap<>();
        settings.put("questions", String.join(",", expectedFiles.keySet()));
        for (Map.Entry<String, List<String>> question : expectedFiles.entrySet()) {
            settings.put("question." + question.getKey(), String.join(",", question.getValue()));
        }
        return with(settings);
    }

    private List<String> requiredList(String key) {
        List<String> values = new ArrayList<>();
        for (String item : required(key).split(",")) {
            String value = item.trim();
            if (!value.isEmpty()) {
                values.add(value);
            }
        }
        return List.copyOf(values);
    }

    private String required(String key) {
        String value = props.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing config value: " + key);
        }
        return value.trim();
    }

    /* Reads a positive whole-number setting or returns the supplied default. */
    public int positiveInt(String key, int fallback) {
        String value = optional(key, Integer.toString(fallback));
        try {
            int number = Integer.parseInt(value);
            if (number > 0) {
                return number;
            }
        } catch (NumberFormatException e) {
            // fall through to the error below
        }
        throw new IllegalStateException(
                "Config value '" + key + "' must be a positive whole number, but was: " + value);
    }

}

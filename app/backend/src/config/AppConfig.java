package config;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Collectors;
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
        return positiveInt("tester.timeout.seconds");
    }

    public int compileTimeoutSeconds() {
        return positiveInt("compile.timeout.seconds");
    }

    public int maxOutputBytes() {
        return positiveInt("tester.max.output.bytes");
    }

    public String testerMaxHeap() {
        return required("tester.max.heap");
    }

    public String placeholderFolder() {
        return required("placeholder.folder");
    }

    public Pattern usernamePattern() {
        return Pattern.compile(required("username.pattern"));
    }

    public String emailDomain() {
        return required("email.domain");
    }

    public int headerScanLines() {
        return Integer.parseInt(required("header.scan.lines"));
    }

    public Map<String, List<String>> expectedFiles() {
        Map<String, List<String>> filesByQuestion = new LinkedHashMap<>();
        for (String question : required("questions").split(",")) {
            String name = question.trim();
            if (!name.isEmpty()) {
                List<String> files = Arrays.stream(required("question." + name).split(","))
                        .map(String::trim)
                        .filter(file -> !file.isEmpty())
                        .collect(Collectors.toList());
                filesByQuestion.put(name, files);
            }
        }
        return Map.copyOf(filesByQuestion);
    }

    /** Value for an optional key, or {@code defaultValue} when it is absent or blank. */
    public String optional(String key, String defaultValue) {
        String value = props.getProperty(key);
        return value == null || value.isBlank() ? defaultValue : value.trim();
    }

    /** A copy of this config with one key replaced, used for command-line and GUI overrides. */
    public AppConfig with(String key, String value) {
        Properties copy = new Properties();
        copy.putAll(props);
        copy.setProperty(key, value);
        return new AppConfig(copy);
    }

    private String required(String key) {
        String value = props.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing config value: " + key);
        }
        return value.trim();
    }
    
    private int positiveInt(String key) {
        String value = required(key);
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

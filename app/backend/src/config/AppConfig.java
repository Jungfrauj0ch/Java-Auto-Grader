package config;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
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
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (String question : splitList(required("questions"))) {
            result.put(question, splitList(required("question." + question)));
        }
        return Collections.unmodifiableMap(result);
    }

    private String required(String key) {
        String value = props.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing config value: " + key);
        }
        return value.trim();
    }

    private static List<String> splitList(String csv) {
        return Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toList());
    }
}

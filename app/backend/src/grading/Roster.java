package grading;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Maps usernames to tutorial sections so analytics can be filtered by section.
 *
 * <p>The roster is a CSV of {@code username,section} (a header row is optional).
 * Submissions are often named with a term prefix such as
 * {@code 2023-2024-amy.tan.2025}, so a roster entry also matches a username that
 * ends with {@code -<entry>}.
 */
public final class Roster {

    public static final String UNASSIGNED = "Unassigned";

    private final Map<String, String> sections;

    private Roster(Map<String, String> sections) {
        this.sections = Map.copyOf(sections);
    }

    public static Roster empty() {
        return new Roster(Map.of());
    }

    /** Loads a roster file; a missing or blank path gives an empty roster. */
    public static Roster load(Path file) throws IOException {
        if (file == null || !Files.isRegularFile(file)) {
            return empty();
        }
        Map<String, String> sections = new LinkedHashMap<>();
        List<List<String>> rows = Csv.read(file);
        for (List<String> row : rows) {
            if (row.size() < 2 || row.get(0).isBlank() || row.get(0).trim().startsWith("#")) {
                continue;
            }
            String username = row.get(0).trim().toLowerCase(Locale.ROOT);
            if (username.equals("username")) {
                continue;
            }
            sections.put(username, row.get(1).trim());
        }
        return new Roster(sections);
    }

    public String sectionOf(String username) {
        String key = username.toLowerCase(Locale.ROOT);
        String exact = sections.get(key);
        if (exact != null) {
            return exact;
        }
        return sections.entrySet().stream()
                .filter(e -> key.endsWith("-" + e.getKey()))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(UNASSIGNED);
    }

    public int size() {
        return sections.size();
    }
}

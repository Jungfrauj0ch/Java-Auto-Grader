package validation;

import java.util.*;


final class ExpectedFilesSnapshot {

    private ExpectedFilesSnapshot() {
    }

    static Map<String, List<String>> copyOf(Map<String, List<String>> expectedFiles) {
        Map<String, List<String>> copy = new LinkedHashMap<>();
        for (var entry : expectedFiles.entrySet()) {
            copy.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return Collections.unmodifiableMap(copy);
    }
}

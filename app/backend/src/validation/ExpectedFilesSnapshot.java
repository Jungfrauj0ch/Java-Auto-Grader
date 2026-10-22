package validation;

import java.util.*;


final class ExpectedFilesSnapshot {

    private ExpectedFilesSnapshot() {
    }

    static Map<String, List<String>> copyOf(Map<String, List<String>> expectedFiles) {
        Map<String, List<String>> copy = new LinkedHashMap<>();
        expectedFiles.forEach((question, files) -> copy.put(question, List.copyOf(files)));
        return Collections.unmodifiableMap(copy);
    }
}

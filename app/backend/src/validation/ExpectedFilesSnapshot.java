package validation;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class ExpectedFilesSnapshot {

    private ExpectedFilesSnapshot() {
    }

    static Map<String, List<String>> copyOf(Map<String, List<String>> expectedFiles) {
        Map<String, List<String>> copy = new LinkedHashMap<>();
        expectedFiles.forEach((question, files) -> copy.put(question, List.copyOf(files)));
        return Collections.unmodifiableMap(copy);
    }
}

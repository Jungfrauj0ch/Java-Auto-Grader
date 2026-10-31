package ai;

import java.io.IOException;

/** Provider boundary can be replaced by a deterministic fake in tests. */
@FunctionalInterface
public interface AiProvider {
    /** Returns the structured assistant JSON, not a grading result. */
    String review(AiRequest request) throws IOException;
}

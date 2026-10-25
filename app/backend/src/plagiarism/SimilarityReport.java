package plagiarism;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Result of one similarity check.
 *
 * @param source    arranged folder that was checked
 * @param settings  settings used
 * @param compared  students compared per question, in question order
 * @param skipped   students left out per question because their answer was missing or too short
 * @param pairs     reported pairs, most similar first: every flagged pair plus the top few per question
 */
public record SimilarityReport(Path source, PlagiarismSettings settings, Map<String, Integer> compared,
        Map<String, Integer> skipped, List<PairMatch> pairs) {

    public SimilarityReport {
        compared = Map.copyOf(compared);
        skipped = Map.copyOf(skipped);
        pairs = List.copyOf(pairs);
    }

    public List<String> questions() {
        List<String> questions = new ArrayList<>(compared.keySet());
        Collections.sort(questions);
        return questions;
    }

    public boolean flagged(PairMatch pair) {
        return pair.similarity() >= settings.threshold();
    }

    public long flaggedCount() {
        long count = 0;
        for (PairMatch pair : pairs) {
            if (flagged(pair)) {
                count++;
            }
        }
        return count;
    }
}

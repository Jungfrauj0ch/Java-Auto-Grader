package plagiarism;

import java.nio.file.Path;
import java.util.*;

// AI-generated (Claude Code): bundles the per-question counts and reported pairs of one check.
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

    // AI-generated (Claude Code): lists the checked questions in sorted order.
    public List<String> questions() {
        List<String> questions = new ArrayList<>(compared.keySet());
        Collections.sort(questions);
        return questions;
    }

    // AI-generated (Claude Code): applies the configured similarity threshold.
    public boolean flagged(PairMatch pair) {
        return pair.similarity() >= settings.threshold();
    }

    // AI-generated (Claude Code): counts the pairs at or above the threshold.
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

package plagiarism;

import java.util.*;

// AI-generated (Claude Code): holds one pair's scores and matching blocks.
/**
 * How similar two students' answers to one question are.
 *
 * @param similarity shared fingerprints as a percentage of the smaller document's fingerprints,
 *                   so copying a whole answer into a longer one still scores high
 * @param jaccard    shared fingerprints as a percentage of both documents' fingerprints together
 * @param regions    matching blocks, in the order they appear in {@code a}
 */
public record PairMatch(SourceDocument a, SourceDocument b, double similarity, double jaccard,
        List<MatchRegion> regions) {

    // AI-generated (Claude Code): one matching line range in each answer.
    /**
     * A block of code that appears in both students' work. Lines are 1-based and inclusive.
     *
     * @param id identifies the block on both sides of the side-by-side report
     */
    public record MatchRegion(int id, String fileA, int startA, int endA, String fileB, int startB, int endB) {

        MatchRegion withId(int newId) {
            return new MatchRegion(newId, fileA, startA, endA, fileB, startB, endB);
        }

        // AI-generated (Claude Code): checks whether another region lies inside this one in both answers.
        /** True when {@code other} lies inside this region in both answers. */
        boolean encloses(MatchRegion other) {
            return fileA.equals(other.fileA) && fileB.equals(other.fileB)
                    && startA <= other.startA && other.endA <= endA
                    && startB <= other.startB && other.endB <= endB;
        }
    }

    public PairMatch {
        regions = List.copyOf(regions);
    }

    public String question() {
        return a.question();
    }

    /** Distinct lines of {@code a} inside a matching block. */
    public int matchedLinesA() {
        return countMatchedLines(true);
    }

    /** Distinct lines of {@code b} inside a matching block. */
    public int matchedLinesB() {
        return countMatchedLines(false);
    }

    // AI-generated (Claude Code): counts each file:line once because blocks can overlap; refactored with
    // Claude Opus 5.5 to replace two near-identical methods.
    /** Blocks can overlap, so each "file:line" is counted once. */
    private int countMatchedLines(boolean sideA) {
        Set<String> lines = new HashSet<>();
        for (MatchRegion region : regions) {
            String file = sideA ? region.fileA() : region.fileB();
            int start = sideA ? region.startA() : region.startB();
            int end = sideA ? region.endA() : region.endB();
            for (int line = start; line <= end; line++) {
                lines.add(file + ":" + line);
            }
        }
        return lines.size();
    }
}

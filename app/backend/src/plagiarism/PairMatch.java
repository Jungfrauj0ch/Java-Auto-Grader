package plagiarism;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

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

    /**
     * A block of code that appears in both students' work. Lines are 1-based and inclusive.
     *
     * @param id identifies the block on both sides of the side-by-side report
     */
    public record MatchRegion(int id, String fileA, int startA, int endA, String fileB, int startB, int endB) {

        MatchRegion withId(int newId) {
            return new MatchRegion(newId, fileA, startA, endA, fileB, startB, endB);
        }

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
        Set<String> lines = new HashSet<>();
        for (MatchRegion region : regions) {
            addLines(lines, region.fileA(), region.startA(), region.endA());
        }
        return lines.size();
    }

    /** Distinct lines of {@code b} inside a matching block. */
    public int matchedLinesB() {
        Set<String> lines = new HashSet<>();
        for (MatchRegion region : regions) {
            addLines(lines, region.fileB(), region.startB(), region.endB());
        }
        return lines.size();
    }

    private static void addLines(Set<String> lines, String file, int start, int end) {
        for (int line = start; line <= end; line++) {
            lines.add(file + ":" + line);
        }
    }
}

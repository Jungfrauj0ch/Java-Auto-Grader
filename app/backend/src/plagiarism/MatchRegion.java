package plagiarism;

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

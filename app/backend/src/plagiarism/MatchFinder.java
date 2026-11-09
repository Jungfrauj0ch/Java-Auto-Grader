package plagiarism;

import plagiarism.Fingerprinter.Fingerprint;
import plagiarism.PairMatch.MatchRegion;

import java.util.*;

// AI-generated (Claude Code): turns shared fingerprints into line ranges for the side-by-side report.
/**
 * Turns the fingerprints two answers share into matching line ranges for the report.
 *
 * <p>Shared fingerprints that follow each other closely, in the same order in both answers,
 * are joined into one block. Each block becomes a {@link MatchRegion}.
 */
final class MatchFinder {

    /** How many places in answer B one fingerprint is followed to, so heavily repeated code stays cheap. */
    private static final int MAX_OCCURRENCES = 4;

    private final int kgram;
    /** Largest distance in k-grams between two fingerprints of the same block. */
    private final int maxGap;

    MatchFinder(int kgram, int window) {
        this.kgram = kgram;
        this.maxGap = kgram + window;
    }

    // AI-generated (Claude Code): builds blocks, removes duplicate and enclosed regions, and numbers the
    // rest.
    List<MatchRegion> find(SourceDocument a, SourceDocument b, Set<Long> shared) {
        List<Block> blocks = buildBlocks(a, b, shared);
        Collections.sort(blocks);
        List<MatchRegion> regions = new ArrayList<>();
        for (Block block : blocks) {
            MatchRegion region = toRegion(block, a, b);
            if (!regions.contains(region)) {
                regions.add(region);
            }
        }
        List<MatchRegion> numbered = new ArrayList<>();
        for (MatchRegion region : withoutEnclosed(regions)) {
            numbered.add(region.withId(numbered.size() + 1));
        }
        return numbered;
    }

    // AI-generated (Claude Code): greedily extends open blocks with shared fingerprints that follow in order
    // in both answers.
    private List<Block> buildBlocks(SourceDocument a, SourceDocument b, Set<Long> shared) {
        Map<Long, List<Fingerprint>> placesInB = placesOf(b, shared);
        List<Block> blocks = new ArrayList<>();
        List<Block> open = new ArrayList<>(); // blocks the next fingerprint of A could still extend
        for (Fingerprint inA : a.fingerprints()) {
            List<Fingerprint> matches = placesInB.get(inA.hash());
            if (matches == null) {
                continue;
            }
            closeUnreachable(open, inA);
            for (Fingerprint inB : matches) {
                Block extendable = firstAccepting(open, inA, inB);
                if (extendable != null) {
                    extendable.extend(inA, inB);
                } else {
                    Block block = new Block(inA, inB);
                    open.add(block);
                    blocks.add(block);
                }
            }
        }
        return blocks;
    }

    // AI-generated (Claude Code): drops open blocks too far behind to be extended.
    /** Drops the open blocks that fingerprint {@code inA} is too far from to ever extend. */
    private void closeUnreachable(List<Block> open, Fingerprint inA) {
        Iterator<Block> blocks = open.iterator();
        while (blocks.hasNext()) {
            if (!blocks.next().canReach(inA, maxGap)) {
                blocks.remove();
            }
        }
    }

    // AI-generated (Claude Code): finds the first open block that this fingerprint pair continues.
    private Block firstAccepting(List<Block> open, Fingerprint inA, Fingerprint inB) {
        for (Block block : open) {
            if (block.accepts(inA, inB, maxGap)) {
                return block;
            }
        }
        return null;
    }

    // AI-generated (Claude Code): indexes where shared fingerprints occur, capped so repeated code stays
    // cheap; refactored with Claude Opus 5.5 to use computeIfAbsent.
    /** Where each shared fingerprint occurs in the document, up to {@link #MAX_OCCURRENCES} places each. */
    private static Map<Long, List<Fingerprint>> placesOf(SourceDocument document, Set<Long> shared) {
        Map<Long, List<Fingerprint>> places = new HashMap<>();
        for (Fingerprint fingerprint : document.fingerprints()) {
            if (!shared.contains(fingerprint.hash())) {
                continue;
            }
            List<Fingerprint> list = places.computeIfAbsent(fingerprint.hash(), hash -> new ArrayList<>());
            if (list.size() < MAX_OCCURRENCES) {
                list.add(fingerprint);
            }
        }
        return places;
    }

    // AI-generated (Claude Code): converts k-gram positions into 1-based line ranges.
    private MatchRegion toRegion(Block block, SourceDocument a, SourceDocument b) {
        SourceDocument.SourceFile fileA = a.files().get(block.fileA);
        SourceDocument.SourceFile fileB = b.files().get(block.fileB);
        return new MatchRegion(0,
                fileA.name(), firstLine(fileA, block.firstA), lastLine(fileA, block.lastA),
                fileB.name(), firstLine(fileB, block.firstB), lastLine(fileB, block.lastB));
    }

    private static int firstLine(SourceDocument.SourceFile file, int kgramStart) {
        return file.tokens().get(kgramStart).line();
    }

    /** Line of the last token in the k-gram that starts at {@code kgramStart}. */
    private int lastLine(SourceDocument.SourceFile file, int kgramStart) {
        int lastToken = Math.min(file.tokens().size() - 1, kgramStart + kgram - 1);
        return file.tokens().get(lastToken).line();
    }

    // AI-generated (Claude Code): keeps only regions that are not inside another region.
    /** Repeated code inside a block also matches itself at other offsets; keep only the enclosing block. */
    private static List<MatchRegion> withoutEnclosed(List<MatchRegion> regions) {
        List<MatchRegion> kept = new ArrayList<>();
        for (MatchRegion region : regions) {
            boolean enclosed = false;
            for (MatchRegion other : regions) {
                if (!other.equals(region) && other.encloses(region)) {
                    enclosed = true;
                    break;
                }
            }
            if (!enclosed) {
                kept.add(region);
            }
        }
        return kept;
    }

    // AI-generated (Claude Code): a growing run of shared fingerprints in the same order in both answers.
    /**
     * A run of shared fingerprints, in the same order in both answers. Positions are k-gram indexes.
     * Blocks sort by where they start in answer A.
     */
    private static final class Block implements Comparable<Block> {
        final int fileA;
        final int fileB;
        final int firstA;
        final int firstB;
        int lastA;
        int lastB;

        Block(Fingerprint inA, Fingerprint inB) {
            fileA = inA.file();
            fileB = inB.file();
            firstA = lastA = inA.start();
            firstB = lastB = inB.start();
        }

        /** False once A has moved too far on (or into another file) for this block to grow again. */
        boolean canReach(Fingerprint inA, int maxGap) {
            return inA.file() == fileA && inA.start() - lastA <= maxGap;
        }

        boolean accepts(Fingerprint inA, Fingerprint inB, int maxGap) {
            return canReach(inA, maxGap) && inB.file() == fileB
                    && inA.start() > lastA
                    && inB.start() > lastB && inB.start() - lastB <= maxGap;
        }

        void extend(Fingerprint inA, Fingerprint inB) {
            lastA = inA.start();
            lastB = inB.start();
        }

        @Override
        public int compareTo(Block other) {
            if (fileA != other.fileA) {
                return Integer.compare(fileA, other.fileA);
            }
            return Integer.compare(firstA, other.firstA);
        }
    }
}

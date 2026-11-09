package plagiarism;

import plagiarism.JavaTokenizer.Token;

import java.util.*;

// AI-generated (Claude Code): turns token streams into MOSS-style winnowed fingerprints.
/**
 * Hashes every run of k tokens and keeps a small, position-independent sample using
 * winnowing (Schleimer, Wilkerson and Aiken, 2003, the algorithm behind MOSS).
 *
 * <p>Winnowing keeps the smallest hash in every window of {@code window} consecutive
 * k-grams. Any shared run of at least {@code k + window - 1} tokens is then guaranteed to
 * produce at least one shared fingerprint, while noise shorter than {@code k} tokens never does.
 */
public final class Fingerprinter {

    /** Selected k-gram hash, source-file index and starting token index. */
    public record Fingerprint(long hash, int file, int start) {
    }

    private static final long BASE = 1_000_003L;

    private final int kgramSize;
    private final int windowSize;

    // AI-generated (Claude Code): validates the k-gram and window sizes.
    public Fingerprinter(int kgramSize, int windowSize) {
        if (kgramSize < 1 || windowSize < 1) {
            throw new IllegalArgumentException("k-gram size and window must be at least 1");
        }
        this.kgramSize = kgramSize;
        this.windowSize = windowSize;
    }

    public int k() {
        return kgramSize;
    }

    // AI-generated (Claude Code): keeps the rightmost minimum hash of each window and skips repeats of the
    // previous pick.
    /** Winnowed fingerprints for one file; empty when the file is shorter than k tokens. */
    public List<Fingerprint> winnow(List<Token> tokens, int file) {
        long[] hashes = kgramHashes(tokens);
        List<Fingerprint> selected = new ArrayList<>();
        if (hashes.length == 0) {
            return selected;
        }
        int windowCount = Math.max(1, hashes.length - windowSize + 1);
        int lastSelected = -1;
        for (int start = 0; start < windowCount; start++) {
            int end = Math.min(start + windowSize, hashes.length);
            int minimum = rightmostMinimum(hashes, start, end);
            if (minimum == lastSelected) {
                continue;
            }
            selected.add(new Fingerprint(hashes[minimum], file, minimum));
            lastSelected = minimum;
        }
        return selected;
    }

    // AI-generated (Claude Code): finds a window's smallest hash, preferring the rightmost on ties.
    /** Ties go to the rightmost hash, so overlapping windows can reuse a fingerprint. */
    private static int rightmostMinimum(long[] hashes, int start, int end) {
        int minimum = start;
        for (int index = start + 1; index < end; index++) {
            if (hashes[index] <= hashes[minimum]) {
                minimum = index;
            }
        }
        return minimum;
    }

    // AI-generated (Claude Code): collects every k-gram hash so starter code can be removed completely.
    /** Every k-gram hash, used for starter code so that none of it survives in a student's fingerprints. */
    public Set<Long> allHashes(List<Token> tokens) {
        Set<Long> all = new HashSet<>();
        for (long hash : kgramHashes(tokens)) {
            all.add(hash);
        }
        return all;
    }

    // AI-generated (Claude Code): computes a rolling polynomial hash per k-gram in one pass, then mixes each
    // one.
    /** Rolling polynomial hash of each k-gram, mixed so that the minimum in a window is well spread. */
    long[] kgramHashes(List<Token> tokens) {
        int count = tokens.size() - kgramSize + 1;
        if (count <= 0) {
            return new long[0];
        }
        long highestPower = 1;
        for (int index = 1; index < kgramSize; index++) {
            highestPower *= BASE;
        }

        // Build the first hash, then slide by removing one token and adding the next.
        long rollingHash = 0;
        for (int index = 0; index < kgramSize; index++) {
            rollingHash = rollingHash * BASE + tokenHash(tokens.get(index));
        }
        long[] hashes = new long[count];
        hashes[0] = mix(rollingHash);
        for (int start = 1; start < count; start++) {
            rollingHash -= tokenHash(tokens.get(start - 1)) * highestPower;
            rollingHash = rollingHash * BASE + tokenHash(tokens.get(start + kgramSize - 1));
            hashes[start] = mix(rollingHash);
        }
        return hashes;
    }

    private static long tokenHash(Token token) {
        return token.kind().hashCode() & 0xffffffffL;
    }

    // AI-generated (Claude Code): applies the MurmurHash3 finaliser so similar k-grams get unrelated hashes.
    /** MurmurHash3 finaliser. */
    private static long mix(long hash) {
        hash ^= hash >>> 33;
        hash *= 0xff51afd7ed558ccdL;
        hash ^= hash >>> 33;
        hash *= 0xc4ceb9fe1a85ec53L;
        hash ^= hash >>> 33;
        return hash;
    }
}

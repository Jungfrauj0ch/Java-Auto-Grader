package plagiarism;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Hashes every run of k tokens and keeps a small, position-independent sample using
 * winnowing (Schleimer, Wilkerson and Aiken, 2003, the algorithm behind MOSS).
 *
 * <p>Winnowing keeps the smallest hash in every window of {@code window} consecutive
 * k-grams. Any shared run of at least {@code k + window - 1} tokens is then guaranteed to
 * produce at least one shared fingerprint, while noise shorter than {@code k} tokens never does.
 */
public final class Fingerprinter {

    private static final long BASE = 1_000_003L;

    private final int k;
    private final int window;

    public Fingerprinter(int k, int window) {
        if (k < 1 || window < 1) {
            throw new IllegalArgumentException("k-gram size and window must be at least 1");
        }
        this.k = k;
        this.window = window;
    }

    public int k() {
        return k;
    }

    /** Winnowed fingerprints for one file; empty when the file is shorter than k tokens. */
    public List<Fingerprint> winnow(List<Token> tokens, int file) {
        long[] hashes = kgramHashes(tokens);
        List<Fingerprint> selected = new ArrayList<>();
        if (hashes.length == 0) {
            return selected;
        }
        int windows = Math.max(1, hashes.length - window + 1);
        int last = -1;
        for (int start = 0; start < windows; start++) {
            int end = Math.min(start + window, hashes.length);
            int min = start;
            for (int i = start; i < end; i++) {
                if (hashes[i] <= hashes[min]) { min = i; } // rightmost minimum, as in the paper
            }
            if (min != last) {
                selected.add(new Fingerprint(hashes[min], file, min));
                last = min;
            }
        }
        return selected;
    }

    /** Every k-gram hash, used for starter code so that none of it survives in a student's fingerprints. */
    public Set<Long> allHashes(List<Token> tokens) {
        Set<Long> all = new HashSet<>();
        for (long hash : kgramHashes(tokens)) { all.add(hash); }
        return all;
    }

    /** Rolling polynomial hash of each k-gram, mixed so that the minimum in a window is well spread. */
    long[] kgramHashes(List<Token> tokens) {
        int count = tokens.size() - k + 1;
        if (count <= 0) {
            return new long[0];
        }
        long highest = 1;
        for (int i = 1; i < k; i++) { highest *= BASE; }
        long[] hashes = new long[count];
        long rolling = 0;
        for (int i = 0; i < tokens.size(); i++) {
            if (i >= k) {
                rolling -= tokenHash(tokens.get(i - k)) * highest;
            }
            rolling = rolling * BASE + tokenHash(tokens.get(i));
            if (i >= k - 1) {
                hashes[i - k + 1] = mix(rolling);
            }
        }
        return hashes;
    }

    private static long tokenHash(Token token) {
        return token.kind().hashCode() & 0xffffffffL;
    }

    /** MurmurHash3 finaliser. */
    private static long mix(long h) {
        h ^= h >>> 33;
        h *= 0xff51afd7ed558ccdL;
        h ^= h >>> 33;
        h *= 0xc4ceb9fe1a85ec53L;
        h ^= h >>> 33;
        return h;
    }
}

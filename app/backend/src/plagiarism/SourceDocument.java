package plagiarism;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * One student's code for one question, ready to compare.
 *
 * @param username     student folder name
 * @param question     question folder name, e.g. {@code Q1}
 * @param files        the question's Java files in a stable order
 * @param fingerprints winnowed fingerprints of all files, starter code removed
 */
public record SourceDocument(String username, String question, List<SourceFile> files,
        List<Fingerprint> fingerprints) {

    /** One Java file: its name relative to the question folder, its lines and its tokens. */
    public record SourceFile(String name, List<String> lines, List<Token> tokens) {
    }

    public SourceDocument {
        files = List.copyOf(files);
        fingerprints = List.copyOf(fingerprints);
    }

    public int tokenCount() {
        int count = 0;
        for (SourceFile file : files) {
            count += file.tokens().size();
        }
        return count;
    }

    public Set<Long> hashes() {
        Set<Long> hashes = new HashSet<>();
        for (Fingerprint fingerprint : fingerprints) {
            hashes.add(fingerprint.hash());
        }
        return hashes;
    }

    /** The same document with fingerprints in {@code excluded} removed. */
    public SourceDocument without(Set<Long> excluded) {
        if (excluded.isEmpty()) {
            return this;
        }
        List<Fingerprint> kept = new ArrayList<>();
        for (Fingerprint fingerprint : fingerprints) {
            if (!excluded.contains(fingerprint.hash())) {
                kept.add(fingerprint);
            }
        }
        return new SourceDocument(username, question, files, kept);
    }
}

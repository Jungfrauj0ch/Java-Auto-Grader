package plagiarism;

import plagiarism.Fingerprinter.Fingerprint;
import plagiarism.JavaTokenizer.Token;

import java.util.*;

// AI-generated (Claude Code): holds one student's files, tokens and fingerprints for one question.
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

    // AI-generated (Claude Code): collects the fingerprint hashes into a set for fast intersection.
    public Set<Long> hashes() {
        Set<Long> hashes = new HashSet<>();
        for (Fingerprint fingerprint : fingerprints) {
            hashes.add(fingerprint.hash());
        }
        return hashes;
    }

    // AI-generated (Claude Code): returns a copy with starter-code fingerprints removed.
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

package plagiarism;

/**
 * A selected k-gram hash and where it came from.
 *
 * @param hash  hash of k consecutive token kinds
 * @param file  index of the source file within its {@link SourceDocument}
 * @param start index of the k-gram's first token within that file
 */
public record Fingerprint(long hash, int file, int start) {
}

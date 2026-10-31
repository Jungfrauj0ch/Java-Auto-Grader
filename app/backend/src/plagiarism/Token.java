package plagiarism;

/**
 * One normalised Java token.
 *
 * @param kind what the comparison sees: {@code ID} for any identifier, {@code LIT} for any
 *             literal, otherwise the keyword or operator itself
 * @param text the original source text, kept for debugging
 * @param line 1-based source line, used to highlight matches
 */
public record Token(String kind, String text, int line) {
}

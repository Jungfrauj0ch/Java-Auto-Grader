/**
 * Plagiarism check: finds students whose answers to a question share large blocks of code.
 *
 * <ul>
 *   <li>{@link plagiarism.JavaTokenizer} turns source into tokens that ignore names, literals,
 *       comments and layout.</li>
 *   <li>{@link plagiarism.Fingerprinter} hashes runs of tokens and keeps a winnowed sample (as MOSS does).</li>
 *   <li>{@link plagiarism.SourceLoader} reads each student's answer into a {@link plagiarism.SourceDocument}.</li>
 *   <li>{@link plagiarism.SimilarityChecker} compares every pair of students per question, ignoring
 *       starter code; {@link plagiarism.MatchFinder} locates the matching blocks.</li>
 *   <li>{@link plagiarism.HtmlReportWriter} writes the report: an {@link plagiarism.IndexPage} of
 *       pairs and a side-by-side {@link plagiarism.PairPage} for each.</li>
 * </ul>
 *
 * Input is the arranged folder the grading pipeline leaves behind; the check runs separately
 * from grading and never changes marks.
 */
package plagiarism;

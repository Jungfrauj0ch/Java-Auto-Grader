package plagiarism;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.List;

import csv.CsvCodec;
import filesystem.FileTree;

// AI-generated (Claude Code): writes the report folder: index page, pair pages and CSV.
/**
 * Writes a similarity report as static HTML: {@code index.html} lists the pairs (see
 * {@link IndexPage}) and one {@code pair-<n>.html} per pair shows both answers side by side
 * (see {@link PairPage}). Pages are self-contained, so the folder can be zipped and shared.
 */
public final class HtmlReportWriter {

    /** Every listed pair as CSV, written next to {@code index.html}. */
    public static final String PAIRS_CSV = "pairs.csv";

    private static final DateTimeFormatter FOLDER_NAME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    // AI-generated (Claude Code): computes the CSP hash of the report's own script from the code.
    /*
     * A Content-Security-Policy script source, 'sha256-...', allowing exactly the report's own sorting and
     * filtering script. The hash is taken from the code, never from a served file, so a script that
     * reached a report some other way (e.g. inside student code) still cannot run.
     */
    public static final String SCRIPT_SOURCE = "'sha256-" + sha256Base64(IndexPage.SCRIPT_BODY) + "'";

    // AI-generated (Claude Code): writes into a hidden staging folder and publishes it only when complete.
    /** Writes the report into a new timestamped folder under {@code root} and returns that folder. */
    public Path write(SimilarityReport report, Path root) throws IOException {
        Files.createDirectories(root);
        LocalDateTime now = LocalDateTime.now();
        // Write into a hidden folder first, so nobody ever opens a half-written report.
        Path staging = Files.createTempDirectory(root, ".pending-");
        try {
            writePages(report, now, staging);
            return publish(staging, root, now.format(FOLDER_NAME));
        } catch (IOException | RuntimeException e) {
            try { FileTree.deleteRecursively(staging); } catch (IOException cleanup) { e.addSuppressed(cleanup); }
            throw e;
        }
    }

    // AI-generated (Claude Code): hashes text with SHA-256 for the Content-Security-Policy.
    private static String sha256Base64(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every Java runtime", e);
        }
    }

    static String pageName(int pairIndex) {
        return "pair-" + (pairIndex + 1) + ".html";
    }

    // AI-generated (Claude Code): writes index.html, pairs.csv and every pair page.
    private static void writePages(SimilarityReport report, LocalDateTime now, Path folder) throws IOException {
        Files.writeString(folder.resolve("index.html"), IndexPage.render(report, now), StandardCharsets.UTF_8);
        Files.writeString(folder.resolve(PAIRS_CSV), pairsCsv(report), StandardCharsets.UTF_8);
        List<PairMatch> pairs = report.pairs();
        for (int i = 0; i < pairs.size(); i++) {
            Files.writeString(folder.resolve(pageName(i)), PairPage.render(report, pairs.get(i)), StandardCharsets.UTF_8);
        }
    }

    // AI-generated (Claude Code): exports the listed pairs as CSV.
    /** The listed pairs as a table, most similar first, for spreadsheets and the web interface. */
    private static String pairsCsv(SimilarityReport report) {
        StringBuilder csv = new StringBuilder(CsvCodec.row(List.of("question", "student_a", "student_b",
                "similarity", "overlap", "matched_lines_a", "matched_lines_b", "flagged", "page"))).append('\n');
        List<PairMatch> pairs = report.pairs();
        for (int i = 0; i < pairs.size(); i++) {
            PairMatch pair = pairs.get(i);
            csv.append(CsvCodec.row(List.of(pair.question(), pair.a().username(), pair.b().username(),
                    Html.percent(pair.similarity()), Html.percent(pair.jaccard()),
                    Integer.toString(pair.matchedLinesA()), Integer.toString(pair.matchedLinesB()),
                    Boolean.toString(report.flagged(pair)), pageName(i)))).append('\n');
        }
        return csv.toString();
    }

    // AI-generated (Claude Code): moves the staging folder into place atomically, picking a free name if
    // taken.
    /** Renames the finished folder to {@code name}, or {@code name-2}, {@code name-3}... if that is taken. */
    private static Path publish(Path staging, Path root, String name) throws IOException {
        for (int attempt = 1; ; attempt++) {
            Path destination = root.resolve(attempt == 1 ? name : name + "-" + attempt);
            if (Files.exists(destination)) {
                continue;
            }
            try {
                return Files.move(staging, destination, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                return Files.move(staging, destination);
            } catch (FileAlreadyExistsException takenMeanwhile) {
                // another report took this name between the check and the move; try the next one
            }
        }
    }
}

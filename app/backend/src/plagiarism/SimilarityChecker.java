package plagiarism;

import filesystem.FileTree;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

// AI-generated (Claude Code): runs the pairwise comparison for every question.
/**
 * Compares every pair of students, one question at a time.
 *
 * <p>Input is an arranged folder, {@code <arranged>/<username>/<question>/*.java}, as left by
 * the grading pipeline. Tester files are ignored, and so is any code that also appears in the
 * starter template.
 */
public final class SimilarityChecker {

    // AI-generated (Claude Code): orders pairs by similarity, then question, then student; refactored with
    // Claude Opus 5.5 to use a comparator chain.
    /** Most similar first; ties by question, then by the first student's name. */
    private static final Comparator<PairMatch> MOST_SIMILAR_FIRST =
            Comparator.comparingDouble(PairMatch::similarity).reversed()
                    .thenComparing(PairMatch::question)
                    .thenComparing(pair -> pair.a().username());

    private final PlagiarismSettings settings;
    private final Fingerprinter fingerprinter;
    private final SourceLoader loader;
    private final MatchFinder matchFinder;

    public SimilarityChecker(PlagiarismSettings settings, String testerSuffix) {
        this.settings = settings;
        this.fingerprinter = new Fingerprinter(settings.kgram(), settings.window());
        this.loader = new SourceLoader(fingerprinter, testerSuffix);
        this.matchFinder = new MatchFinder(settings.kgram(), settings.window());
    }

    // AI-generated (Claude Code): checks each question and collects counts and pairs; refactored with Claude
    // Opus 5.5 to split it into smaller helpers.
    /**
     * For each question: load every student's answer, drop the ones too short to compare, compare
     * every remaining pair and keep the pairs worth showing.
     *
     * @param questions the configured question folders; empty to use every folder found
     */
    public SimilarityReport check(Path arranged, Collection<String> questions) throws IOException {
        List<Path> students = SourceLoader.studentFolders(arranged);
        Map<String, Integer> comparedPerQuestion = new LinkedHashMap<>();
        Map<String, Integer> skippedPerQuestion = new LinkedHashMap<>();
        List<PairMatch> reported = new ArrayList<>();

        for (String question : questionsToCheck(questions, students)) {
            List<SourceDocument> answers = comparableAnswers(students, question);
            comparedPerQuestion.put(question, answers.size());
            skippedPerQuestion.put(question, students.size() - answers.size());
            reported.addAll(pairsToShow(compareEveryPair(answers)));
        }

        reported.sort(MOST_SIMILAR_FIRST);
        return new SimilarityReport(arranged, settings, comparedPerQuestion, skippedPerQuestion, reported);
    }

    // AI-generated (Claude Code): uses the configured questions or discovers them from student folders;
    // extracted from check() with Claude Opus 5.5.
    /** The configured questions, or every question folder any student has when none are configured. Sorted. */
    private static List<String> questionsToCheck(Collection<String> configured, List<Path> students)
            throws IOException {
        List<String> questions = new ArrayList<>(configured);
        if (questions.isEmpty()) {
            questions.addAll(discoverQuestions(students));
        }
        Collections.sort(questions);
        return questions;
    }

    // AI-generated (Claude Code): gathers every question folder name across students.
    private static Set<String> discoverQuestions(List<Path> students) throws IOException {
        Set<String> questions = new HashSet<>();
        for (Path student : students) {
            questions.addAll(questionFolders(student));
        }
        return questions;
    }

    // AI-generated (Claude Code): lists one student's visible question folders.
    private static List<String> questionFolders(Path student) throws IOException {
        List<String> questions = new ArrayList<>();
        for (Path folder : FileTree.list(student)) {
            String name = folder.getFileName().toString();
            if (!Files.isDirectory(folder) || name.startsWith(".")) {
                continue;
            }
            questions.add(name);
        }
        return questions;
    }

    // AI-generated (Claude Code): loads answers, removes starter code and skips answers below minTokens;
    // refactored with Claude Opus 5.5 to rename it from answers().
    /**
     * Every student's answer with starter code removed. Answers where the student wrote fewer than
     * {@code minTokens} tokens of their own are left out, so an unattempted question is not compared.
     */
    private List<SourceDocument> comparableAnswers(List<Path> students, String question) throws IOException {
        Set<Long> starterCode = starterHashes(question);
        List<SourceDocument> answers = new ArrayList<>();
        for (Path student : students) {
            SourceDocument answer = loader.load(student.getFileName().toString(), question, student.resolve(question));
            if (answer != null && ownTokenCount(answer, starterCode) >= settings.minTokens()) {
                answers.add(answer.without(starterCode));
            }
        }
        return answers;
    }

    // AI-generated (Claude Code): counts tokens not covered by a starter-code k-gram; refactored with Claude
    // Opus 5.5 to rename its variables.
    /** Tokens the student wrote themselves: every token that is not inside a run of starter code. */
    private int ownTokenCount(SourceDocument answer, Set<Long> starterCode) {
        int ownTokens = 0;
        for (SourceDocument.SourceFile file : answer.files()) {
            // Mark every token covered by a k-gram that also appears in the starter code.
            long[] kgramHashes = fingerprinter.kgramHashes(file.tokens());
            boolean[] fromStarter = new boolean[file.tokens().size()];
            for (int start = 0; start < kgramHashes.length; start++) {
                if (starterCode.contains(kgramHashes[start])) {
                    Arrays.fill(fromStarter, start, start + settings.kgram(), true);
                }
            }
            for (boolean starter : fromStarter) {
                if (!starter) {
                    ownTokens++;
                }
            }
        }
        return ownTokens;
    }

    // AI-generated (Claude Code): hashes every k-gram of the question's starter code.
    /** Every k-gram hash of the starter code for this question; empty when there is no template. */
    private Set<Long> starterHashes(String question) throws IOException {
        Set<Long> hashes = new HashSet<>();
        if (settings.templateDir() == null) {
            return hashes;
        }
        SourceDocument starter = loader.load("", question, settings.templateDir().resolve(question));
        if (starter != null) {
            for (SourceDocument.SourceFile file : starter.files()) {
                hashes.addAll(fingerprinter.allHashes(file.tokens()));
            }
        }
        return hashes;
    }

    // AI-generated (Claude Code): compares each unordered pair once, reusing each answer's hash set;
    // refactored with Claude Opus 5.5 to rename it from compareAll().
    /** Each pair of answers once (A with B, never also B with A); pairs that share nothing are left out. */
    private List<PairMatch> compareEveryPair(List<SourceDocument> answers) {
        // Each answer's fingerprint set is built once, not once per pair.
        List<Set<Long>> hashes = new ArrayList<>();
        for (SourceDocument answer : answers) {
            hashes.add(answer.hashes());
        }
        List<PairMatch> pairs = new ArrayList<>();
        for (int i = 0; i < answers.size(); i++) {
            for (int j = i + 1; j < answers.size(); j++) {
                PairMatch pair = compare(answers.get(i), hashes.get(i), answers.get(j), hashes.get(j));
                if (pair != null) {
                    pairs.add(pair);
                }
            }
        }
        return pairs;
    }

    // AI-generated (Claude Code): scores shared fingerprints over the smaller answer, plus Jaccard overlap;
    // refactored with Claude Opus 5.5 to name the denominators.
    /**
     * The pair's scores and matching blocks, or null when the answers share nothing.
     *
     * <p>Similarity divides by the smaller answer, so an answer copied into a longer one still
     * scores high. Jaccard (shown as "overlap") divides by both answers together.
     */
    private PairMatch compare(SourceDocument a, Set<Long> hashesA, SourceDocument b, Set<Long> hashesB) {
        Set<Long> shared = new HashSet<>(hashesA);
        shared.retainAll(hashesB);
        if (shared.isEmpty()) {
            return null;
        }
        int smaller = Math.min(hashesA.size(), hashesB.size());
        int union = hashesA.size() + hashesB.size() - shared.size();
        double similarity = 100.0 * shared.size() / smaller;
        double jaccard = 100.0 * shared.size() / union;
        return new PairMatch(a, b, similarity, jaccard, matchFinder.find(a, b, shared));
    }

    // AI-generated (Claude Code): keeps every flagged pair plus the top N per question; refactored with
    // Claude Opus 5.5 to rename it from worthShowing().
    /** Every flagged pair, plus the most similar few even when none is flagged. */
    private List<PairMatch> pairsToShow(List<PairMatch> pairs) {
        List<PairMatch> sorted = new ArrayList<>(pairs);
        sorted.sort(MOST_SIMILAR_FIRST);
        List<PairMatch> shown = new ArrayList<>();
        for (int rank = 0; rank < sorted.size(); rank++) {
            PairMatch pair = sorted.get(rank);
            if (rank < settings.top() || pair.similarity() >= settings.threshold()) {
                shown.add(pair);
            }
        }
        return shown;
    }
}

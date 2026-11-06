package plagiarism;

import filesystem.FileTree;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/**
 * Compares every pair of students, one question at a time.
 *
 * <p>Input is an arranged folder, {@code <arranged>/<username>/<question>/*.java}, as left by
 * the grading pipeline. Tester files are ignored, and so is any code that also appears in the
 * starter template.
 */
public final class SimilarityChecker {

    /** Most similar first; ties by question, then by the first student's name. */
    private static final Comparator<PairMatch> MOST_SIMILAR_FIRST = new Comparator<PairMatch>() {
        @Override
        public int compare(PairMatch left, PairMatch right) {
            int bySimilarity = Double.compare(right.similarity(), left.similarity());
            if (bySimilarity != 0) {
                return bySimilarity;
            }
            int byQuestion = left.question().compareTo(right.question());
            if (byQuestion != 0) {
                return byQuestion;
            }
            return left.a().username().compareTo(right.a().username());
        }
    };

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

    public SimilarityReport check(Path arranged, Collection<String> questions) throws IOException {
        List<Path> students = SourceLoader.studentFolders(arranged);
        Map<String, Integer> compared = new LinkedHashMap<>();
        Map<String, Integer> skipped = new LinkedHashMap<>();
        List<PairMatch> reported = new ArrayList<>();

        List<String> sortedQuestions = new ArrayList<>(questions);
        if (sortedQuestions.isEmpty()) {
            sortedQuestions.addAll(discoverQuestions(students));
        }
        Collections.sort(sortedQuestions);
        for (String question : sortedQuestions) {
            List<SourceDocument> answers = answers(students, question);
            compared.put(question, answers.size());
            skipped.put(question, students.size() - answers.size());
            reported.addAll(worthShowing(compareAll(answers)));
        }

        reported.sort(MOST_SIMILAR_FIRST);
        return new SimilarityReport(arranged, settings, compared, skipped, reported);
    }

    private static Set<String> discoverQuestions(List<Path> students) throws IOException {
        Set<String> questions = new HashSet<>();
        for (Path student : students) {
            questions.addAll(questionFolders(student));
        }
        return questions;
    }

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

    /**
     * Every student's answer with starter code removed. Answers where the student wrote fewer than
     * {@code minTokens} tokens of their own are left out, so an unattempted question is not compared.
     */
    private List<SourceDocument> answers(List<Path> students, String question) throws IOException {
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

    /** Tokens the student wrote themselves: every token that is not inside a run of starter code. */
    private int ownTokenCount(SourceDocument answer, Set<Long> starterCode) {
        int own = 0;
        for (SourceDocument.SourceFile file : answer.files()) {
            long[] kgrams = fingerprinter.kgramHashes(file.tokens());
            boolean[] fromStarter = new boolean[file.tokens().size()];
            for (int start = 0; start < kgrams.length; start++) {
                if (starterCode.contains(kgrams[start])) {
                    Arrays.fill(fromStarter, start, start + settings.kgram(), true);
                }
            }
            for (boolean starter : fromStarter) {
                if (!starter) {
                    own++;
                }
            }
        }
        return own;
    }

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

    private List<PairMatch> compareAll(List<SourceDocument> answers) {
        List<Set<Long>> hashes = new ArrayList<>();
        for (SourceDocument answer : answers) {
            hashes.add(answer.hashes());
        }
        List<PairMatch> pairs = new ArrayList<>();
        for (int i = 0; i < answers.size(); i++) {
            for (int j = i + 1; j < answers.size(); j++) {
                PairMatch pair = compare(answers.get(i), hashes.get(i), answers.get(j), hashes.get(j));
                if (pair != null) { pairs.add(pair); }
            }
        }
        return pairs;
    }

    /** The pair's similarity and matching blocks, or null when the answers share nothing. */
    private PairMatch compare(SourceDocument a, Set<Long> hashesA, SourceDocument b, Set<Long> hashesB) {
        Set<Long> shared = new HashSet<>(hashesA);
        shared.retainAll(hashesB);
        if (shared.isEmpty()) {
            return null;
        }
        double similarity = 100.0 * shared.size() / Math.min(hashesA.size(), hashesB.size());
        double jaccard = 100.0 * shared.size() / (hashesA.size() + hashesB.size() - shared.size());
        return new PairMatch(a, b, similarity, jaccard, matchFinder.find(a, b, shared));
    }

    /** Every flagged pair, plus the most similar few even when none is flagged. */
    private List<PairMatch> worthShowing(List<PairMatch> pairs) {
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

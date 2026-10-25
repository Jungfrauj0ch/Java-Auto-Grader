package grader;

import java.util.*;
import java.io.IOException;
import java.nio.file.*;
import filesystem.FileTree;

/** Finds one ZIP or already-extracted folder per student. */
final class SubmissionInputNormalizer {
    private SubmissionInputNormalizer() {
    }

    static List<Path> findSubmissions(Path source, Collection<String> questions) throws IOException {
        List<Path> paths = FileTree.walk(source);
        List<Path> extractedRoots = findExtractedRoots(paths, questions);
        List<Path> submissions = new ArrayList<>(extractedRoots);
        for (Path path : paths) {
            if (Files.isRegularFile(path) && PreparedInputs.isZip(path) && !isWithin(path, extractedRoots)) {
                submissions.add(path);
            }
        }
        submissions.sort(Comparator.naturalOrder());
        return List.copyOf(submissions);
    }

    private static List<Path> findExtractedRoots(List<Path> paths, Collection<String> questions) throws IOException {
        Set<String> expected = new HashSet<>();
        for (String question : questions) {
            expected.add(normalizedName(question));
        }
        List<Path> candidates = new ArrayList<>();
        for (Path path : paths) {
            if (Files.isDirectory(path)) {
                candidates.add(path);
            }
        }
        candidates.sort(new Comparator<Path>() {
            @Override
            public int compare(Path first, Path second) {
                int depth = Integer.compare(first.getNameCount(), second.getNameCount());
                if (depth != 0) {
                    return depth;
                }
                return first.toString().compareTo(second.toString());
            }
        });
        List<Path> roots = new ArrayList<>();
        for (Path directory : candidates) {
            if (!isWithin(directory, roots) && hasQuestionFolder(directory, expected)) {
                roots.add(directory);
            }
        }
        return List.copyOf(roots);
    }

    private static boolean isWithin(Path path, List<Path> roots) {
        for (Path root : roots) {
            if (path.startsWith(root)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasQuestionFolder(Path directory, Set<String> expected) throws IOException {
        for (Path child : FileTree.list(directory)) {
            if (Files.isDirectory(child) && expected.contains(normalizedName(child.getFileName().toString()))) {
                return true;
            }
        }
        return false;
    }

    private static String normalizedName(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}

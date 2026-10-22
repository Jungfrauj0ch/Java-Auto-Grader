package grader;

import java.util.*;
import java.io.IOException;
import java.nio.file.*;

/** Finds one ZIP or already-extracted folder per student. */
final class SubmissionInputNormalizer {
    private SubmissionInputNormalizer() {
    }

    static List<Path> findSubmissions(Path source, Collection<String> questions,
            boolean includeUnsupportedFiles)
            throws IOException {
        List<Path> extractedRoots = findExtractedRoots(source, questions);
        List<Path> submissions = new ArrayList<>(extractedRoots);

        try (var paths = Files.walk(source)) {
            List<Path> uploadedArchives = paths.filter(Files::isRegularFile)
                    .filter(path -> !path.getFileName().toString().startsWith("."))
                    // AI-assisted with Codex: preserve direct unsupported inputs for anomaly reporting;
                    // nested resources and outer-ZIP metadata are not separate submissions.
                    .filter(path -> PreparedInputs.isZip(path)
                            || (includeUnsupportedFiles && source.equals(path.getParent())))
                    .filter(path -> extractedRoots.stream().noneMatch(path::startsWith))
                    .sorted().toList();
            submissions.addAll(uploadedArchives);
        }
        return submissions.stream().sorted().toList();
    }

    private static List<Path> findExtractedRoots(Path source, Collection<String> questions) throws IOException {
        Set<String> expected = questions.stream().map(SubmissionInputNormalizer::normalizedName)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        List<Path> candidates;
        try (var paths = Files.walk(source)) {
            candidates = paths.filter(Files::isDirectory)
                    .sorted(Comparator.comparingInt(Path::getNameCount).thenComparing(Path::toString))
                    .toList();
        }

        List<Path> roots = new ArrayList<>();
        for (Path directory : candidates) {
            if (hasQuestionFolder(directory, expected)
                    && roots.stream().noneMatch(directory::startsWith)) {
                roots.add(directory);
            }
        }
        return List.copyOf(roots);
    }

    private static boolean hasQuestionFolder(Path directory, Set<String> expected) throws IOException {
        try (var children = Files.list(directory)) {
            return children.filter(Files::isDirectory)
                    .map(path -> normalizedName(path.getFileName().toString()))
                    .anyMatch(expected::contains);
        }
    }

    private static String normalizedName(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}

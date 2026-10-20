package pipeline;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Finds one input archive per student, packaging extracted submission folders when needed. */
final class SubmissionInputNormalizer {
    private SubmissionInputNormalizer() { }

    static List<Path> findSubmissions(Path source, Path scratch, Collection<String> questions,
            boolean includeUnsupportedFiles)
            throws IOException {
        List<Path> extractedRoots = findExtractedRoots(source, questions);
        Path normalized = Files.createDirectories(scratch.resolve("normalized-submissions"));
        List<Path> archives = new ArrayList<>();

        for (Path root : extractedRoots) {
            Path archive = normalized.resolve(root.getFileName() + ".zip");
            if (Files.exists(archive)) {
                throw new IOException("Duplicate extracted submission folder name: " + root.getFileName());
            }
            archiveDirectory(root, archive);
            archives.add(archive);
        }

        try (var paths = Files.walk(source)) {
            List<Path> uploadedArchives = paths.filter(Files::isRegularFile)
                    .filter(path -> !path.getFileName().toString().startsWith("."))
                    // AI-assisted with Codex: preserve direct unsupported inputs for anomaly reporting;
                    // nested resources and outer-ZIP metadata are not separate submissions.
                    .filter(path -> PreparedInputs.isZip(path)
                            || (includeUnsupportedFiles && source.equals(path.getParent())))
                    .filter(path -> extractedRoots.stream().noneMatch(path::startsWith))
                    .sorted().toList();
            archives.addAll(uploadedArchives);
        }
        return archives.stream().sorted().toList();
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

    private static void archiveDirectory(Path root, Path archive) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive));
             var paths = Files.walk(root)) {
            for (Path file : paths.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .sorted().toList()) {
                String entryName = root.relativize(file).toString().replace('\\', '/');
                zip.putNextEntry(new ZipEntry(entryName));
                Files.copy(file, zip);
                zip.closeEntry();
            }
        }
    }

    private static String normalizedName(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}

package arrange;

import model.AnomalyType;
import model.Submission;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class FolderArranger {

    private final Map<String, List<String>> expectedFiles;
    private final String placeholderFolder;

    public FolderArranger(Map<String, List<String>> expectedFiles, String placeholderFolder) {
        Map<String, List<String>> filesCopy = new LinkedHashMap<>();
        expectedFiles.forEach((question, files) -> filesCopy.put(question, List.copyOf(files)));
        this.expectedFiles = Collections.unmodifiableMap(filesCopy);
        this.placeholderFolder = placeholderFolder;
    }

    public void arrange(Path extractedDir, Path arrangedDir, Submission submission) throws IOException {
        Files.createDirectories(arrangedDir);
        Optional<Path> root = findQuestionRoot(extractedDir, submission.getUsername());
        if (root.isEmpty()) {
            submission.addAnomaly(AnomalyType.NO_QUESTION_FOLDERS, "", false);
        } else {
            reportRootProblems(extractedDir, root.get(), submission);
            copyQuestionFolders(root.get(), arrangedDir, submission);
        }
        recoverMisplacedFiles(extractedDir, arrangedDir, submission);
    }

    private Optional<Path> findQuestionRoot(Path extractedDir, String username) throws IOException {
        try (Stream<Path> walk = Files.walk(extractedDir)) {
            return walk.filter(Files::isDirectory)
                    .filter(this::containsQuestionFolder)
                    .min(Comparator.comparingInt(Path::getNameCount)
                            .thenComparing(p -> p.getFileName().toString().equals(username) ? 0 : 1));
        }
    }

    private boolean containsQuestionFolder(Path dir) {
        return expectedFiles.keySet().stream().anyMatch(q -> findChildIgnoreCase(dir, q).isPresent());
    }

    private void reportRootProblems(Path extractedDir, Path root, Submission submission) {
        Path relative = extractedDir.relativize(root);
        int depth = relative.toString().isEmpty() ? 0 : relative.getNameCount();
        if (depth == 0) {
            submission.addAnomaly(AnomalyType.MISSING_USERNAME_FOLDER, "", true);
            return;
        }
        String rootName = root.getFileName().toString();
        if (rootName.equals(placeholderFolder)) {
            submission.addAnomaly(AnomalyType.PLACEHOLDER_FOLDER_NAME, rootName, true);
        } else if (!rootName.equals(submission.getUsername())) {
            submission.addAnomaly(AnomalyType.WRONG_FOLDER_NAME, "found '" + rootName + "'", true);
        }
        if (depth > 1) {
            submission.addAnomaly(AnomalyType.EXTRA_NESTING, slashes(relative), true);
        }
    }

    private void copyQuestionFolders(Path root, Path arrangedDir, Submission submission) throws IOException {
        for (String question : expectedFiles.keySet()) {
            Optional<Path> folder = findChildIgnoreCase(root, question);
            if (folder.isEmpty()) {
                continue;
            }
            String actualName = folder.get().getFileName().toString();
            if (!actualName.equals(question)) {
                submission.addAnomaly(AnomalyType.WRONG_QUESTION_FOLDER_CASE,
                        "'" + actualName + "' renamed to '" + question + "'", true);
            }
            copyRecursively(folder.get(), arrangedDir.resolve(question));
        }
    }

    private void recoverMisplacedFiles(Path extractedDir, Path arrangedDir, Submission submission)
            throws IOException {
        for (Map.Entry<String, List<String>> entry : expectedFiles.entrySet()) {
            for (String fileName : entry.getValue()) {
                Path expected = arrangedDir.resolve(entry.getKey()).resolve(fileName);
                if (Files.exists(expected)) {
                    continue;
                }
                Optional<Path> found = findFileAnywhere(extractedDir, fileName);
                if (found.isPresent()) {
                    Files.createDirectories(expected.getParent());
                    Files.copy(found.get(), expected, StandardCopyOption.REPLACE_EXISTING);
                    submission.addAnomaly(AnomalyType.MISPLACED_FILE,
                            slashes(extractedDir.relativize(found.get())) + " -> " + entry.getKey() + "/" + fileName,
                            true);
                }
            }
        }
    }

    private static Optional<Path> findFileAnywhere(Path dir, String fileName) throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().equals(fileName))
                    .min(Comparator.comparingInt(Path::getNameCount));
        }
    }

    private static void copyRecursively(Path source, Path target) throws IOException {
        try (Stream<Path> paths = Files.walk(source)) {
            for (Path path : paths.collect(Collectors.toList())) {
                Path destination = target.resolve(source.relativize(path));
                if (Files.isDirectory(path)) {
                    Files.createDirectories(destination);
                } else {
                    Files.createDirectories(destination.getParent());
                    Files.copy(path, destination, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static String slashes(Path path) {
        return path.toString().replace('\\', '/');
    }

    private static Optional<Path> findChildIgnoreCase(Path dir, String name) {
        try (Stream<Path> children = Files.list(dir)) {
            return children.filter(Files::isDirectory)
                    .filter(p -> p.getFileName().toString().equalsIgnoreCase(name))
                    .findFirst();
        } catch (IOException e) {
            return Optional.empty();
        }
    }
}

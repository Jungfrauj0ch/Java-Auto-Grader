
package validation;

import filesystem.FileTree;

import java.util.*;
import model.*;

import java.io.IOException;
import java.nio.file.*;

public class FolderArranger {

    private final Map<String, List<String>> expectedFiles;
    private final String placeholderFolder;

    public FolderArranger(
            Map<String, List<String>> expectedFiles,
            String placeholderFolder) {

        this.expectedFiles = ExpectedFilesSnapshot.copyOf(expectedFiles);
        this.placeholderFolder = placeholderFolder;
    }

    public void arrange(
            Path extractedDir,
            Path arrangedDir,
            Submission submission) throws IOException {

        Files.createDirectories(arrangedDir);

        Optional<Path> root = findQuestionRoot(extractedDir, submission.getUsername());

        if (!root.isPresent()) {
            submission.addAnomaly(
                    AnomalyType.NO_QUESTION_FOLDERS, "", false);
        } else {
            reportRootProblems(extractedDir, root.get(), submission);
            copyQuestionFolders(root.get(), arrangedDir, submission);
        }

        recoverMisplacedFiles(extractedDir, arrangedDir, submission);
    }

    private Optional<Path> findQuestionRoot(
            Path extractedDir, String username) throws IOException {

        List<Path> directories = new ArrayList<>();
        var paths = FileTree.walk(extractedDir);
        for (Path path : paths) {
            if (Files.isDirectory(path)) {
                directories.add(path);
            }
        }

        Comparator<Path> priority = new Comparator<Path>() {
            @Override
            public int compare(Path first, Path second) {
                int depth = Integer.compare(first.getNameCount(), second.getNameCount());
                if (depth != 0) {
                    return depth;
                }
                boolean firstMatches = first.getFileName().toString().equals(username);
                boolean secondMatches = second.getFileName().toString().equals(username);
                return Boolean.compare(secondMatches, firstMatches);
            }
        };

        Path bestRoot = null;

        for (Path directory : directories) {
            if (containsQuestionFolder(directory)
                    && (bestRoot == null
                            || priority.compare(directory, bestRoot) < 0)) {
                bestRoot = directory;
            }
        }

        return Optional.ofNullable(bestRoot);
    }

    private boolean containsQuestionFolder(Path directory)
            throws IOException {

        for (String question : expectedFiles.keySet()) {
            if (findChildIgnoreCase(directory, question).isPresent()) {
                return true;
            }
        }

        return false;
    }

    private void reportRootProblems(
            Path extractedDir, Path root, Submission submission) {

        Path relative = extractedDir.relativize(root);
        int depth = relative.toString().isEmpty()
                ? 0
                : relative.getNameCount();

        if (depth == 0) {
            submission.addAnomaly(
                    AnomalyType.MISSING_USERNAME_FOLDER, "", true);
            return;
        }

        String folderName = root.getFileName().toString();

        if (folderName.equals(placeholderFolder)) {
            submission.addAnomaly(
                    AnomalyType.PLACEHOLDER_FOLDER_NAME, folderName, true);
        } else if (!folderName.equals(submission.getUsername())) {
            submission.addAnomaly(
                    AnomalyType.WRONG_FOLDER_NAME,
                    "found '" + folderName + "'", true);
        }

        if (depth > 1) {
            submission.addAnomaly(
                    AnomalyType.EXTRA_NESTING, slashes(relative), true);
        }
    }

    private void copyQuestionFolders(
            Path root, Path arrangedDir, Submission submission)
            throws IOException {

        for (String question : expectedFiles.keySet()) {
            Optional<Path> folder = findChildIgnoreCase(root, question);

            if (!folder.isPresent()) {
                continue;
            }

            String actualName = folder.get().getFileName().toString();

            if (!actualName.equals(question)) {
                submission.addAnomaly(
                        AnomalyType.WRONG_QUESTION_FOLDER_CASE,
                        "'" + actualName + "' renamed to '" + question + "'",
                        true);
            }

            copyRecursively(folder.get(), arrangedDir.resolve(question));
        }
    }

    private void recoverMisplacedFiles(
            Path extractedDir, Path arrangedDir, Submission submission)
            throws IOException {

        for (Map.Entry<String, List<String>> entry : expectedFiles.entrySet()) {

            String question = entry.getKey();

            for (String fileName : entry.getValue()) {
                Path expected = arrangedDir.resolve(question).resolve(fileName);

                if (Files.exists(expected)) {
                    continue;
                }

                Optional<Path> found = findFileAnywhere(extractedDir, fileName);

                if (found.isPresent()) {
                    Files.createDirectories(expected.getParent());

                    Files.copy(found.get(), expected,
                            StandardCopyOption.REPLACE_EXISTING);

                    submission.addAnomaly(
                            AnomalyType.MISPLACED_FILE,
                            slashes(extractedDir.relativize(found.get()))
                                    + " -> " + question + "/" + fileName,
                            true);
                }
            }
        }
    }

    private static Optional<Path> findFileAnywhere(
            Path directory, String fileName) throws IOException {

        var paths = FileTree.walk(directory);
        Path closest = null;
        for (Path path : paths) {
            if (Files.isRegularFile(path) && path.getFileName().toString().equals(fileName)
                    && (closest == null || path.getNameCount() < closest.getNameCount())) {
                closest = path;
            }
        }
        return Optional.ofNullable(closest);
    }

    private static void copyRecursively(
            Path source, Path target) throws IOException {

        var paths = FileTree.walk(source);
        for (Path path : paths) {
            Path destination = target.resolve(source.relativize(path));

            if (Files.isDirectory(path)) {
                Files.createDirectories(destination);
            } else {
                Files.createDirectories(destination.getParent());
                Files.copy(path, destination,
                        StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static String slashes(Path path) {
        return path.toString().replace('\\', '/');
    }

    private static Optional<Path> findChildIgnoreCase(
            Path directory, String name) throws IOException {

        var children = FileTree.list(directory);
        for (Path child : children) {
            if (Files.isDirectory(child) && child.getFileName().toString().equalsIgnoreCase(name)) {
                return Optional.of(child);
            }
        }
        return Optional.empty();
    }
}

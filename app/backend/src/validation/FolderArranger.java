
package validation;

import filesystem.FileTree;
import model.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Prepares the question folders and reports missing folders or required files. */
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

        Path root = findQuestionRoot(
                extractedDir, submission.getUsername());

        if (root == null) {
            submission.addAnomaly(
                    AnomalyType.NO_QUESTION_FOLDERS, "", false);
        } else {
            reportRootProblems(extractedDir, root, submission);
            copyQuestionFolders(root, arrangedDir, submission);
        }

        resolveMisplacedFiles(extractedDir, arrangedDir, submission);

        // Check the final structure after recovering any misplaced files.
        for (Map.Entry<String, List<String>> entry : expectedFiles.entrySet()) {
            Path questionDirectory = arrangedDir.resolve(entry.getKey());
            if (!Files.isDirectory(questionDirectory)) {
                submission.addAnomaly(AnomalyType.MISSING_QUESTION_FOLDER, entry.getKey(), false);
                continue;
            }
            try {
                if (FileTree.list(questionDirectory).isEmpty()) {
                    submission.addAnomaly(AnomalyType.EMPTY_QUESTION_FOLDER, entry.getKey(), false);
                    continue;
                }
            } catch (IOException e) {
                submission.addAnomaly(AnomalyType.PROCESSING_ERROR, e.toString(), false);
                continue;
            }
            for (String fileName : entry.getValue()) {
                if (!Files.isRegularFile(questionDirectory.resolve(fileName))) {
                    submission.addAnomaly(AnomalyType.MISSING_FILE, entry.getKey() + "/" + fileName, false);
                }
            }
        }
    }

    // Find the best directory containing question folders.
    private Path findQuestionRoot(
            Path extractedDir,
            String username) throws IOException {

        Path bestRoot = null;

        for (Path directory : FileTree.walk(extractedDir)) {

            if (!Files.isDirectory(directory)
                    || !containsQuestionFolder(directory)) {
                continue;
            }

            if (bestRoot == null
                    || isBetterRoot(directory, bestRoot, username)) {
                bestRoot = directory;
            }
        }

        return bestRoot;
    }

    // Prefer shallower directories, then matching usernames.
    private boolean isBetterRoot(
            Path candidate,
            Path current,
            String username) {

        int candidateDepth = candidate.getNameCount();
        int currentDepth = current.getNameCount();

        if (candidateDepth != currentDepth) {
            return candidateDepth < currentDepth;
        }

        boolean candidateMatches = candidate.getFileName().toString().equals(username);

        boolean currentMatches = current.getFileName().toString().equals(username);

        return candidateMatches && !currentMatches;
    }

    private boolean containsQuestionFolder(Path directory)
            throws IOException {

        for (String question : expectedFiles.keySet()) {
            if (findChildIgnoreCase(directory, question) != null) {
                return true;
            }
        }

        return false;
    }

    // Report structural problems with the submission.
    private void reportRootProblems(
            Path extractedDir,
            Path root,
            Submission submission) {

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
                    AnomalyType.PLACEHOLDER_FOLDER_NAME,
                    folderName, true);

        } else if (!folderName.equals(submission.getUsername())) {
            submission.addAnomaly(
                    AnomalyType.WRONG_FOLDER_NAME,
                    "found '" + folderName + "'", true);
        }

        if (depth > 1) {
            submission.addAnomaly(
                    AnomalyType.EXTRA_NESTING,
                    slashes(relative), true);
        }
    }

    // Copy existing question folders into the arranged directory.
    private void copyQuestionFolders(
            Path root,
            Path arrangedDir,
            Submission submission) throws IOException {

        for (String question : expectedFiles.keySet()) {

            Path source = findChildIgnoreCase(root, question);

            if (source == null) {
                continue;
            }

            String actualName = source.getFileName().toString();

            if (!actualName.equals(question)) {
                submission.addAnomaly(
                        AnomalyType.WRONG_QUESTION_FOLDER_CASE,
                        "'" + actualName + "' renamed to '" + question + "'",
                        true);
            }

            Path destination = arrangedDir.resolve(question);
            copyRecursively(source, destination);
        }
    }

    // Recover required files found in the wrong locations.
    private void resolveMisplacedFiles(
            Path extractedDir,
            Path arrangedDir,
            Submission submission) throws IOException {

        Map<String, Path> availableFiles = indexFiles(extractedDir);

        for (Map.Entry<String, List<String>> entry : expectedFiles.entrySet()) {

            String question = entry.getKey();

            for (String fileName : entry.getValue()) {

                Path destination = arrangedDir
                        .resolve(question)
                        .resolve(fileName);

                if (Files.exists(destination)) {
                    continue;
                }

                Path source = availableFiles.get(fileName);

                if (source == null) {
                    continue;
                }

                Files.createDirectories(destination.getParent());

                Files.copy(source, destination,
                        StandardCopyOption.REPLACE_EXISTING);

                String details = slashes(
                        extractedDir.relativize(source))
                        + " -> " + question + "/" + fileName;

                submission.addAnomaly(
                        AnomalyType.MISPLACED_FILE, details, true);
            }
        }
    }

    // Index all files once for faster searching.
    private Map<String, Path> indexFiles(Path directory)
            throws IOException {

        Map<String, Path> files = new HashMap<>();

        for (Path path : FileTree.walk(directory)) {

            if (!Files.isRegularFile(path)) {
                continue;
            }

            String fileName = path.getFileName().toString();
            Path existing = files.get(fileName);

            if (existing == null
                    || path.getNameCount() < existing.getNameCount()) {
                files.put(fileName, path);
            }
        }

        return files;
    }

    // Copy a directory and all its contents.
    private void copyRecursively(
            Path source,
            Path target) throws IOException {

        for (Path path : FileTree.walk(source)) {

            Path destination = target.resolve(
                    source.relativize(path));

            if (Files.isDirectory(path)) {
                Files.createDirectories(destination);
                continue;
            }

            Files.createDirectories(destination.getParent());

            Files.copy(path, destination,
                    StandardCopyOption.REPLACE_EXISTING);
        }
    }

    // Find a child directory ignoring uppercase/lowercase differences.
    private Path findChildIgnoreCase(
            Path directory,
            String name) throws IOException {

        for (Path child : FileTree.list(directory)) {

            if (Files.isDirectory(child)
                    && child.getFileName().toString()
                            .equalsIgnoreCase(name)) {
                return child;
            }
        }

        return null;
    }

    // Convert Windows separators into forward slashes.
    private String slashes(Path path) {
        return path.toString().replace('\\', '/');
    }
}

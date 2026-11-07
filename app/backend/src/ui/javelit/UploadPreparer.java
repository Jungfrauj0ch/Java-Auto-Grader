package ui.javelit;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import compile.TesterFiles;
import filesystem.FileTree;

/** Inspects uploaded archives and writes the inputs for one grading attempt. */
public final class UploadPreparer {
    private static final int MAX_ARCHIVE_DEPTH = 8;
    private static final String ARCHIVE_METADATA_FOLDER = "__MACOSX/";

    private UploadPreparer() {
    }

    /** Upload bytes are read only; callers retain ownership of the original content. */
    public record Upload(String filename, byte[] content) {
    }

    public record PreparedUploads(Path workspace, Path submissions, Path testers) {
    }

    public static PreparedUploads prepare(List<Upload> submissions, List<Upload> testers, Path runsDirectory)
            throws IOException {
        if (submissions.isEmpty() || testers.isEmpty()) {
            throw new IOException("Choose both submission files and tester files before grading.");
        }
        if (!containsTesterSource(testers)) {
            throw new IOException(
                    "No tester source files were found. Choose a ZIP or folder containing your tester Java files.");
        }
        Path workspace = Files.createTempDirectory(Files.createDirectories(runsDirectory), "run-");
        Path submissionDirectory = Files.createDirectories(workspace.resolve("submissions"));
        Path testerDirectory = Files.createDirectories(workspace.resolve("testers"));
        saveFiles(submissions, submissionDirectory);
        saveFiles(testers, testerDirectory);

        Path submissionInput = isSingleArchive(submissions)
                && containsSubmissionZips(uploadedPath(submissionDirectory, submissions.get(0)))
                ? uploadedPath(submissionDirectory, submissions.get(0)) : submissionDirectory;
        // Passing a tester ZIP itself preserves its question folders during backend extraction.
        Path testerInput = isSingleArchive(testers) ? uploadedPath(testerDirectory, testers.get(0)) : testerDirectory;
        return new PreparedUploads(workspace, submissionInput, testerInput);
    }

    public static boolean containsTesterSource(List<Upload> testers) {
        for (Upload tester : testers) {
            if (tester.filename() == null) {
                continue;
            }
            if (tester.filename().endsWith(".java")
                    && TesterFiles.isTester(tester.filename(), new String(tester.content(), StandardCharsets.UTF_8))) {
                return true;
            }
            if (tester.filename().toLowerCase(Locale.ROOT).endsWith(".zip") && containsTesterArchive(tester.content())) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsTesterArchive(byte[] content) {
        try {
            Path archive = Files.createTempFile("autograder-testers-", ".zip");
            try {
                Files.write(archive, content);
                return containsTesterSource(archive, 0);
            } finally {
                Files.deleteIfExists(archive);
            }
        } catch (IOException unreadableArchive) {
            return false;
        }
    }

    private static boolean containsTesterSource(Path archive, int depth) {
        if (depth >= MAX_ARCHIVE_DEPTH) {
            return false;
        }
        try (FileSystem zip = FileSystems.newFileSystem(archive)) {
            for (Path file : FileTree.walk(zip.getPath("/"))) {
                if (!Files.isRegularFile(file) || file.toString().startsWith("/" + ARCHIVE_METADATA_FOLDER)) {
                    continue;
                }
                String name = file.getFileName().toString();
                if (name.endsWith(".java") && TesterFiles.isTester(name, Files.readString(file))) {
                    return true;
                }
                if (name.toLowerCase(Locale.ROOT).endsWith(".zip") && containsTesterSource(file, depth + 1)) {
                    return true;
                }
            }
        } catch (IOException unreadableArchive) {
            return false;
        }
        return false;
    }

    private static boolean isSingleArchive(List<Upload> files) {
        return files.size() == 1 && files.get(0).filename() != null
                && files.get(0).filename().toLowerCase(Locale.ROOT).endsWith(".zip");
    }

    private static boolean containsSubmissionZips(Path archive) {
        boolean hasZips = false;
        try (FileSystem zip = FileSystems.newFileSystem(archive)) {
            for (Path file : FileTree.walk(zip.getPath("/"))) {
                if (!Files.isRegularFile(file) || file.toString().startsWith("/" + ARCHIVE_METADATA_FOLDER)) {
                    continue;
                }
                String name = file.getFileName().toString();
                if (name.endsWith(".java")) {
                    return false;
                }
                if (name.toLowerCase(Locale.ROOT).endsWith(".zip")) {
                    hasZips = true;
                }
            }
        } catch (IOException unreadableArchive) {
            return false;
        }
        return hasZips;
    }

    private static Path uploadedPath(Path directory, Upload upload) {
        return directory.resolve(upload.filename().replace('\\', '/')).normalize();
    }

    private static void saveFiles(List<Upload> uploads, Path directory) throws IOException {
        Path target = directory.toAbsolutePath().normalize();
        for (Upload upload : uploads) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("File preparation was cancelled.");
            }
            String name = upload.filename();
            if (name == null || name.isBlank()) {
                throw new IOException("An uploaded file has no filename.");
            }
            Path output = uploadedPath(target, upload);
            if (!output.startsWith(target) || output.equals(target)) {
                throw new IOException("Invalid upload path: " + name);
            }
            if (Files.exists(output)) {
                throw new IOException("Duplicate upload: " + name);
            }
            Files.createDirectories(output.getParent());
            Files.write(output, upload.content());
        }
    }
}

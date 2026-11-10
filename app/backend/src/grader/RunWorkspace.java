package grader;

import java.util.*;
import java.io.IOException;
import java.nio.file.*;

import config.AppConfig;
import filesystem.FileTree;
import report.ArrangementReport;
final class RunWorkspace implements AutoCloseable {
    final AppConfig config;
    final List<Path> submissions;
    final Path work;
    final Path arranged;
    private boolean retained;

    private RunWorkspace(AppConfig config, List<Path> submissions, Path work, Path arranged) {
        this.config = config;
        this.submissions = List.copyOf(submissions);
        this.work = work;
        this.arranged = arranged;
    }

    static void validateIdentities(List<Path> submissions) throws IOException {
        Map<String, Path> identities = new HashMap<>();
        Map<String, Path> folderNames = new HashMap<>();
        for (Path submission : submissions) {
            String name = submission.getFileName().toString();
            if (Files.isRegularFile(submission) && PreparedInputs.isZip(submission)) {
                name = name.replaceFirst("(?i)\\.zip$", "");
            }
            String folder = name.toLowerCase(Locale.ROOT).replaceFirst("[. ]+$", "");
            Path previous = folderNames.putIfAbsent(folder, submission);
            String identity = name.trim().toLowerCase(Locale.ROOT).replaceFirst("^\\d{4}-\\d{4}-", "");
            Path sameStudent = identities.putIfAbsent(identity, submission);
            if (previous != null || sameStudent != null) {
                throw new IOException("Ambiguous submissions for the same identity or folder: "
                        + (previous != null ? previous : sameStudent) + " and " + submission);
            }
        }
    }

    static RunWorkspace create(AppConfig original, List<Path> inputs, PipelineListener listener) throws IOException {
        Path workRoot = PreparedInputs.resolveRealPath(original.workDir());
        Path arrangedRoot = PreparedInputs.resolveRealPath(original.arrangedDir());
        Files.createDirectories(workRoot);
        Files.createDirectories(arrangedRoot);
        Path work = Files.createTempDirectory(workRoot, "run-");
        Path arranged = arrangedRoot.resolve(work.getFileName());
        boolean arrangedCreated = false;
        try {
            Files.createDirectory(arranged);
            arrangedCreated = true;
            Path submissions = Files.createDirectory(work.resolve("submissions"));
            List<Path> copies = new ArrayList<>();
            for (Path input : inputs) {
                listener.checkCancelled();
                Path destination = submissions.resolve(input.getFileName());
                if (Files.isDirectory(input)) {
                    copyDirectory(input, destination, listener);
                } else {
                    Files.copy(input, destination);
                }
                copies.add(destination);
            }
            AppConfig config = original.with("work.dir", work.resolve("extracted").toString())
                    .with("arranged.dir", arranged.toString())
                    .with("report.file", work.resolve(ArrangementReport.FILE_NAME).toString());
            return new RunWorkspace(config, copies, work, arranged);
        } catch (IOException | RuntimeException | Error failure) {
            try { FileTree.deleteRecursively(work); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            if (arrangedCreated) {
                try { FileTree.deleteRecursively(arranged); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            }
            throw failure;
        }
    }

    private static void copyDirectory(Path source, Path destination, PipelineListener listener) throws IOException {
        try (var paths = Files.walk(source)) {
            for (Path path : paths.sorted().toList()) {
                listener.checkCancelled();
                Path target = destination.resolve(source.relativize(path));
                if (Files.isDirectory(path)) {
                    Files.createDirectories(target);
                } else if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    Files.createDirectories(target.getParent());
                    Files.copy(path, target);
                }
            }
        }
    }

    /** Successful arranged sources and diagnostics remain available for inspection. */
    void retain() { retained = true; }

    @Override public void close() throws IOException {
        if (retained) { return; }
        IOException failure = null;
        try { FileTree.deleteRecursively(work); } catch (IOException e) { failure = e; }
        try { FileTree.deleteRecursively(arranged); } catch (IOException e) {
            if (failure == null) { failure = e; } else { failure.addSuppressed(e); }
        }
        if (failure != null) { throw failure; }
    }
}

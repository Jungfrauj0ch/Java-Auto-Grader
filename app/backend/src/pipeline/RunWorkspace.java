package pipeline;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import config.AppConfig;
import filesystem.FileTree;

/** AI-assisted with Codex: each batch owns fresh directories; cleanup never targets a shared root. */
final class RunWorkspace implements AutoCloseable {
    final AppConfig config;
    final List<Path> archives;
    final Path work;
    final Path arranged;
    private boolean retained;

    private RunWorkspace(AppConfig config, List<Path> archives, Path work, Path arranged) {
        this.config = config;
        this.archives = List.copyOf(archives);
        this.work = work;
        this.arranged = arranged;
    }

    static void validateIdentities(List<Path> archives) throws IOException {
        Map<String, Path> identities = new HashMap<>();
        Map<String, Path> folderNames = new HashMap<>();
        for (Path archive : archives) {
            String name = archive.getFileName().toString().replaceFirst("(?i)\\.zip$", "");
            String folder = name.toLowerCase(Locale.ROOT).replaceFirst("[. ]+$", "");
            Path previous = folderNames.putIfAbsent(folder, archive);
            String identity = name.trim().toLowerCase(Locale.ROOT).replaceFirst("^\\d{4}-\\d{4}-", "");
            Path sameStudent = identities.putIfAbsent(identity, archive);
            if (previous != null || sameStudent != null) {
                throw new IOException("Ambiguous submissions for the same identity or folder: "
                        + (previous != null ? previous : sameStudent) + " and " + archive);
            }
        }
    }

    static RunWorkspace create(AppConfig original, List<Path> inputs, PipelineListener listener) throws IOException {
        validateIdentities(inputs);
        Path workRoot = PreparedInputs.canonical(original.workDir());
        Path arrangedRoot = PreparedInputs.canonical(original.arrangedDir());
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
                PreparedInputs.checkCancelled(listener);
                copies.add(Files.copy(input, submissions.resolve(input.getFileName())));
            }
            AppConfig config = original.with("work.dir", work.resolve("extracted").toString())
                    .with("arranged.dir", arranged.toString())
                    .with("report.file", work.resolve("arrangement-report.csv").toString());
            return new RunWorkspace(config, copies, work, arranged);
        } catch (IOException | RuntimeException | Error failure) {
            try { FileTree.deleteRecursively(work); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            if (arrangedCreated) {
                try { FileTree.deleteRecursively(arranged); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            }
            throw failure;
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

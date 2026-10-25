package grader;

import java.util.*;
import java.io.IOException;
import java.nio.file.*;

import config.AppConfig;
import filesystem.FileTree;

/** Owns the extraction and arrangement folders for one grading run. */
final class RunWorkspace implements AutoCloseable {
    final AppConfig config;
    final Path work;
    private final Path arranged;
    private boolean retained;

    private RunWorkspace(AppConfig config, Path work, Path arranged) {
        this.config = config;
        this.work = work;
        this.arranged = arranged;
    }

    static RunWorkspace create(AppConfig original) throws IOException {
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
            AppConfig config = original.with(Map.of(
                    "work.dir", work.resolve("extracted").toString(),
                    "arranged.dir", arranged.toString(),
                    "report.file", work.resolve("arrangement-report.csv").toString()));
            return new RunWorkspace(config, work, arranged);
        } catch (IOException | RuntimeException | Error failure) {
            try {
                FileTree.deleteRecursively(work);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            if (arrangedCreated) {
                try {
                    FileTree.deleteRecursively(arranged);
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw failure;
        }
    }

    /** Keeps the workspace until its owner has finished reading results or stopping workers. */
    void retain() {
        retained = true;
    }

    @Override
    public void close() throws IOException {
        if (retained) {
            return;
        }
        IOException failure = null;
        try {
            FileTree.deleteRecursively(work);
        } catch (IOException problem) {
            failure = problem;
        }
        try {
            FileTree.deleteRecursively(arranged);
        } catch (IOException problem) {
            if (failure == null) {
                failure = problem;
            } else {
                failure.addSuppressed(problem);
            }
        }
        if (failure != null) {
            throw failure;
        }
    }
}

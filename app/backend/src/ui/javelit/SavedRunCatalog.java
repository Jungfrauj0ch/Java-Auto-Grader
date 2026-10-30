package ui.javelit;

import config.AppConfig;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Discovers completed grading runs and AI reports without depending on UI state. */
public final class SavedRunCatalog {
    private SavedRunCatalog() {
    }

    /** Returns completed runs with the current run first and duplicates removed. */
    public static List<String> savedRuns(Path root, Path configuration, String latest) throws IOException {
        AppConfig settings = AppConfig.load(configuration);
        Path configured = root.resolve(settings.optional("results.dir", "output/results")).normalize();
        LinkedHashSet<String> runs = new LinkedHashSet<>();
        if (!latest.isBlank() && isRun(Path.of(latest))) {
            runs.add(Path.of(latest).toAbsolutePath().normalize().toString());
        }
        addRuns(configured, runs);
        Path uiRuns = root.resolve(settings.optional("ui.runs.dir", "output/ui-runs")).normalize();
        if (Files.isDirectory(uiRuns)) {
            try (var paths = Files.list(uiRuns)) {
                for (Path uiRun : paths.filter(Files::isDirectory).sorted(Comparator.reverseOrder()).toList()) {
                    addRuns(uiRun.resolve("results"), runs);
                }
            }
        }
        return List.copyOf(runs);
    }

    private static void addRuns(Path results, LinkedHashSet<String> runs) throws IOException {
        if (Files.isDirectory(results)) {
            try (var paths = Files.list(results)) {
                paths.filter(SavedRunCatalog::isRun).sorted(Comparator.reverseOrder())
                        .forEach(path -> runs.add(path.toAbsolutePath().normalize().toString()));
            }
        }
    }

    /** Recognises published grading runs and excludes staging directories. */
    public static boolean isRun(Path path) {
        if (path.getFileName() == null || path.getFileName().toString().startsWith(".")
                || !Files.isRegularFile(path.resolve("run.properties"))
                || !Files.isRegularFile(path.resolve("scores.csv"))) {
            return false;
        }
        Properties metadata = new Properties();
        try (var reader = Files.newBufferedReader(path.resolve("run.properties"), java.nio.charset.StandardCharsets.UTF_8)) {
            metadata.load(reader);
            String version = metadata.getProperty("storage.version", "");
            if (version.isEmpty() || Set.of("2", "3").contains(version)) {
                return Files.isRegularFile(path.resolve("parts.csv"));
            }
            boolean embeddedTests = Set.of("6", "7").contains(version);
            return Set.of("4", "5", "6", "7").contains(version)
                    && "complete".equals(metadata.getProperty("storage.state"))
                    && Integer.parseInt(metadata.getProperty("parts.count", "-1")) >= 0
                    && (!embeddedTests || Integer.parseInt(metadata.getProperty("tests.count", "-1")) >= 0);
        } catch (IOException | IllegalArgumentException e) {
            return false;
        }
    }

    /** Lists complete AI reports for one run, newest first, without following symlinks. */
    public static List<String> savedAiReports(Path run) throws IOException {
        Path base = run.toAbsolutePath().normalize().getParent()
                .resolve(".ai-reviews").resolve(run.getFileName());
        if (!Files.isDirectory(base) || Files.isSymbolicLink(base) || Files.isSymbolicLink(base.getParent())) {
            return List.of();
        }
        try (var paths = Files.list(base)) {
            return paths.filter(path -> Files.isDirectory(path) && !Files.isSymbolicLink(path))
                    .filter(path -> !path.getFileName().toString().startsWith("."))
                    .map(path -> path.resolve("report.txt"))
                    .filter(path -> Files.isRegularFile(path) && !Files.isSymbolicLink(path))
                    .sorted(Comparator.reverseOrder()).map(Path::toString).toList();
        }
    }

    /** Finds the unique scores report created by one grading attempt. */
    public static Path findScores(Path results) throws IOException {
        if (!Files.isDirectory(results)) {
            throw new IOException("Results directory was not created.");
        }
        try (var paths = Files.walk(results)) {
            List<Path> files = paths
                    .filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().equals("scores.csv"))
                    .toList();

            if (files.size() != 1) {
                throw new IOException("Expected exactly one completed scores.csv file; found " + files.size() + ".");
            }

            return files.get(0);
        }
    }
}

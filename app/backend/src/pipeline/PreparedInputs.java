package pipeline;

import compile.FileChecker;
import config.AppConfig;
import grading.MarkingScheme;
import grading.Roster;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.zip.ZipFile;
import loader.ZipExtractor;

/** AI-assisted with Codex: validate a batch before arranging or replacing existing output. */
final class PreparedInputs implements AutoCloseable {
    final List<Path> archives;
    final MarkingScheme scheme;
    final Roster roster;
    private final Path scratch;

    private PreparedInputs(List<Path> archives, MarkingScheme scheme, Roster roster, Path scratch) {
        this.archives = List.copyOf(archives);
        this.scheme = scheme;
        this.roster = roster;
        this.scratch = scratch;
    }

    static PreparedInputs prepare(AppConfig config, GraderSettings settings, Path testersOverride,
            PipelineListener listener) throws IOException {
        checkCancelled(listener);
        validateConfiguration(config);
        Path source = canonical(config.submissionsDir());
        if (!Files.isDirectory(source) && !(Files.isRegularFile(source) && isZip(source))) {
            throw new IOException("Submissions must be a folder or an outer ZIP containing student ZIPs: " + source);
        }
        Path testers = testersOverride != null ? canonical(testersOverride)
                : FileChecker.findFolder(config.testerSearchDir(), config.testerFolderName());
        if (testers == null || (!Files.isDirectory(testers) && !(Files.isRegularFile(testers) && isZip(testers)))) {
            throw new IOException("Tester folder or ZIP not found: " + (testersOverride != null ? testersOverride
                    : config.testerSearchDir().resolve(config.testerFolderName())));
        }
        testers = canonical(testers);
        validateOutputs(config, settings, source, testers);
        Path scratch = Files.createTempDirectory("autograder-inputs-");
        try {
            checkCancelled(listener);
            Path sourceFolder = source;
            boolean outerZip = Files.isRegularFile(source);
            if (outerZip) {
                validateZipEntries(source, true);
                sourceFolder = scratch.resolve("upload");
                new ZipExtractor().extract(source, sourceFolder);
            }
            List<Path> archives;
            try (var files = outerZip ? Files.walk(sourceFolder) : Files.list(sourceFolder)) {
                archives = files.filter(Files::isRegularFile)
                        .filter(p -> !p.getFileName().toString().startsWith("."))
                        .filter(p -> !outerZip || isZip(p)).sorted().toList();
            }
            if (archives.isEmpty()) {
                throw new IOException(outerZip
                        ? "No student ZIPs inside " + source + ". For one student ZIP, place it in a submissions folder."
                        : "No submission files in " + source);
            }
            RunWorkspace.validateIdentities(archives);
            if (Files.isRegularFile(testers)) {
                validateZipEntries(testers, false);
                Path unpacked = scratch.resolve("testers");
                new ZipExtractor().extract(testers, unpacked);
                testers = unpacked;
            }
            List<Path> testerFiles = findTesters(testers, config.testerSuffix(), listener);
            checkCancelled(listener);
            MarkingScheme scheme = MarkingScheme.build(testerFiles, config);
            Roster roster = Roster.load(settings.rosterFile());
            if (settings.rosterFile() != null && roster.size() == 0) {
                listener.warn("Roster " + settings.rosterFile() + " is missing or empty; every student is " + Roster.UNASSIGNED);
            }
            return new PreparedInputs(archives, scheme, roster, scratch);
        } catch (IOException | RuntimeException | Error failure) {
            try { deleteOwnedTree(scratch); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private static void validateConfiguration(AppConfig config) {
        config.usernamePattern();
        config.emailDomain();
        simpleName(config.placeholderFolder(), "placeholder.folder");
        if (config.headerScanLines() <= 0) { throw new IllegalStateException("header.scan.lines must be above 0"); }
        Map<String, List<String>> expected = config.expectedFiles();
        if (expected.isEmpty()) { throw new IllegalStateException("questions must contain at least one question"); }
        for (var question : expected.entrySet()) {
            simpleName(question.getKey(), "questions");
            if (question.getValue().isEmpty()) { throw new IllegalStateException("question." + question.getKey() + " must list files"); }
            question.getValue().forEach(file -> simpleName(file, "question." + question.getKey()));
        }
    }

    private static void simpleName(String name, String setting) {
        if (name.equals(".") || name.equals("..") || name.contains("/") || name.contains("\\") || name.contains(":")) {
            throw new IllegalStateException(setting + " must contain simple names, not paths: " + name);
        }
    }

    private static void validateZipEntries(Path file, boolean studentContainer) throws IOException {
        Set<String> paths = new HashSet<>();
        List<Path> submissions = new ArrayList<>();
        try (ZipFile zip = new ZipFile(file.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (entry.isDirectory() || entry.getName().startsWith("__MACOSX/") || entry.getName().endsWith(".DS_Store")) { continue; }
                Path name = Path.of(entry.getName().replace('\\', '/')).normalize();
                if (!paths.add(name.toString().toLowerCase(Locale.ROOT))) {
                    throw new IOException("Conflicting archive entries in " + file + ": " + entry.getName());
                }
                if (studentContainer && isZip(name)) { submissions.add(name); }
            }
        }
        if (studentContainer) { RunWorkspace.validateIdentities(submissions); }
    }

    private static List<Path> findTesters(Path root, String suffix, PipelineListener listener) throws IOException {
        Map<String, Path> selected = new LinkedHashMap<>();
        List<Path> candidates;
        try (var paths = Files.walk(root)) {
            candidates = paths.filter(Files::isRegularFile).filter(p -> p.getFileName().toString().endsWith(suffix))
                    .sorted(Comparator.comparingInt(Path::getNameCount).thenComparing(Path::toString)).toList();
        }
        for (Path file : candidates) {
            checkCancelled(listener);
            String key = file.getFileName().toString().toLowerCase(Locale.ROOT);
            Path existing = selected.putIfAbsent(key, file);
            if (existing != null) {
                if (Files.mismatch(existing, file) != -1) {
                    throw new IOException("Conflicting tester copies: " + existing + " and " + file);
                }
                listener.warn("Ignoring identical duplicate tester: " + file);
            }
        }
        if (selected.isEmpty()) { throw new IOException("No *" + suffix + " files in " + root); }
        return List.copyOf(selected.values());
    }

    private static void validateOutputs(AppConfig config, GraderSettings settings, Path source, Path testers)
            throws IOException {
        List<Path> outputs = List.of(canonical(config.workDir()), canonical(config.arrangedDir()), canonical(settings.resultsDir()));
        List<Path> inputs = new ArrayList<>(List.of(source, testers));
        if (settings.rosterFile() != null) { inputs.add(canonical(settings.rosterFile())); }
        for (int i = 0; i < outputs.size(); i++) {
            Path output = outputs.get(i);
            if (Files.exists(output) && !Files.isDirectory(output)) { throw new IOException("Output is not a directory: " + output); }
            for (Path input : inputs) {
                if (overlaps(output, input)) { throw new IOException("Output directory overlaps an input: " + output + " / " + input); }
            }
            for (int j = 0; j < i; j++) {
                if (overlaps(output, outputs.get(j))) { throw new IOException("Output directories must be separate: " + output + " / " + outputs.get(j)); }
            }
            requireWritableParent(output);
        }
        Path report = canonical(config.reportFile());
        if (Files.isDirectory(report)) { throw new IOException("report.file is a directory: " + report); }
        for (Path input : inputs) {
            if (overlaps(report, input)) { throw new IOException("report.file overlaps an input: " + report); }
        }
        for (Path output : outputs) {
            if (overlaps(report, output)) { throw new IOException("report.file must be outside work, arranged and results directories: " + report); }
        }
        requireWritableParent(report);
    }

    private static boolean overlaps(Path a, Path b) { return a.startsWith(b) || b.startsWith(a); }

    static Path canonical(Path path) throws IOException {
        Path absolute = path.toAbsolutePath().normalize();
        Path ancestor = absolute;
        while (!Files.exists(ancestor, LinkOption.NOFOLLOW_LINKS)) {
            ancestor = ancestor.getParent();
            if (ancestor == null) { throw new IOException("No existing ancestor for " + absolute); }
        }
        return ancestor.toRealPath().resolve(ancestor.relativize(absolute)).normalize();
    }

    private static void requireWritableParent(Path path) throws IOException {
        Path existing = path;
        while (!Files.exists(existing)) { existing = existing.getParent(); }
        if (!Files.isWritable(existing)) { throw new IOException("Output location is not writable: " + path); }
        if (!Files.isDirectory(existing) && !existing.equals(path)) { throw new IOException("Output parent is not a directory: " + existing); }
    }

    static void checkCancelled(PipelineListener listener) {
        if (Thread.currentThread().isInterrupted() || listener.isCancelled()) { throw new CancellationException("Grading was cancelled"); }
    }

    static boolean isZip(Path file) { return file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip"); }

    static void deleteOwnedTree(Path root) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) { return; }
        try (var paths = Files.walk(root)) {
            for (Path file : paths.sorted(Comparator.reverseOrder()).toList()) { Files.deleteIfExists(file); }
        }
    }

    @Override public void close() throws IOException { deleteOwnedTree(scratch); }
}

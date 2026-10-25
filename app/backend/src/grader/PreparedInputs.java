package grader;

import java.util.*;
import compile.FileChecker;
import config.AppConfig;
import filesystem.FileTree;
import grading.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.zip.ZipFile;
import loader.ZipExtractor;

/** Validates inputs and owns any temporary folders used to extract them. */
final class PreparedInputs implements AutoCloseable {
    final List<Path> submissions;
    final MarkingScheme scheme;
    final Roster roster;
    final AppConfig config;
    private final Path scratch;
    private boolean retained;

    private PreparedInputs(List<Path> submissions, MarkingScheme scheme, Roster roster, AppConfig config, Path scratch) {
        this.submissions = List.copyOf(submissions);
        this.scheme = scheme;
        this.roster = roster;
        this.config = config;
        this.scratch = scratch;
    }

    static PreparedInputs prepare(AppConfig config, GraderSettings settings, Path testersOverride,
            PipelineListener listener) throws IOException {
        listener.checkCancelled();
        validateConfiguration(config);
        Path source = canonical(config.submissionsDir());
        if (!isFolderOrZip(source)) {
            throw new IOException("Submissions must be a folder or an outer ZIP containing student ZIPs: " + source);
        }
        Path testers = testersOverride != null ? testersOverride
                : FileChecker.findFolder(config.testerSearchDir(), config.testerFolderName());
        if (testers == null || !isFolderOrZip(testers)) {
            Path requested = testersOverride != null ? testersOverride
                    : config.testerSearchDir().resolve(config.testerFolderName());
            throw new IOException("Tester folder or ZIP not found: " + requested);
        }
        testers = canonical(testers);
        validateOutputs(config, settings, source, testers);
        Path scratch = Files.createTempDirectory("autograder-inputs-");
        try {
            listener.checkCancelled();
            Path sourceFolder = source;
            boolean outerZip = Files.isRegularFile(source);
            if (outerZip) {
                validateZipEntries(source, true);
                sourceFolder = scratch.resolve("upload");
                new ZipExtractor().extract(source, sourceFolder);
            }
            if (Files.isRegularFile(testers)) {
                validateZipEntries(testers, false);
                Path extractedTesters = scratch.resolve("testers");
                new ZipExtractor().extract(testers, extractedTesters);
                testers = extractedTesters;
            }
            List<Path> testerFiles = findTesters(testers, config.testerSuffix(), listener);
            listener.checkCancelled();
            MarkingScheme scheme = MarkingScheme.build(testerFiles, config);
            AppConfig runConfig = config.withExpectedFiles(expectedFilesFor(scheme));
            List<Path> submissions = SubmissionInputNormalizer.findSubmissions(
                    sourceFolder, runConfig.expectedFiles().keySet());
            if (submissions.isEmpty()) {
                throw new IOException(outerZip
                        ? "No student ZIPs inside " + source + ". For one student ZIP, place it in a submissions folder."
                        : "No submission files in " + source);
            }
            validateIdentities(submissions);
            Roster roster = Roster.load(settings.rosterFile());
            if (settings.rosterFile() != null && roster.size() == 0) {
                listener.warn("ROSTER_UNAVAILABLE", "Roster " + settings.rosterFile() + " is missing or empty; every student is " + Roster.UNASSIGNED);
            }
            return new PreparedInputs(submissions, scheme, roster, runConfig, scratch);
        } catch (IOException | RuntimeException | Error failure) {
            try {
                FileTree.deleteRecursively(scratch);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private static boolean isFolderOrZip(Path path) {
        return Files.isDirectory(path) || (Files.isRegularFile(path) && isZip(path));
    }

    private static void validateIdentities(List<Path> submissions) throws IOException {
        Map<String, Path> identities = new HashMap<>();
        Map<String, Path> folderNames = new HashMap<>();
        for (Path submission : submissions) {
            String name = submission.getFileName().toString();
            if (Files.isRegularFile(submission) && isZip(submission)) {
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

    private static Map<String, List<String>> expectedFilesFor(MarkingScheme scheme) {
        Map<String, List<String>> filesByQuestion = new LinkedHashMap<>();
        for (var spec : scheme.allParts()) {
            List<String> files = filesByQuestion.get(spec.question());
            if (files == null) {
                files = new ArrayList<>();
                filesByQuestion.put(spec.question(), files);
            }
            files.add(spec.part() + ".java");
        }
        return filesByQuestion;
    }

    private static void validateConfiguration(AppConfig config) {
        config.usernamePattern();
        config.emailDomain();
        validateSimpleName(config.placeholderFolder(), "placeholder.folder");
        if (config.headerScanLines() <= 0) {
            throw new IllegalStateException("header.scan.lines must be above 0");
        }
        Map<String, List<String>> expected = config.expectedFiles();
        if (expected.isEmpty()) {
            throw new IllegalStateException("questions must contain at least one question");
        }
        for (var question : expected.entrySet()) {
            validateSimpleName(question.getKey(), "questions");
            String setting = "question." + question.getKey();
            if (question.getValue().isEmpty()) {
                throw new IllegalStateException(setting + " must list files");
            }
            for (String file : question.getValue()) {
                validateSimpleName(file, setting);
            }
        }
    }

    private static void validateSimpleName(String name, String setting) {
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
                if (entry.isDirectory() || entry.getName().startsWith("__MACOSX/")
                        || entry.getName().endsWith(".DS_Store")) {
                    continue;
                }
                Path name = Path.of(entry.getName().replace('\\', '/')).normalize();
                if (!paths.add(name.toString().toLowerCase(Locale.ROOT))) {
                    throw new IOException("Conflicting archive entries in " + file + ": " + entry.getName());
                }
                if (studentContainer && isZip(name)) {
                    submissions.add(name);
                }
            }
        }
        if (studentContainer) {
            validateIdentities(submissions);
        }
    }

    private static List<Path> findTesters(Path root, String suffix, PipelineListener listener) throws IOException {
        Map<String, Path> selected = new LinkedHashMap<>();
        List<Path> candidates = new ArrayList<>();
        for (Path path : FileTree.walk(root)) {
            if (Files.isRegularFile(path) && path.getFileName().toString().endsWith(suffix)) {
                candidates.add(path);
            }
        }
        candidates.sort(FileTree.SHALLOWEST_FIRST);

        for (Path file : candidates) {
            listener.checkCancelled();
            String key = file.getFileName().toString().toLowerCase(Locale.ROOT);
            Path existing = selected.putIfAbsent(key, file);
            if (existing != null) {
                if (Files.mismatch(existing, file) != -1) {
                    throw new IOException("Conflicting tester copies: " + existing + " and " + file);
                }
                listener.warn("IDENTICAL_TESTER_COPY", "Ignoring identical duplicate tester: " + file);
            }
        }
        if (selected.isEmpty()) {
            throw new IOException("No *" + suffix + " files in " + root);
        }
        return List.copyOf(selected.values());
    }

    private static void validateOutputs(AppConfig config, GraderSettings settings, Path source, Path testers)
            throws IOException {
        List<Path> outputs = List.of(canonical(config.workDir()), canonical(config.arrangedDir()),
                canonical(settings.resultsDir()));
        List<Path> inputs = new ArrayList<>(List.of(source, testers));
        if (settings.rosterFile() != null) {
            inputs.add(canonical(settings.rosterFile()));
        }
        for (int i = 0; i < outputs.size(); i++) {
            Path output = outputs.get(i);
            if (Files.exists(output) && !Files.isDirectory(output)) {
                throw new IOException("Output is not a directory: " + output);
            }
            for (Path input : inputs) {
                if (overlaps(output, input)) {
                    throw new IOException("Output directory overlaps an input: " + output + " / " + input);
                }
            }
            for (int j = 0; j < i; j++) {
                if (overlaps(output, outputs.get(j))) {
                    throw new IOException("Output directories must be separate: " + output + " / " + outputs.get(j));
                }
            }
            requireWritableParent(output);
        }
    }

    private static boolean overlaps(Path a, Path b) {
        return a.startsWith(b) || b.startsWith(a);
    }

    static Path canonical(Path path) throws IOException {
        // Resolve existing links before eliminating '..'; lexical normalization can select a different parent.
        Path absolute = path.toAbsolutePath();
        Path ancestor = absolute;
        while (!Files.exists(ancestor, LinkOption.NOFOLLOW_LINKS)) {
            ancestor = ancestor.getParent();
            if (ancestor == null) {
                throw new IOException("No existing ancestor for " + absolute);
            }
        }
        return ancestor.toRealPath().resolve(ancestor.relativize(absolute)).normalize();
    }

    private static void requireWritableParent(Path path) throws IOException {
        Path existing = path;
        while (!Files.exists(existing)) {
            existing = existing.getParent();
        }
        if (!Files.isWritable(existing)) {
            throw new IOException("Output location is not writable: " + path);
        }
        if (!Files.isDirectory(existing) && !existing.equals(path)) {
            throw new IOException("Output parent is not a directory: " + existing);
        }
    }

    static boolean isZip(Path file) {
        return file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip");
    }

    void retain() {
        retained = true;
    }

    @Override
    public void close() throws IOException {
        if (!retained) {
            FileTree.deleteRecursively(scratch);
        }
    }
}

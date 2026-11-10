package grader;

import java.util.*;
import compile.FileChecker;
import compile.TesterFiles;
import config.AppConfig;
import filesystem.FileTree;
import marking.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.zip.ZipFile;
import loader.ZipExtractor;

/** Validates uploads and prepares the submissions, testers and marking scheme for a run. */
final class PreparedInputs implements AutoCloseable {
    final List<Path> submissions;
    final MarkingScheme scheme;
    final AppConfig config;
    private final Path scratch;

    PreparedInputs(AppConfig config, GraderSettings settings, Path testersOverride,
            PipelineListener listener) throws IOException {
        listener.checkCancelled();
        validateConfiguration(config);
        Path source = resolveRealPath(config.submissionsDir());
        if (!Files.isDirectory(source) && !(Files.isRegularFile(source) && isZip(source))) {
            throw new IOException("Submissions must be a folder or an outer ZIP containing student ZIPs: " + source);
        }
        Path testers = testersOverride != null ? resolveRealPath(testersOverride)
                : FileChecker.findFolder(config.testerSearchDir(), config.testerFolderName());
        if (testers == null || (!Files.isDirectory(testers) && !(Files.isRegularFile(testers) && isZip(testers)))) {
            throw new IOException("Tester folder or ZIP not found: " + (testersOverride != null ? testersOverride
                    : config.testerSearchDir().resolve(config.testerFolderName())));
        }
        testers = resolveRealPath(testers);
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
                Path unpacked = scratch.resolve("testers");
                new ZipExtractor().extract(testers, unpacked);
                testers = unpacked;
            }
            testers = unpackTesterZips(testers, scratch, listener);
            List<Path> testerFiles = findTesters(testers, listener);
            listener.checkCancelled();
            MarkingScheme scheme = MarkingScheme.build(testerFiles, config);
            Map<String, List<String>> filesByQuestion = new LinkedHashMap<>();
            for (TesterInfo part : scheme.allParts()) {
                List<String> files = filesByQuestion.get(part.question());
                if (files == null) {
                    files = new ArrayList<>();
                    filesByQuestion.put(part.question(), files);
                }
                for (String answer : part.answerFiles()) {
                    if (!files.contains(answer)) { files.add(answer); }
                }
            }
            AppConfig runConfig = config.withExpectedFiles(filesByQuestion);

            // Find student folders before collecting archives, so resources inside a
            // student folder are not treated as separate submissions.
            Set<String> questionNames = new HashSet<>();
            for (String question : filesByQuestion.keySet()) {
                questionNames.add(question.toLowerCase(Locale.ROOT));
            }
            List<Path> inputPaths = FileTree.walk(sourceFolder);
            inputPaths.sort(FileTree.SHALLOWEST_FIRST);
            List<Path> studentFolders = new ArrayList<>();
            for (Path directory : inputPaths) {
                if (!Files.isDirectory(directory)) {
                    continue;
                }
                if (isInsideStudentFolder(directory, studentFolders)) {
                    continue;
                }
                for (Path child : FileTree.list(directory)) {
                    if (Files.isDirectory(child)
                            && questionNames.contains(child.getFileName().toString().toLowerCase(Locale.ROOT))) {
                        studentFolders.add(directory);
                        break;
                    }
                }
            }

            List<Path> submissions = new ArrayList<>(studentFolders);
            for (Path file : inputPaths) {
                if (!Files.isRegularFile(file) || file.getFileName().toString().startsWith(".")) {
                    continue;
                }
                if (isInsideStudentFolder(file, studentFolders)) {
                    continue;
                }
                if (!isZip(file) && (outerZip || !sourceFolder.equals(file.getParent()))) {
                    // Never silently drop a student's Java files because their question folders are missing.
                    if (file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".java")) {
                        String relative = sourceFolder.relativize(file).toString().replace('\\', '/');
                        throw new IOException("Could not associate Java source '" + relative + "' with a student. "
                                + "Restore each student's question folders, or ZIP each student's folder and upload again.");
                    }
                    continue;
                }
                submissions.add(file);
            }
            Collections.sort(submissions);
            if (submissions.isEmpty()) {
                throw new IOException(outerZip
                        ? "No student ZIPs inside " + source + ". For one student ZIP, place it in a submissions folder."
                        : "No submission files in " + source);
            }
            RunWorkspace.validateIdentities(submissions);
            this.submissions = List.copyOf(submissions);
            this.scheme = scheme;
            this.config = runConfig;
            this.scratch = scratch;
        } catch (IOException | RuntimeException | Error failure) {
            try { FileTree.deleteRecursively(scratch); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private static boolean isInsideStudentFolder(Path path, List<Path> studentFolders) {
        for (Path studentFolder : studentFolders) {
            if (path.startsWith(studentFolder)) {
                return true;
            }
        }
        return false;
    }

    private static void validateConfiguration(AppConfig config) {
        config.usernamePattern();
        config.emailDomain();
        simpleName(config.placeholderFolder(), "placeholder.folder");
        if (config.headerScanLines() <= 0) { throw new IllegalStateException("header.scan.lines must be above 0"); }
        Map<String, List<String>> expected = config.expectedFiles();
        for (var question : expected.entrySet()) {
            simpleName(question.getKey(), "questions");
            if (question.getValue().isEmpty()) { throw new IllegalStateException("question." + question.getKey() + " must list files"); }
            for (String file : question.getValue()) {
                simpleName(file, "question." + question.getKey());
            }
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

    /** Unpack question ZIPs one level at a time in a private copy of the tester folder. */
    private static Path unpackTesterZips(Path source, Path scratch, PipelineListener listener) throws IOException {
        List<Path> paths = FileTree.walk(source);
        List<Path> archives = paths.stream().filter(PreparedInputs::isTesterZip).toList();
        if (archives.isEmpty()) {
            return source;
        }
        Path expanded = scratch.resolve("expanded-testers");
        for (Path path : paths) {
            listener.checkCancelled();
            Path target = expanded.resolve(source.relativize(path));
            if (Files.isDirectory(path)) Files.createDirectories(target);
            else Files.copy(path, target);
        }
        List<Path> pending = new ArrayList<>();
        for (Path archive : archives) {
            pending.add(expanded.resolve(source.relativize(archive)));
        }
        for (int depth = 0; !pending.isEmpty(); depth++) {
            if (depth >= 8) {
                throw new IOException("Tester ZIPs are nested too deeply: " + pending.get(0));
            }
            List<Path> nextLevel = new ArrayList<>();
            for (Path archive : pending) {
                listener.checkCancelled();
                validateZipEntries(archive, false);
                String name = archive.getFileName().toString();
                Path target = archive.resolveSibling(name.substring(0, name.length() - 4));
                if (Files.exists(target)) {
                    throw new IOException("Tester ZIP conflicts with an existing file or folder: " + archive);
                }
                new ZipExtractor().extract(archive, target);
                for (Path file : FileTree.walk(target)) {
                    if (isTesterZip(file)) {
                        nextLevel.add(file);
                    }
                }
            }
            pending = nextLevel;
        }
        return expanded;
    }

    private static boolean isTesterZip(Path file) {
        return Files.isRegularFile(file) && isZip(file) && !file.getFileName().toString().startsWith(".");
    }

    private static List<Path> findTesters(Path root, PipelineListener listener) throws IOException {
        Map<String, Path> selected = new LinkedHashMap<>();
        List<Path> candidates = FileTree.walk(root);
        candidates.sort(FileTree.SHALLOWEST_FIRST);
        for (Path file : candidates) {
            if (!Files.isRegularFile(file) || !file.getFileName().toString().endsWith(".java")) {
                continue;
            }
            listener.checkCancelled();
            TesterFiles.Source source = TesterFiles.inspect(file);
            if (!source.runnable()) { continue; }
            if (!source.packageName().isEmpty()) {
                throw new IOException("Tester classes must use the default package: " + file);
            }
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
            throw new IOException("No runnable tester Java files in " + root
                    + ". Include a class with public static void main(String[] args), together with its helper files.");
        }
        return List.copyOf(selected.values());
    }

    private static void validateOutputs(AppConfig config, GraderSettings settings, Path source, Path testers)
            throws IOException {
        List<Path> outputs = List.of(resolveRealPath(config.workDir()), resolveRealPath(config.arrangedDir()), resolveRealPath(settings.resultsDir()));
        List<Path> inputs = new ArrayList<>(List.of(source, testers));
        for (int i = 0; i < outputs.size(); i++) {
            Path output = outputs.get(i);
            if (Files.exists(output) && !Files.isDirectory(output)) { throw new IOException("Output is not a directory: " + output); }
            for (Path input : inputs) {
                if (overlaps(output, input)) { throw new IOException("Output directory overlaps an input: " + output + " / " + input); }
            }
            for (int j = 0; j < i; j++) {
                if (overlaps(output, outputs.get(j))) { throw new IOException("Output directories must be separate: " + output + " / " + outputs.get(j)); }
            }
        }
        for (Path output : outputs) {
            Files.createDirectories(output);
            if (!Files.isWritable(output)) {
                throw new IOException("Output location is not writable: " + output);
            }
        }
    }

    private static boolean overlaps(Path a, Path b) { return a.startsWith(b) || b.startsWith(a); }

    static Path resolveRealPath(Path path) throws IOException {
        // Resolve existing links before eliminating '..'; lexical normalization can select a different parent.
        Path absolute = path.toAbsolutePath();
        Path ancestor = absolute;
        while (!Files.exists(ancestor, LinkOption.NOFOLLOW_LINKS)) {
            ancestor = ancestor.getParent();
            if (ancestor == null) { throw new IOException("No existing ancestor for " + absolute); }
        }
        return ancestor.toRealPath().resolve(ancestor.relativize(absolute)).normalize();
    }

    static boolean isZip(Path file) { return file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip"); }

    @Override public void close() throws IOException { FileTree.deleteRecursively(scratch); }
}

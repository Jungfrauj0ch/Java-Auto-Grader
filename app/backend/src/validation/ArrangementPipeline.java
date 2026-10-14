package validation;

import config.AppConfig;
import model.AnomalyType;
import model.Submission;
import loader.ZipExtractor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class ArrangementPipeline {

    private static final Pattern SAFE_FOLDER_NAME = Pattern.compile("[\\w-][\\w.-]*");

    private final Path workDir;
    private final Path arrangedDir;
    private final Pattern usernamePattern;

    private final ZipExtractor extractor = new ZipExtractor();
    private final FolderArranger arranger;
    private final StructureValidator validator;
    private final HeaderFixer headerFixer;

    public ArrangementPipeline(AppConfig config) {
        workDir = config.workDir();
        arrangedDir = config.arrangedDir();
        usernamePattern = config.usernamePattern();

        arranger = new FolderArranger(
                config.expectedFiles(), config.placeholderFolder());

        validator = new StructureValidator(config.expectedFiles());

        headerFixer = new HeaderFixer(
                config.expectedFiles(),
                config.emailDomain(),
                config.headerScanLines());
    }

    public Submission process(Path archive) {
        String fileName = archive.getFileName().toString();
        String username = fileName.replaceFirst("(?i)\\.zip$", "");

        Submission submission = new Submission(username, archive);

        if (!fileName.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            submission.addAnomaly(
                    AnomalyType.UNSUPPORTED_ARCHIVE, fileName, false);
            return submission;
        }

        if (!SAFE_FOLDER_NAME.matcher(username).matches()) {
            submission.addAnomaly(
                    AnomalyType.INVALID_USERNAME, username, false);
            return submission;
        }

        if (!usernamePattern.matcher(username).matches()) {
            submission.addAnomaly(
                    AnomalyType.INVALID_USERNAME, username, false);
        }

        Path extracted = workDir.resolve(username);
        Path arranged = arrangedDir.resolve(username);

        try {
            deleteRecursively(extracted);
            deleteRecursively(arranged);

            extractor.extract(archive, extracted);
            arranger.arrange(extracted, arranged, submission);
            validator.validate(arranged, submission);
            headerFixer.fix(arranged, submission);

            submission.setArrangedDir(arranged);

        } catch (IOException e) {
            submission.addAnomaly(
                    AnomalyType.PROCESSING_ERROR, e.toString(), false);
        }

        return submission;
    }

    /** Arranges a regular student directory, expanding any ZIPs nested inside it. */
    public Submission processFolder(Path sourceFolder) {
        String username = sourceFolder.getFileName().toString();
        Submission submission = new Submission(username, sourceFolder);
        if (!SAFE_FOLDER_NAME.matcher(username).matches()) {
            submission.addAnomaly(AnomalyType.INVALID_USERNAME, username, false);
            return submission;
        }
        if (!usernamePattern.matcher(username).matches()) {
            submission.addAnomaly(AnomalyType.INVALID_USERNAME, username, false);
        }

        Path extracted = workDir.resolve(username);
        Path arranged = arrangedDir.resolve(username);
        try {
            deleteRecursively(extracted);
            deleteRecursively(arranged);
            copyRecursively(sourceFolder, extracted);
            expandNestedArchives(extracted);
            arranger.arrange(extracted, arranged, submission);
            validator.validate(arranged, submission);
            headerFixer.fix(arranged, submission);
            submission.setArrangedDir(arranged);
        } catch (IOException e) {
            submission.addAnomaly(AnomalyType.PROCESSING_ERROR, e.toString(), false);
        }
        return submission;
    }

    private void expandNestedArchives(Path root) throws IOException {
        for (int pass = 0; pass < 10; pass++) {
            List<Path> archives;
            try (Stream<Path> paths = Files.walk(root)) {
                archives = paths.filter(Files::isRegularFile)
                        .filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip"))
                        .collect(Collectors.toList());
            }
            if (archives.isEmpty()) return;
            for (Path archive : archives) {
                extractor.extract(archive, archive.getParent());
                Files.deleteIfExists(archive);
            }
        }
        try (Stream<Path> paths = Files.walk(root)) {
            if (paths.anyMatch(path -> Files.isRegularFile(path)
                    && path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip"))) {
                throw new IOException("Nested ZIP depth exceeds 10 levels.");
            }
        }
    }

    private static void copyRecursively(Path source, Path target) throws IOException {
        try (Stream<Path> paths = Files.walk(source)) {
            for (Path path : paths.collect(Collectors.toList())) {
                Path destination = target.resolve(source.relativize(path));
                if (Files.isDirectory(path)) {
                    Files.createDirectories(destination);
                } else if (Files.isRegularFile(path)) {
                    Files.createDirectories(destination.getParent());
                    Files.copy(path, destination, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static void deleteRecursively(Path directory)
            throws IOException {

        if (!Files.exists(directory)) {
            return;
        }

        try (Stream<Path> paths = Files.walk(directory)) {
            for (Path path : paths
                    .sorted(Comparator.reverseOrder())
                    .collect(Collectors.toList())) {

                Files.delete(path);
            }
        }
    }
}

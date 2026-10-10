package arrange;

import model.AnomalyType;
import model.Submission;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.stream.Collectors;

import config.AppConfig;

import java.util.regex.Pattern;

public class ArrangementPipeline {

    private static final String ZIP_EXTENSION = ".zip";
    private static final Pattern SAFE_FOLDER_NAME = Pattern.compile("[\\w-][\\w.-]*");

    private final Path workDir;
    private final Path arrangedDir;
    private final Pattern usernamePattern;
    private final ZipExtractor extractor = new ZipExtractor();
    private final FolderArranger arranger;
    private final StructureValidator validator;
    private final HeaderFixer headerFixer;

    public ArrangementPipeline(AppConfig config) {
        this.workDir = config.workDir();
        this.arrangedDir = config.arrangedDir();
        this.usernamePattern = config.usernamePattern();
        this.arranger = new FolderArranger(config.expectedFiles(), config.placeholderFolder());
        this.validator = new StructureValidator(config.expectedFiles());
        this.headerFixer = new HeaderFixer(config.expectedFiles(), config.emailDomain(), config.headerScanLines());
    }

    public Submission process(Path archive) {
        String fileName = archive.getFileName().toString();
        String username = stripZipExtension(fileName);
        Submission submission = new Submission(username, archive);

        if (!fileName.toLowerCase(Locale.ROOT).endsWith(ZIP_EXTENSION)) {
            submission.addAnomaly(AnomalyType.UNSUPPORTED_ARCHIVE, fileName, false);
            return submission;
        }
        if (!SAFE_FOLDER_NAME.matcher(username).matches()) {
            submission.addAnomaly(AnomalyType.INVALID_USERNAME, "unsafe name '" + username + "', skipped", false);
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
            if (!extract(archive, extracted, submission)) {
                return submission;
            }
            arranger.arrange(extracted, arranged, submission);
            validator.validate(arranged, submission);
            headerFixer.fix(arranged, submission);
            submission.setArrangedDir(arranged);
        } catch (IOException | RuntimeException e) {
            submission.addAnomaly(AnomalyType.PROCESSING_ERROR, e.toString(), false);
        }
        return submission;
    }

    private boolean extract(Path archive, Path extracted, Submission submission) {
        try {
            extractor.extract(archive, extracted);
            return true;
        } catch (IOException | IllegalArgumentException e) {
            submission.addAnomaly(AnomalyType.INVALID_ZIP, e.getMessage(), false);
            return false;
        }
    }

    private static String stripZipExtension(String fileName) {
        return fileName.toLowerCase(Locale.ROOT).endsWith(ZIP_EXTENSION)
                ? fileName.substring(0, fileName.length() - ZIP_EXTENSION.length())
                : fileName;
    }

    private static void deleteRecursively(Path directory) throws IOException {
        if (!java.nio.file.Files.exists(directory)) {
            return;
        }
        try (var paths = java.nio.file.Files.walk(directory)) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder())
                    .collect(Collectors.toList())) {
                java.nio.file.Files.delete(path);
            }
        }
    }
}

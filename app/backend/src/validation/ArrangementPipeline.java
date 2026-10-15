package validation;

import config.AppConfig;
import model.AnomalyType;
import model.Submission;
import loader.ZipExtractor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipException;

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

        } catch (ZipException e) {
            submission.addAnomaly(
                    AnomalyType.INVALID_ZIP, e.getMessage(), false);
        } catch (IOException e) {
            submission.addAnomaly(
                    AnomalyType.PROCESSING_ERROR, e.toString(), false);
        }

        return submission;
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
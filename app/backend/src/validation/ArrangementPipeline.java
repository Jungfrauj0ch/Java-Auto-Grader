package validation;

import java.util.*;
import config.AppConfig;
import filesystem.FileTree;
import model.*;
import loader.ZipExtractor;

import java.io.IOException;
import java.nio.file.*;
import java.util.regex.Pattern;
import java.util.zip.ZipException;

public class ArrangementPipeline {

    private static final Pattern SAFE_FOLDER_NAME = Pattern.compile("[^<>:\"/\\\\|?*\\p{Cntrl}]+");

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

    public Submission process(Path input) {
        String fileName = input.getFileName().toString();
        String username = Files.isRegularFile(input)
                ? fileName.replaceFirst("(?i)\\.zip$", "")
                : fileName;
        username = grading.StudentDetails.accountName(username);

        Submission submission = new Submission(username, input);

        if (!Files.isDirectory(input) && !fileName.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            submission.addAnomaly(AnomalyType.UNSUPPORTED_ARCHIVE, fileName, false);
            return submission;
        }

        if (username.isBlank() || username.equals(".") || username.equals("..")
                || !SAFE_FOLDER_NAME.matcher(username).matches()) {
            submission.addAnomaly(AnomalyType.INVALID_USERNAME, username, false);
            return submission;
        }
        if (!usernamePattern.matcher(username).matches()) {
            submission.addAnomaly(AnomalyType.INVALID_USERNAME, username, false);
        }
        arrangeSubmission(input, username, submission);
        return submission;
    }

    private void arrangeSubmission(Path input, String username, Submission submission) {

        Path extracted = workDir.resolve(username);
        Path arranged = arrangedDir.resolve(username);

        try {
            FileTree.deleteRecursively(extracted);
            FileTree.deleteRecursively(arranged);

            Path source = input;
            if (Files.isRegularFile(input)) {
                extractor.extract(input, extracted);
                source = extracted;
            } else if (!Files.isDirectory(input)) {
                throw new IOException("Submission is neither a ZIP nor a folder: " + input);
            }
            arranger.arrange(source, arranged, submission);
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
    }
}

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
    private static final String UNKNOWN_USERNAME = HeaderFixer.UNKNOWN_USERNAME;
    // A wrong zip name may not be a usable folder name, so it is extracted here until the header names it
    private static final String UNNAMED_WORK_FOLDER = ".unnamed";

    private final Path workDir;
    private final Path arrangedDir;
    private final Pattern usernamePattern;
    private final Set<String> usedUsernames = new HashSet<>();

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

        arrangeSubmission(input, !isValidUsername(username), submission);
        return submission;
    }

    private void arrangeSubmission(Path input, boolean wrongName, Submission submission) {

        String original = submission.getUsername();
        boolean nameChecked = !wrongName;
        Path extracted = workDir.resolve(wrongName ? UNNAMED_WORK_FOLDER : original);

        try {
            FileTree.deleteRecursively(extracted);

            Path source = input;
            if (Files.isRegularFile(input)) {
                extractor.extract(input, extracted);
                source = extracted;
            } else if (!Files.isDirectory(input)) {
                throw new IOException("Submission is neither a ZIP nor a folder: " + input);
            }
            if (wrongName) {
                renameFromHeader(source, submission);
                nameChecked = true;
            }
            String unique = claimUsername(submission.getUsername());

            Path arranged = arrangedDir.resolve(unique);
            FileTree.deleteRecursively(arranged);

            arranger.arrange(source, arranged, submission);
            validator.validate(arranged, submission);
            headerFixer.fix(arranged, submission);

            renameDuplicate(unique, submission);
            submission.setArrangedDir(arranged);

        } catch (ZipException e) {
            flagUncheckedName(nameChecked, original, submission);
            submission.addAnomaly(
                    AnomalyType.INVALID_ZIP, e.getMessage(), false);
        } catch (IOException e) {
            flagUncheckedName(nameChecked, original, submission);
            submission.addAnomaly(
                    AnomalyType.PROCESSING_ERROR, e.toString(), false);
        }
    }

    private void renameFromHeader(Path source, Submission submission) throws IOException {
        String original = submission.getUsername();
        Optional<String> fromHeader = headerFixer.findEmailUsername(source);

        String corrected = UNKNOWN_USERNAME;
        if (fromHeader.isPresent() && isSafeFolderName(fromHeader.get())) {
            corrected = fromHeader.get();
        }
        submission.rename(corrected);
        submission.addAnomaly(AnomalyType.INVALID_USERNAME,
                "'" + original + "' renamed to '" + corrected + "' from the file header",
                isValidUsername(corrected));
    }

    private static void flagUncheckedName(boolean nameChecked, String original, Submission submission) {
        if (!nameChecked) {
            submission.addAnomaly(AnomalyType.INVALID_USERNAME, original, false);
        }
    }

    /** Gives a later submission with an already-used name a numbered suffix so it does not overwrite the earlier one. */
    private String claimUsername(String username) {
        String unique = username;
        for (int n = 2; usedUsernames.contains(unique); n++) {
            unique = username + "-" + n;
        }
        usedUsernames.add(unique);
        return unique;
    }

    private static void renameDuplicate(String unique, Submission submission) {
        String username = submission.getUsername();
        if (unique.equals(username)) {
            return;
        }
        submission.rename(unique);
        if (!username.equals(UNKNOWN_USERNAME)) {
            submission.addAnomaly(AnomalyType.DUPLICATE_USERNAME,
                    "'" + username + "' saved as '" + unique + "'", false);
        }
    }

    private boolean isValidUsername(String username) {
        return isSafeFolderName(username) && usernamePattern.matcher(username).matches();
    }

    private static boolean isSafeFolderName(String name) {
        return !name.isBlank() && !name.equals(".") && !name.equals("..")
                && SAFE_FOLDER_NAME.matcher(name).matches();
    }
}

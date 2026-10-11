package validation;

import model.AnomalyType;
import model.Submission;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

public class StructureValidator {

    private final Map<String, List<String>> expectedFiles;

    public StructureValidator(Map<String, List<String>> expectedFiles) {
        this.expectedFiles = ExpectedFilesSnapshot.copyOf(expectedFiles);
    }

    public void validate(Path arrangedDir, Submission submission) {
        for (Map.Entry<String, List<String>> entry : expectedFiles.entrySet()) {
            Path questionDir = arrangedDir.resolve(entry.getKey());
            if (!Files.isDirectory(questionDir)) {
                submission.addAnomaly(AnomalyType.MISSING_QUESTION_FOLDER, entry.getKey(), false);
                continue;
            }
            try (Stream<Path> files = Files.list(questionDir)) {
                if (!files.findAny().isPresent()) {
                    submission.addAnomaly(AnomalyType.EMPTY_QUESTION_FOLDER, entry.getKey(), false);
                    continue;
                }
            } catch (java.io.IOException e) {
                submission.addAnomaly(AnomalyType.PROCESSING_ERROR, e.toString(), false);
                continue;
            }
            for (String fileName : entry.getValue()) {
                if (!Files.isRegularFile(questionDir.resolve(fileName))) {
                    submission.addAnomaly(AnomalyType.MISSING_FILE, entry.getKey() + "/" + fileName, false);
                }
            }
        }
    }
}

package grader.arrange;

import grader.model.AnomalyType;
import grader.model.Submission;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public class StructureValidator {

    private final Map<String, List<String>> expectedFiles;

    public StructureValidator(Map<String, List<String>> expectedFiles) {
        this.expectedFiles = expectedFiles;
    }

    public void validate(Path arrangedDir, Submission submission) {
        for (Map.Entry<String, List<String>> entry : expectedFiles.entrySet()) {
            Path questionDir = arrangedDir.resolve(entry.getKey());
            if (!Files.isDirectory(questionDir)) {
                submission.addAnomaly(AnomalyType.MISSING_QUESTION_FOLDER, entry.getKey(), false);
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

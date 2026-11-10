package marking;

import java.util.List;
import java.nio.file.Path;

/*
 * What the grading engine knows about one tester before any student is run.
 *
 * testerName: tester class name, e.g. Q1aTester
 * part: sub-question it grades, e.g. Q1a
 * question: question the part belongs to, e.g. Q1
 * testerFile: tester source file
 * testCount: number of test cases found in the source (0 if unknown)
 * maxMarks: marks available, from the source or a config override (NaN if unknown)
 * answerFiles: student source files needed by this tester, separate from official helpers
 */
public record TesterInfo(
        String testerName,
        String part,
        String question,
        Path testerFile,
        int testCount,
        double maxMarks,
        List<String> answerFiles) {

    public TesterInfo {
        answerFiles = List.copyOf(answerFiles);
    }

    TesterInfo withMaxMarks(double marks) {
        return new TesterInfo(testerName, part, question, testerFile, testCount, marks, answerFiles);
    }
}

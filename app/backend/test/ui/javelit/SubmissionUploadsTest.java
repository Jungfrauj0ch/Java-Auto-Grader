package ui.javelit;

import java.util.List;

/** AI-assisted with Codex: checks folder mistakes without reading or executing student code. */
public final class SubmissionUploadsTest {
    private static int checks;

    public static void main(String[] args) {
        validSelections();
        duplicateSelections();
        resourcesAreNotSubmissions();
        System.out.println("SubmissionUploadsTest: " + checks + " checks passed.");
    }

    private static void validSelections() {
        clear(List.of(), "an empty selection is handled by the required-folder UI");
        clear(List.of("submissions/amy.zip", "submissions/bob.ZIP", "submissions/README.txt"),
                "ZIP folders can include sidecar notes");
        clear(List.of("batch/amy/Q1/Main.java", "batch/bob/Q2/Main.java"),
                "one extracted folder per student remains valid");
        clear(List.of("batch/amy.zip", "batch/bob/Q1/Main.java"),
                "different students can use ZIPs and extracted folders in the same batch");
        clear(List.of("batch/group-a/amy.zip", "batch/group-b/bob.zip"),
                "nested ZIP folders do not imply duplicate submissions");
        clear(List.of("batch/amy.zip", "batch/amy/notes.txt"),
                "a matching folder without question subfolders is not an extracted submission");
        clear(List.of("batch/amy.zip", "batch/amy/Q99/Main.java"),
                "folders belonging only to a different assessment are not student submissions for this run");
        check(SubmissionUploads.problem(List.of("batch/amy.zip", "batch/amy/PartOne/Main.java"),
                List.of("PartOne")).contains("same student"), "custom question names are supported");
    }

    private static void duplicateSelections() {
        String parent = problem(List.of("demo/submissions/2023-2024-amy.zip", "demo/submissions/bob.zip",
                "demo/arranged/2023-2024-amy/Q1/Main.java", "demo/work/amy/Q1/Main.java"));
        check(parent.contains("same student") && parent.contains("Expand Step 1"),
                "a parent containing previous grading copies gives an actionable correction");
        check(parent.contains("\"demo/submissions\" (2 ZIP files)") && parent.contains("not its parent"),
                "all original ZIPs in one clean folder give a specific subfolder and ZIP count");
        check(problem(List.of("demo/submissions/amy.zip", "demo/arranged/amy/Q1/Main.java"))
                .contains("(1 ZIP file)"), "a single ZIP uses a singular count");
        check(problem(List.of("demo\\submissions\\2023-2024-AMY.ZIP", "demo\\arranged\\amy\\q1\\Main.java"))
                .contains("same student"), "Windows separators, case and academic-year prefixes are normalized");
        check(problem(List.of("demo/arranged/amy/Q1/Main.java", "demo/work/amy/Q2/Main.java"))
                .contains("one submission per student"), "extracted-only duplicate batches also get a correction");
        String archives = problem(List.of("batch/old/amy.zip", "batch/new/AMY.ZIP"));
        check(archives.contains("same student") && !archives.contains("replace the selection with"),
                "multiple archive folders do not arbitrarily recommend dropping part of the batch");
        check(problem(List.of("batch/amy.zip", "batch/amy/Q1/Main.java"))
                .contains("Keep original ZIPs separate"), "a folder still containing extracted copies is not recommended");
        check(problem(List.of("batch/amy.zip", "batch/amy..zip"))
                .contains("Keep original ZIPs separate"), "normalized folder collisions do not recommend the conflicting ZIP folder");
        check(problem(List.of("batch/2023-2024-amy.zip", "batch/amy.zip"))
                .contains("Keep original ZIPs separate"), "year-prefixed duplicate archives require removing the duplicate");
        String mixed = problem(List.of("demo/submissions/amy.zip", "demo/arranged/amy/Q1/Main.java",
                "demo/arranged/bob/Q1/Main.java"));
        check(mixed.contains("one submission per student") && mixed.contains("If you intended to grade only the 1 ZIP file")
                        && mixed.contains("select \"demo/submissions\" instead of its parent")
                        && !mixed.contains("replace the selection with"),
                "ZIP-only guidance is conditional when it would omit students uploaded only as extracted folders");
        check(problem(List.of("demo/submissions/2023-2024-AMY.zip", "demo/arranged/amy/Q1/Main.java"))
                .contains("\"demo/submissions\" (1 ZIP file)"),
                "the recommendation retains a student represented under a normalized identity");
    }

    private static void resourcesAreNotSubmissions() {
        clear(List.of("batch/amy/Q1/Main.java", "batch/amy/resources/amy.zip"),
                "ZIP resources inside an extracted student folder are ignored");
        clear(List.of("batch/amy.zip", "batch/bob/Q1/Main.java", "batch/bob/resources/amy.zip"),
                "a student's resource ZIP does not conflict with another student's submission");
        clear(List.of("batch/amy/Q1/Main.java", "batch/amy/resources/amy/Q1/Main.java"),
                "nested question-like resources do not create a second student folder");
        clear(List.of("batch/amy/Q1/amy.zip", "batch/amy/.amy.zip"),
                "question folders can contain only resources and still identify the outer student");
        clear(List.of("batch/amy.zip", "batch/.amy.zip"), "hidden archives follow backend discovery rules");
        check(problem(List.of("batch/amy.zip", "batch/amy2/Q1/Main.java", "batch/amy2/resources/amy.zip"))
                .isEmpty(), "folder containment uses complete path segments");
    }

    private static String problem(List<String> filenames) {
        return SubmissionUploads.problem(filenames, List.of("Q1", "Q2", "Q3"));
    }

    private static void clear(List<String> filenames, String message) {
        check(problem(filenames).isEmpty(), message);
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
        checks++;
    }
}

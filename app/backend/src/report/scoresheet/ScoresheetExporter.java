package report.scoresheet;

import java.util.*;
import marking.*;
import java.io.IOException;
import java.math.*;
import java.nio.file.Path;

/* Course-template export consumes graded results; it never executes or regrades submissions. */
public final class ScoresheetExporter {
    private static final double EPSILON = 1e-6;
    // MarkMath uses Math.round(value * 100); values beyond this cannot be represented safely.
    private static final double MAX_ROUNDABLE = Long.MAX_VALUE / 100.0;
    private static final String UNKNOWN_MAX = "Review: maximum marks unknown;";

    /* Writes exactly the validated preview; protected directories contain saved grading runs. */
    // Expose one shared write operation for course exports.
    public void write(ExportPreview preview, Path destination, List<Path> protectedDirectories,
            boolean replaceExisting) throws IOException {
        ScoresheetWriter.write(preview, destination, List.copyOf(protectedDirectories), replaceExisting);
    }

    // Deterministic reconciliation of template identities and computed marks.
    public ExportPreview preview(GradingRun run, ScoresheetTemplate template) {
        List<String> conflicts = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        List<ExportPreview.Change> changes = new ArrayList<>();
        Map<String, StudentResult> results = new LinkedHashMap<>();
        Set<String> templateUsernames = new HashSet<>();
        for (List<String> row : template.rows()) {
            templateUsernames.add(ScoresheetTemplate.usernameKey(row.get(ScoresheetTemplate.USERNAME)));
        }
        Set<String> expectedParts = new HashSet<>();
        for (StudentResult student : run.students()) {
            String key = ScoresheetTemplate.submissionKey(student.username());
            if (key.isBlank() || results.putIfAbsent(key, student) != null) {
                conflicts.add("Duplicate or empty result username: " + student.username());
            }
            // Excluded students must not add unrelated questions to this export's checks.
            if (templateUsernames.contains(key)) {
                for (PartResult part : student.parts()) {
                    expectedParts.add(part.part());
                }
            }
        }
        Set<String> matched = new HashSet<>();
        List<List<String>> output = new ArrayList<>();
        int rowNumber = 1;
        for (List<String> original : template.rows()) {
            rowNumber++;
            List<String> row = new ArrayList<>(original);
            output.add(row);
            String username = original.get(ScoresheetTemplate.USERNAME);
            String key = ScoresheetTemplate.usernameKey(username);
            String context = "Row " + rowNumber + " (" + username + ")";
            StudentResult student = results.get(key);
            if (student == null) {
                warnings.add("Unmatched scoresheet student: " + context
                        + "; no grading result; existing mark or blank preserved.");
                continue;
            }
            matched.add(key);
            String issue = ineligible(student, expectedParts);
            if (issue != null) {
                conflicts.add(context + ": " + issue);
                continue;
            }
            BigDecimal denominator = ScoresheetTemplate.decimal(original.get(ScoresheetTemplate.DENOMINATOR));
            if (denominator.setScale(2, RoundingMode.HALF_UP).compareTo(BigDecimal.valueOf(student.maxTotal())) != 0) {
                conflicts.add(context + ": template denominator " + denominator.toPlainString()
                        + " differs from grading maximum " + MarkMath.format(student.maxTotal())
                        + "; marks will not be rescaled");
                continue;
            }
            String before = original.get(ScoresheetTemplate.NUMERATOR);
            String after = MarkMath.format(student.total());
            if (before.isBlank()) {
                row.set(ScoresheetTemplate.NUMERATOR, after);
                changes.add(new ExportPreview.Change(rowNumber, username, before, after));
            } else {
                try {
                    if (ScoresheetTemplate.decimal(before).compareTo(BigDecimal.valueOf(student.total())) != 0) {
                        conflicts.add(context + ": existing mark " + before + " conflicts with computed mark " + after);
                    }
                } catch (NumberFormatException e) {
                    conflicts.add(context + ": existing mark is not a decimal number: " + before);
                }
            }
            for (String flag : student.flags()) { warnings.add(context + ": review - " + flag); }
            if (student.flags().isEmpty()) {
                for (PartResult part : student.parts()) {
                    if (part.status().isProblem()) {
                        warnings.add(context + ": review - " + part.part() + " " + part.status().label());
                    }
                }
            }
        }
        for (var entry : results.entrySet()) {
            if (!matched.contains(entry.getKey())) {
                warnings.add("Unmatched grading result: " + entry.getValue().username()
                        + "; no matching scoresheet row; excluded from this export. No row added.");
            }
        }
        if (matched.isEmpty()) { conflicts.add("No students matched; select the correct run and scoresheet"); }
        return new ExportPreview(run.runId(), template.source(), output, matched.size(), changes, warnings, conflicts);
    }

    // Inspect unrounded inputs because rounding can turn NaN into zero.
    private static String ineligible(StudentResult student, Set<String> expectedParts) {
        if (!valid(student.penalty()) || student.questions().isEmpty()) {
            return "invalid penalty or no graded questions";
        }
        Set<String> questions = new HashSet<>();
        Set<String> parts = new HashSet<>();
        double total = 0;
        double maximum = 0;
        for (QuestionResult question : student.questions()) {
            if (!questions.add(question.question()) || !valid(question.weight()) || question.parts().isEmpty()) {
                return "duplicate/incomplete question or invalid weight: " + question.question();
            }
            double awarded = 0;
            double max = 0;
            for (PartResult part : question.parts()) {
                if (!parts.add(part.part()) || !question.question().equals(part.question())) {
                    return "duplicate or misplaced part: " + part.part();
                }
                if (part.status() == GradeStatus.NOT_GRADED) { return part.part() + " has not been graded"; }
                // Existing runs store unknown maxima as zero plus this diagnostic, not a typed field.
                for (String remark : part.remarks()) {
                    if (remark.startsWith(UNKNOWN_MAX)) {
                        return part.part() + " has unknown maximum marks; configure its maximum and regrade";
                    }
                }
                if (!valid(part.awarded()) || !valid(part.maxMarks())
                        || part.awarded() > Math.max(part.maxMarks(), MarkMath.round(part.maxMarks())) + EPSILON) {
                    return "invalid awarded/maximum marks for " + part.part();
                }
                awarded += part.awarded(); max += part.maxMarks();
            }
            if (!valid(awarded * question.weight()) || !valid(max * question.weight())) {
                return "invalid weighted marks for " + question.question();
            }
            total += question.awarded(); maximum += question.maxMarks();
        }
        if (!parts.equals(expectedParts)) { return "question/part data is incomplete compared with other matched students"; }
        if (!valid(total) || !valid(maximum) || student.total() > student.maxTotal() + EPSILON) {
            return "invalid total or maximum marks";
        }
        return null;
    }

    private static boolean valid(double value) {
        return Double.isFinite(value) && value >= 0 && value < MAX_ROUNDABLE;
    }
}

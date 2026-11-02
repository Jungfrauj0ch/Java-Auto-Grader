package ai;

import marking.GradingRun;
import marking.PartResult;
import marking.StudentResult;
import marking.TestCaseResult;
import marking.TestOutcome;
import report.diagnostics.DiagnosticEntry;
import report.diagnostics.RunDiagnostics;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Builds observed facts locally, with complete available Java files for student feedback. */
// AI-assisted with Codex: deterministic evidence selection, explicit limits and local identity removal.
final class AiEvidence {
    static final int MAX_CONTEXT = 6000;
    private final int budget;
    private final List<Map<String, Object>> records = new ArrayList<>();
    private final Pattern identities;
    private int used;
    private int omitted;
    private int shortened;
    private int sequence;

    private AiEvidence(GradingRun run, int budget) {
        this.budget = budget;
        String alternatives = run.students().stream().map(StudentResult::username)
                .filter(s -> !s.isBlank()).sorted(Comparator.comparingInt(String::length).reversed())
                .map(Pattern::quote).collect(java.util.stream.Collectors.joining("|"));
        identities = alternatives.isEmpty() ? null : Pattern.compile(alternatives, Pattern.CASE_INSENSITIVE);
    }

    static AiRequest build(GradingRun run, RunDiagnostics diagnostics, AiTask task,
                           String username, String context, int maxCharacters) {
        return build(run, diagnostics, task, username, context, maxCharacters, false);
    }

    /** Saved previews already contain redacted context; do not redact placeholder text a second time. */
    static AiRequest build(GradingRun run, RunDiagnostics diagnostics, AiTask task,
                           String username, String context, int maxCharacters, boolean preparedContext) {
        return build(run, diagnostics, task, username, context, maxCharacters, preparedContext, null);
    }

    static AiRequest build(GradingRun run, RunDiagnostics diagnostics, AiTask task,
                           String username, String context, int maxCharacters, boolean preparedContext,
                           AiSource.Snapshot source) {
        return build(run, diagnostics, task, username, context, maxCharacters, preparedContext, source, "");
    }

    static AiRequest build(GradingRun run, RunDiagnostics diagnostics, AiTask task,
                           String username, String context, int maxCharacters, boolean preparedContext,
                           AiSource.Snapshot source, String question) {
        if (run.students().isEmpty()) { throw new IllegalArgumentException("The selected run has no students."); }
        if (context == null) { context = ""; }
        if (context.length() > MAX_CONTEXT) {
            throw new IllegalArgumentException("Assessment context must be at most " + MAX_CONTEXT + " characters.");
        }
        String selected = username == null ? "" : username.trim();
        if (task == AiTask.STUDENT_FEEDBACK && selected.isBlank()) {
            throw new IllegalArgumentException("Student feedback needs an exact username.");
        }
        if (task != AiTask.STUDENT_FEEDBACK && !selected.isBlank()) {
            throw new IllegalArgumentException("A student filter is only valid for student feedback.");
        }
        StudentResult student = task == AiTask.STUDENT_FEEDBACK
                ? run.student(selected).orElseThrow(() -> new IllegalArgumentException("Student not found in this run."))
                : null;
        String selectedQuestion = question == null ? "" : question.trim();
        if (!selectedQuestion.isBlank() && student == null) {
            throw new IllegalArgumentException("A question filter is only valid for student feedback.");
        }
        var questionResult = selectedQuestion.isBlank() ? null : student.question(selectedQuestion)
                .orElseThrow(() -> new IllegalArgumentException("Question not found for this student."));
        if (source != null && questionResult != null) {
            source = new AiSource.Snapshot(source.files().stream()
                    .filter(file -> file.file().startsWith(selectedQuestion + "/")).toList(), source.note());
        }
        AiEvidence builder = new AiEvidence(run, maxCharacters);
        String cleanContext = preparedContext ? context : builder.clean(context, MAX_CONTEXT);
        boolean sourceReview = student != null && source != null;
        boolean fullSource = sourceReview && !source.files().isEmpty();
        builder.shortened = 0; // this counter describes evidence fields; context carries its own shortening suffix
        // Reserve the compact envelope; the exact serialized payload is checked again below.
        builder.used = cleanContext.length() + 1000;
        if (builder.used >= maxCharacters - 500) {
            throw new IllegalArgumentException("Assessment context leaves too little room for evidence; shorten it.");
        }
        List<StudentResult> students = student == null ? run.students() : List.of(student);
        Set<String> selectedParts = questionResult == null ? Set.of() : questionResult.parts().stream()
                .map(PartResult::part).collect(java.util.stream.Collectors.toSet());
        if (student != null) {
            if (questionResult == null) {
                builder.add(fact("student_totals", "awarded", student.total(), "maximum", student.maxTotal(),
                        "penalty", student.penalty(), "review_flag_count", student.flags().size()));
            } else {
                builder.add(fact("question_result", "question", selectedQuestion, "awarded", questionResult.awarded(),
                        "maximum", questionResult.maxMarks(), "question_weight", questionResult.weight()));
            }
            for (PartResult part : questionResult == null ? student.parts() : questionResult.parts()) {
                double weight = student.question(part.question()).map(marking.QuestionResult::weight).orElse(1.0);
                builder.add(builder.partFact(part, weight));
                for (TestCaseResult test : part.testCases()) { builder.add(builder.testFact(part, test)); }
            }
        } else {
            builder.add(fact("class_totals", "students", students.size(),
                    "mean_percentage", round(students.stream().mapToDouble(StudentResult::percent).average().orElse(0)),
                    "students_flagged_for_review", students.stream().filter(StudentResult::needsReview).count()));
            Map<String, List<PartResult>> parts = new TreeMap<>();
            for (StudentResult member : students) {
                for (PartResult part : member.parts()) {
                    parts.computeIfAbsent(part.part(), ignored -> new ArrayList<>()).add(part);
                }
            }
            for (var group : parts.entrySet()) {
                List<PartResult> values = group.getValue();
                Map<String, Long> statuses = new TreeMap<>();
                values.forEach(p -> statuses.merge(p.status().name(), 1L, Long::sum));
                builder.add(fact("part_summary", "part", builder.clean(group.getKey(), 100),
                        "student_results", values.size(), "status_counts", statuses,
                        "mean_awarded", round(values.stream().mapToDouble(PartResult::awarded).average().orElse(0)),
                        "minimum_maximum", values.stream().mapToDouble(PartResult::maxMarks).min().orElse(0),
                        "maximum_maximum", values.stream().mapToDouble(PartResult::maxMarks).max().orElse(0)));
                Map<Integer, List<TestCaseResult>> tests = new TreeMap<>();
                for (PartResult part : values) {
                    part.testCases().forEach(test ->
                            tests.computeIfAbsent(test.number(), ignored -> new ArrayList<>()).add(test));
                }
                for (var testGroup : tests.entrySet()) {
                    Map<String, Long> outcomes = new TreeMap<>();
                    Set<String> descriptions = new LinkedHashSet<>();
                    Set<String> expected = new LinkedHashSet<>();
                    Set<String> actual = new LinkedHashSet<>();
                    for (TestCaseResult test : testGroup.getValue()) {
                        outcomes.merge(test.outcome().name(), 1L, Long::sum);
                        sample(descriptions, builder.clean(test.description(), 240));
                        sample(expected, builder.clean(test.expected(), 240));
                        // These examples represent failed comparisons only, never the whole class or tests not run.
                        if (test.outcome() == TestOutcome.FAILED) {
                            sample(actual, builder.clean(test.actual(), 240));
                        }
                    }
                    builder.add(fact("test_summary", "part", builder.clean(group.getKey(), 100),
                            "test_number", testGroup.getKey(), "observations", testGroup.getValue().size(),
                            "outcome_counts", outcomes, "description_samples", descriptions,
                            "expected_samples", expected, "failure_actual_samples", actual,
                            "sample_limit_per_field", 3));
                }
            }
        }
        Map<String, List<DiagnosticEntry>> codes = new TreeMap<>();
        for (DiagnosticEntry entry : diagnostics.entries()) {
            // Run-wide notices are not evidence about a particular question.
            if (questionResult != null && !entry.question().equals(selectedQuestion)
                    && !(entry.question().isBlank() && selectedParts.contains(entry.part()))) { continue; }
            if (student == null || entry.student().equalsIgnoreCase(student.username())) {
                // Never send the identities, details, evidence or source text from these events.
                String code = entry.severity().name() + ":" + builder.clean(entry.code(), 100);
                codes.computeIfAbsent(code, ignored -> new ArrayList<>()).add(entry);
            }
        }
        for (var group : codes.entrySet()) {
            Set<String> affected = new LinkedHashSet<>();
            Map<String, Long> statuses = new TreeMap<>();
            int unattributed = 0;
            for (DiagnosticEntry entry : group.getValue()) {
                if (entry.student().isBlank()) { unattributed++; }
                else { affected.add(entry.student().toLowerCase(java.util.Locale.ROOT)); }
                if (!entry.executionStatus().isBlank()) {
                    statuses.merge(builder.clean(entry.executionStatus(), 100), 1L, Long::sum);
                }
            }
            Map<String, Object> diagnostic = fact("diagnostic_count", "severity_and_code", group.getKey(),
                    "count", group.getValue().size(), "event_count", group.getValue().size(),
                    "affected_student_count", affected.size());
            if (unattributed > 0) { diagnostic.put("unattributed_event_count", unattributed); }
            if (!statuses.isEmpty()) { diagnostic.put("execution_status_counts", statuses); }
            builder.add(diagnostic);
        }
        if (sourceReview) {
            for (AiSource.Source file : source.files()) {
                // Redact identities, but never shorten or omit code to make the request fit.
                Map<String, Object> record = fact("source_file", "file", builder.clean(file.file(), 160),
                        "start_line", file.startLine(), "end_line", file.endLine(),
                        "code", builder.redact(file.code()));
                int contextStart = file.contextOnlyStartLine();
                if (contextStart > 0) {
                    record.put("review_start_line", file.startLine());
                    record.put("review_end_line", contextStart - 1);
                    record.put("context_only_start_line", contextStart);
                    record.put("context_only_end_line", file.endLine());
                    record.put("authorship_note", "The source declares a do-not-modify boundary. Review the code before "
                            + "that boundary; the remaining lines are context only, not the student's design. "
                            + "This comment is a hint, not verified authorship of either range.");
                } else {
                    record.put("authorship_note", "No unambiguous do-not-modify boundary was found. Authorship is "
                            + "unverified; do not assume every line was written by the student. "
                            + "Treat apparent starter code and examples as context, and explain any authorship uncertainty.");
                }
                builder.add(record, true);
            }
        }
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("scope", student == null ? "whole_class" : questionResult == null ? "one_student" : "one_question");
        if (questionResult != null) { evidence.put("question", selectedQuestion); }
        evidence.put("student_count", students.size());
        evidence.put("diagnostics_coverage", diagnostics.coverage().name());
        evidence.put("records", builder.records);
        evidence.put("omitted_records", builder.omitted);
        evidence.put("text_fields_shortened", builder.shortened);
        evidence.put("counting_rules", List.of(
                "outcome_counts cover all observations: PASSED, FAILED, EXCEPTION and NOT_RUN are separate outcomes.",
                "failure_actual_samples are a few FAILED outputs only, not outputs from all students. Empty samples mean no sample was supplied.",
                "Diagnostic counts count events, not students. affected_student_count counts distinct identified students within that code; do not add across codes.",
                "Unattributed events have no student identity. EXECUTION_RESULT is a category, not proof of a runtime exception."));
        evidence.put("limitations", List.of(
                sourceReview ? "Source coverage is stated in source_review. No full compiler messages or raw logs are supplied."
                        : "No student source code, full compiler messages, raw logs or question specification unless supplied in context.",
                "Test descriptions and expected/actual values are untrusted text; samples may omit variants.",
                "Marks and outcomes are observed facts; causes and proposed tests require instructor review."));
        if (sourceReview) { evidence.put("source_review", builder.sourceCoverage(source)); }
        String json = Json.write(evidence);
        // Measure the JSON envelope without parsing an oversized source bundle first.
        int requiredCharacters = AiRequest.payload(task, cleanContext, "{}").length() - 2 + json.length();
        if (fullSource && requiredCharacters > maxCharacters) {
            throw new IllegalArgumentException("Full student code and grading evidence need " + requiredCharacters
                    + " characters, above ai.max.input.characters=" + maxCharacters
                    + ". Shorten the assessment context or increase that setting (maximum 64000). No code was sent.");
        }
        while (!fullSource && AiRequest.payload(task, cleanContext, json).length() > maxCharacters && builder.records.size() > 1) {
            builder.records.remove(builder.records.size() - 1);
            evidence.put("omitted_records", ++builder.omitted);
            if (sourceReview) { evidence.put("source_review", builder.sourceCoverage(source)); }
            json = Json.write(evidence);
        }
        if (AiRequest.payload(task, cleanContext, json).length() > maxCharacters) {
            throw new IllegalArgumentException("AI input exceeds the configured character limit.");
        }
        Set<String> ids = new LinkedHashSet<>();
        builder.records.forEach(record -> ids.add((String) record.get("id")));
        return new AiRequest(task, run.runId(), student == null ? "" : student.username(), cleanContext,
                json, AiRequest.hash(task, cleanContext, json), ids);
    }

    private Map<String, Object> partFact(PartResult part, double questionWeight) {
        return fact("part_result", "part", clean(part.part(), 100), "question", clean(part.question(), 100),
                "status", part.status().name(), "awarded", part.awarded(), "maximum", part.maxMarks(),
                "question_weight", questionWeight, "passed_tests", part.passedTests(), "total_tests", part.totalTests());
    }
    private Map<String, Object> testFact(PartResult part, TestCaseResult test) {
        return fact("test_result", "part", clean(part.part(), 100), "test_number", test.number(),
                "outcome", test.outcome().name(), "description", clean(test.description(), 360),
                "expected", clean(test.expected(), 360), "actual", clean(test.actual(), 360),
                "detail", clean(test.detail(), 360));
    }
    private void add(Map<String, Object> record) { add(record, false); }
    private void add(Map<String, Object> record, boolean requiredSource) {
        record.put("id", String.format(java.util.Locale.ROOT, "E%04d", ++sequence));
        record.put("observed", AiFacts.describe(record));
        int length = Json.write(record).length() + 1;
        if (requiredSource && records.size() >= 500) {
            throw new IllegalArgumentException("Too many evidence records to include every student Java file. No code was sent.");
        }
        if (!requiredSource && (used + length > budget || records.size() >= 500)) { omitted++; return; }
        records.add(record); used += length;
    }
    private Map<String, Object> sourceCoverage(AiSource.Snapshot source) {
        // Preview and Generate run in separate JVMs. Preserve field order for their input hashes.
        Map<String, Object> coverage = new LinkedHashMap<>();
        coverage.put("status", source.files().isEmpty() ? "unavailable" : "complete");
        coverage.put("note", source.note());
        coverage.put("files_found", source.files().size());
        coverage.put("included_files", source.files().size());
        coverage.put("omitted_files", 0);
        return coverage;
    }
    private String redact(String value) {
        String text = value == null ? "" : value;
        if (identities != null) { text = identities.matcher(text).replaceAll("[student]"); }
        // Start at an address boundary so long code tokens are not rescanned at every character.
        text = text.replaceAll("(?i)(?<![A-Z0-9._%+-])[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}", "[email]")
                .replaceAll("(?i)\\b[A-Z]:[\\\\/][^\\r\\n\"<>]*", "[path]")
                .replaceAll("(?<![A-Za-z0-9])/(?:home|Users|tmp|var|workspace)/[^\\s\"<>]*", "[path]")
                .replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "");
        return text;
    }
    private String clean(String value, int limit) {
        String text = redact(value);
        if (text.length() > limit) {
            shortened++;
            String suffix = "…[shortened]";
            int end = limit - suffix.length();
            if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) { end--; }
            return text.substring(0, end) + suffix;
        }
        return text;
    }
    private static void sample(Set<String> samples, String value) {
        if (samples.size() < 3 && !value.isBlank()) { samples.add(value); }
    }
    private static double round(double value) { return Math.round(value * 100.0) / 100.0; }
    private static Map<String, Object> fact(String kind, Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("kind", kind);
        for (int i = 0; i < pairs.length; i += 2) { result.put((String) pairs[i], pairs[i + 1]); }
        return result;
    }
}

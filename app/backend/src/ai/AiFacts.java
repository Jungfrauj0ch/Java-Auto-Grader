package ai;

import java.util.List;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.StringJoiner;

/** Plain factual summaries computed from saved counts, independently of the AI's interpretation. */
final class AiFacts {
    private AiFacts() { }

    /** Focus on failed results; current student reviews may also improve submitted source. */
    static Set<String> reviewEvidenceIds(AiRequest request) {
        Set<String> ids = new LinkedHashSet<>();
        Map<String, Object> evidence = Json.object(Json.read(request.evidenceJson()));
        for (Object row : Json.array(evidence.get("records"))) {
            Map<String, Object> record = Json.object(row);
            boolean studentSource = AiReport.usesSourceReview(request.promptVersion())
                    && request.task() == AiTask.STUDENT_FEEDBACK && isSource(record, request.promptVersion());
            if (needsReview(record) || studentSource) { ids.add(Json.string(record.get("id"))); }
        }
        return ids;
    }

    static Set<String> sourceEvidenceIds(AiRequest request) {
        Set<String> ids = new LinkedHashSet<>();
        Map<String, Object> evidence = Json.object(Json.read(request.evidenceJson()));
        for (Object row : Json.array(evidence.get("records"))) {
            Map<String, Object> record = Json.object(row);
            if (isSource(record, request.promptVersion())) { ids.add(Json.string(record.get("id"))); }
        }
        return ids;
    }

    private static boolean isSource(Map<String, Object> record, String promptVersion) {
        String kind = AiReport.usesFullSourceReview(promptVersion) ? "source_file" : "source_excerpt";
        return kind.equals(record.get("kind"))
                && record.get("code") instanceof String code && !code.isBlank()
                && !emptyReviewRange(record);
    }

    private static boolean emptyReviewRange(Map<String, Object> record) {
        return record.get("review_start_line") instanceof Number start
                && record.get("review_end_line") instanceof Number end
                && end.doubleValue() < start.doubleValue();
    }

    static boolean needsReview(Map<String, Object> record) {
        Set<String> partProblems = Set.of("PARTIAL", "ZERO", "TIMEOUT", "RUNTIME_ERROR", "COMPILE_ERROR", "MISSING", "NOT_GRADED");
        Set<String> testProblems = Set.of("FAILED", "EXCEPTION", "NOT_RUN");
        return switch (String.valueOf(record.get("kind"))) {
            case "part_result" -> partProblems.contains(String.valueOf(record.get("status")));
            case "test_result" -> testProblems.contains(String.valueOf(record.get("outcome")));
            case "part_summary" -> hasCount(record.get("status_counts"), partProblems);
            case "test_summary" -> hasCount(record.get("outcome_counts"), testProblems);
            default -> false;
        };
    }

    private static boolean hasCount(Object value, Set<String> problems) {
        Map<String, Object> counts = Json.object(value);
        return problems.stream().anyMatch(key -> counts.get(key) instanceof Number count && count.doubleValue() > 0);
    }

    static String summary(AiRequest request) {
        Map<String, Object> evidence = Json.object(Json.read(request.evidenceJson()));
        StringBuilder text = new StringBuilder();
        if (AiReport.usesQuestionReview(request.promptVersion()) && !request.question().isBlank()) {
            text.append("Review scope: ").append(request.question()).append(" only.\n");
        }
        text.append("Diagnostics coverage: ").append(evidence.getOrDefault("diagnostics_coverage", "UNAVAILABLE"))
                .append(". Counts below describe the retained evidence only.\n");
        for (Object row : Json.array(evidence.get("records"))) {
            Map<String, Object> record = Json.object(row);
            String description = describe(record);
            if (!description.isEmpty()) {
                text.append("[").append(record.get("id")).append("] ").append(description).append('\n');
            }
        }
        text.append("Omitted evidence records: ").append(evidence.getOrDefault("omitted_records", 0))
                .append("; shortened text fields: ").append(evidence.getOrDefault("text_fields_shortened", 0))
                .append(". Missing evidence is not evidence of success or failure.\n");
        return text.toString();
    }

    /** Attach the cited records to a check without letting the AI rewrite or combine their counts. */
    static String observations(AiRequest request, List<String> evidenceIds) {
        Map<String, Object> evidence = Json.object(Json.read(request.evidenceJson()));
        StringJoiner text = new StringJoiner("\n");
        for (String id : evidenceIds) {
            Map<String, Object> record = Json.array(evidence.get("records")).stream().map(Json::object)
                    .filter(row -> id.equals(row.get("id"))).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Unknown evidence reference."));
            // Recalculate from saved fields, rather than copying the cached 'observed' string.
            String description = describe(record);
            if (description.isEmpty()) { throw new IllegalArgumentException("Unsupported evidence record."); }
            text.add("[" + id + "] " + description);
        }
        return text.toString();
    }

    /** Only known count/status fields are rendered; model prose, sample output and raw logs are excluded. */
    static String describe(Map<String, Object> record) {
        return switch (String.valueOf(record.get("kind"))) {
            case "class_totals" -> record.get("students") + " students; mean " + record.get("mean_percentage")
                    + "%; " + record.get("students_flagged_for_review") + " flagged for review.";
            case "student_totals" -> "Student total: " + record.get("awarded") + "/" + record.get("maximum")
                    + "; penalty " + record.get("penalty") + "; review flags " + record.get("review_flag_count") + ".";
            case "question_result" -> record.get("question") + " total: " + record.get("awarded") + "/"
                    + record.get("maximum") + "; question weight " + record.get("question_weight") + ".";
            case "part_summary" -> record.get("part") + ": " + record.get("student_results")
                    + " student results; " + counts(Json.object(record.get("status_counts"))) + ".";
            case "test_summary" -> record.get("part") + " test " + record.get("test_number") + ": "
                    + outcomes(Json.object(record.get("outcome_counts"))) + " ("
                    + record.get("observations") + " observations).";
            case "part_result" -> record.get("part") + ": " + record.get("status") + "; awarded "
                    + record.get("awarded") + "/" + record.get("maximum") + "; " + record.get("passed_tests")
                    + "/" + record.get("total_tests") + " tests passed; question weight " + record.get("question_weight") + ".";
            case "test_result" -> record.get("part") + " test " + record.get("test_number") + ": "
                    + record.get("outcome") + ".";
            case "diagnostic_count" -> diagnostic(record);
            case "source_excerpt" -> record.get("file") + ": source excerpt, lines "
                    + record.get("start_line") + "-" + record.get("end_line") + ".";
            case "source_file" -> record.get("file") + ": complete source file, lines "
                    + record.get("start_line") + "-" + record.get("end_line") + "."
                    + sourceRanges(record);
            default -> "";
        };
    }

    private static String sourceRanges(Map<String, Object> record) {
        if (!record.containsKey("context_only_start_line")) { return ""; }
        String review = emptyReviewRange(record) ? " No review range before the declared boundary"
                : " Declared review range: lines " + record.get("review_start_line") + "-" + record.get("review_end_line");
        return review + "; context only: lines " + record.get("context_only_start_line") + "-" + record.get("context_only_end_line")
                + ". The boundary is a source-comment hint, not verified authorship.";
    }

    private static String outcomes(Map<String, Object> counts) {
        StringJoiner text = new StringJoiner(", ");
        text.add(counts.getOrDefault("PASSED", 0) + " passed");
        text.add(counts.getOrDefault("FAILED", 0) + " failed");
        text.add(counts.getOrDefault("NOT_RUN", 0) + " not run");
        text.add(counts.getOrDefault("EXCEPTION", 0) + " exceptions");
        return text.toString();
    }

    private static String diagnostic(Map<String, Object> record) {
        String text = record.get("severity_and_code") + ": "
                + record.getOrDefault("event_count", record.get("count")) + " events";
        if (record.containsKey("affected_student_count")) {
            text += "; " + record.get("affected_student_count") + " distinct students identified";
        }
        if (record.containsKey("unattributed_event_count")) {
            text += "; " + record.get("unattributed_event_count") + " unattributed events";
        }
        if (record.containsKey("execution_status_counts")) {
            Map<String, Object> statuses = Json.object(record.get("execution_status_counts"));
            if (!statuses.isEmpty()) { text += "; execution statuses: " + counts(statuses); }
        }
        return text + ".";
    }

    private static String counts(Map<String, Object> counts) {
        StringJoiner text = new StringJoiner(", ");
        counts.forEach((status, count) -> text.add(count + " " + status));
        return text.toString();
    }
}

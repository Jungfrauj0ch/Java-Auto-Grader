package ai;

import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/** Plain factual summaries computed from saved counts, independently of the AI's interpretation. */
final class AiFacts {
    private AiFacts() { }

    static String summary(AiRequest request) {
        Map<String, Object> evidence = Json.object(Json.read(request.evidenceJson()));
        StringBuilder text = new StringBuilder();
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
            default -> "";
        };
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

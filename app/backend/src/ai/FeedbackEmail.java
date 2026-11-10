package ai;

import marking.GradingRun;
import marking.PartResult;
import marking.StudentResult;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

/** Builds a professor-reviewed email draft from selected saved feedback; it never sends mail. */
public final class FeedbackEmail {
    private FeedbackEmail() { }

    public record Note(String id, String runId, String student, String label, String advice, Instant generatedAt) { }

    /** Read advice and question labels from the same validated saved report and evidence. */
    public static List<Note> notes(Path file, GradingRun run) throws IOException {
        AiReportStore.SavedReport saved = AiReportStore.load(file);
        AiReport report = saved.report();
        if (!report.runId().equals(run.runId())) {
            throw new IOException("This AI report belongs to a different grading run.");
        }
        if (report.task() != AiTask.STUDENT_FEEDBACK) { return List.of(); }
        StudentResult student = run.student(report.student())
                .orElseThrow(() -> new IOException("The report's student is not in this grading run."));
        Map<String, Map<String, Object>> records = new LinkedHashMap<>();
        var evidence = Json.object(Json.read(saved.request().evidenceJson()));
        for (Object value : Json.array(evidence.get("records"))) {
            var record = Json.object(value);
            records.put(Json.string(record.get("id")), record);
        }
        List<Note> notes = new ArrayList<>();
        for (int index = 0; index < report.findings().size(); index++) {
            AiReport.Finding finding = report.findings().get(index);
            if (finding.nextStep().isBlank()) { continue; }
            String id = file.toAbsolutePath().normalize() + "#" + index;
            notes.add(new Note(id, run.runId(), student.username(),
                    label(finding, report.question(), records, student), finding.nextStep(), report.generatedAt()));
        }
        return List.copyOf(notes);
    }

    /** Structured references identify the part; model prose is never used to guess it. */
    private static String label(AiReport.Finding finding, String reviewQuestion,
                                Map<String, Map<String, Object>> records, StudentResult student) {
        Set<String> labels = new LinkedHashSet<>();
        Set<String> questions = new LinkedHashSet<>();
        Set<String> coveredQuestions = new HashSet<>();
        for (String id : finding.evidenceIds()) {
            Map<String, Object> record = records.get(id);
            if (record == null) { continue; } // Older reports may have no usable part reference.
            String partName = string(record.get("part"));
            PartResult part = student.part(partName).orElse(null);
            if (part == null && Set.of("source_file", "source_excerpt").contains(string(record.get("kind")))) {
                String source = string(record.get("file")).replace('\\', '/');
                // Only exact known question/part filenames identify a part. Helpers fall back to the question.
                part = student.parts().stream()
                        .filter(candidate -> source.equals(candidate.question() + "/" + candidate.part() + ".java"))
                        .findFirst().orElse(null);
            }
            if (part != null) {
                labels.add(part.part().matches(Pattern.quote(part.question()) + "[A-Za-z]*")
                        ? part.part() : part.question() + " / " + part.part());
                coveredQuestions.add(part.question());
            }
            String question = string(record.get("question"));
            if (student.question(question).isPresent()) { questions.add(question); }
        }
        questions.removeAll(coveredQuestions);
        labels.addAll(questions);
        if (labels.isEmpty() && student.question(reviewQuestion).isPresent()) { labels.add(reviewQuestion); }
        return labels.isEmpty() ? "General feedback" : String.join(", ", labels);
    }

    private static String string(Object value) { return value instanceof String text ? text : ""; }

    /** Only explicitly selected notes from one student's run belong in the draft. */
    public static String body(String runId, String student, List<Note> selected) {
        if (selected.isEmpty()) { throw new IllegalArgumentException("Select at least one feedback note."); }
        Set<String> included = new HashSet<>();
        StringJoiner message = new StringJoiner("\n\n");
        for (Note note : selected) {
            if (!note.runId().equals(runId) || !note.student().equals(student)) {
                throw new IllegalArgumentException("An email can contain feedback for only one student and grading run.");
            }
            if (included.add(note.id())) { message.add(note.label() + "\n" + note.advice()); }
        }
        return message.toString();
    }

    /** A mailto link opens the user's email app; all values are encoded to stay within their fields. */
    public static String mailto(String recipient, String subject, String body) {
        String address = recipient.trim();
        if (!address.matches("[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,63}")) {
            throw new IllegalArgumentException("Enter one valid student email address.");
        }
        if (subject.isBlank() || subject.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Enter a subject without line breaks.");
        }
        if (body.isBlank()) { throw new IllegalArgumentException("The email message is empty."); }
        return "mailto:" + encode(address).replace("%40", "@")
                + "?subject=" + encode(subject) + "&body=" + encode(body);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}

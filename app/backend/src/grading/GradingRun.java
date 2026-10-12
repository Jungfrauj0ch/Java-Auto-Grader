package grading;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * One grading session: every student's result plus where the submissions came from.
 *
 * @param runId     sortable identifier, e.g. {@code 20261011-213000}
 * @param createdAt when grading finished
 * @param source    description of the input, usually the submissions folder
 * @param students  results sorted by username
 */
public record GradingRun(String runId, LocalDateTime createdAt, String source, List<StudentResult> students) {

    private static final DateTimeFormatter RUN_ID = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    public GradingRun {
        List<StudentResult> sorted = new ArrayList<>(students);
        sorted.sort(Comparator.comparing(StudentResult::username));
        students = List.copyOf(sorted);
    }

    public static GradingRun create(String source, List<StudentResult> students) {
        LocalDateTime now = LocalDateTime.now().withNano(0);
        return new GradingRun(now.format(RUN_ID), now, source, students);
    }

    public Optional<StudentResult> student(String username) {
        return students.stream().filter(s -> s.username().equalsIgnoreCase(username)).findFirst();
    }

    /** Sections present in this run, sorted by name. */
    public List<String> sections() {
        Set<String> sections = new LinkedHashSet<>();
        students.stream().map(StudentResult::section).sorted().forEach(sections::add);
        return List.copyOf(sections);
    }

    /** Question names in marking order, taken from the first student. */
    public List<String> questions() {
        return students.isEmpty() ? List.of()
                : students.get(0).questions().stream().map(QuestionResult::question).toList();
    }

    /** Part names in marking order, taken from the first student. */
    public List<String> parts() {
        return students.isEmpty() ? List.of()
                : students.get(0).parts().stream().map(PartResult::part).toList();
    }
}

package grading;

import java.util.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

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
        sorted.sort(new Comparator<StudentResult>() {
            @Override
            public int compare(StudentResult first, StudentResult second) {
                return first.username().compareTo(second.username());
            }
        });
        students = List.copyOf(sorted);
    }

    public static GradingRun create(String source, List<StudentResult> students) {
        LocalDateTime now = LocalDateTime.now().withNano(0);
        return new GradingRun(now.format(RUN_ID), now, source, students);
    }

    public Optional<StudentResult> student(String username) {
        for (StudentResult student : students) {
            if (student.username().equalsIgnoreCase(username)) {
                return Optional.of(student);
            }
        }
        return Optional.empty();
    }

    /** Sections present in this run, sorted by name. */
    public List<String> sections() {
        Set<String> sections = new TreeSet<>();
        for (StudentResult student : students) {
            sections.add(student.section());
        }
        return List.copyOf(sections);
    }

    /** Question names in marking order, taken from the first student. */
    public List<String> questions() {
        List<String> names = new ArrayList<>();
        if (!students.isEmpty()) {
            for (QuestionResult question : students.get(0).questions()) {
                names.add(question.question());
            }
        }
        return List.copyOf(names);
    }

    /** Part names in marking order, taken from the first student. */
    public List<String> parts() {
        List<String> names = new ArrayList<>();
        if (!students.isEmpty()) {
            for (PartResult part : students.get(0).parts()) {
                names.add(part.part());
            }
        }
        return List.copyOf(names);
    }
}

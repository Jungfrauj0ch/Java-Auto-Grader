package rbac;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import csv.CsvCodec;

/**
 * The course sections known to the system, read from {@code sections.csv}
 * ({@code section,course,title}; rows whose first cell starts with {@code #} are comments).
 * Section ids must match the section names the roster assigns to students, because
 * saved runs record each student's section by that name.
 */
public final class SectionDirectory {

    private final List<CourseSection> sections;
    private final Map<String, CourseSection> byId;

    private SectionDirectory(List<CourseSection> sections) {
        Map<String, CourseSection> index = new LinkedHashMap<>();
        for (CourseSection section : sections) {
            if (index.putIfAbsent(section.id().toLowerCase(Locale.ROOT), section) != null) {
                throw new IllegalArgumentException("Duplicate section id '" + section.id() + "'");
            }
        }
        this.sections = List.copyOf(sections);
        this.byId = Map.copyOf(index);
    }

    public static SectionDirectory of(List<CourseSection> sections) {
        return new SectionDirectory(sections);
    }

    public static SectionDirectory load(Path file) throws IOException {
        if (file == null || !Files.isRegularFile(file)) {
            throw new IOException("Sections file not found: " + (file == null ? "(not configured)" : file.toAbsolutePath()));
        }
        List<CourseSection> sections = new ArrayList<>();
        List<List<String>> rows = CsvCodec.read(file);
        for (int i = 0; i < rows.size(); i++) {
            List<String> row = rows.get(i);
            String first = row.isEmpty() ? "" : row.get(0).trim();
            if (first.isEmpty() || first.startsWith("#") || (sections.isEmpty() && first.equalsIgnoreCase("section"))) {
                continue; // blank line, comment, or the header row before any data
            }
            try {
                sections.add(new CourseSection(first, cell(row, 1), cell(row, 2)));
            } catch (IllegalArgumentException e) {
                throw new IOException(file.getFileName() + " line " + (i + 1) + ": " + e.getMessage(), e);
            }
        }
        try {
            return new SectionDirectory(sections);
        } catch (IllegalArgumentException e) {
            throw new IOException(file.getFileName() + ": " + e.getMessage(), e);
        }
    }

    public List<CourseSection> all() {
        return sections;
    }

    public Optional<CourseSection> find(String id) {
        return id == null ? Optional.empty() : Optional.ofNullable(byId.get(id.trim().toLowerCase(Locale.ROOT)));
    }

    public boolean contains(String id) {
        return find(id).isPresent();
    }

    /** Courses in first-seen order, each with its sections. */
    public Map<String, List<CourseSection>> byCourse() {
        Map<String, List<CourseSection>> courses = new LinkedHashMap<>();
        sections.forEach(s -> courses.computeIfAbsent(s.course(), c -> new ArrayList<>()).add(s));
        courses.replaceAll((course, list) -> List.copyOf(list));
        return courses;
    }

    private static String cell(List<String> row, int index) {
        return index < row.size() ? row.get(index) : "";
    }
}

package rbac;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One class section of a course, e.g. IS442 section G1.
 *
 * @param id     section id exactly as the roster assigns it to students (e.g. {@code G1});
 *               unique across the catalogue, compared ignoring case
 * @param course course code the section belongs to (e.g. {@code IS442})
 * @param title  human-readable label, e.g. "G1 - Tuesday 12:00"
 */
public record CourseSection(String id, String course, String title) {

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,31}");

    public CourseSection {
        Objects.requireNonNull(id, "id");
        id = id.trim();
        if (!ID.matcher(id).matches()) {
            throw new IllegalArgumentException("Invalid section id '" + id + "'");
        }
        course = course == null || course.isBlank() ? "" : course.trim();
        title = title == null || title.isBlank() ? id : title.trim();
    }
}

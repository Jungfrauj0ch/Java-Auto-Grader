package rbac;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * What kind of user someone is. Each role carries a default permission set;
 * which sections those permissions cover is decided per user (see {@link User}).
 *
 * <ul>
 *   <li>{@link #ADMIN} - every section, plus user management and the audit log</li>
 *   <li>{@link #PROFESSOR} - the sections they teach ({@code *} for a course coordinator); can grade and export</li>
 *   <li>{@link #TA} - only the sections they are assigned; read-only plus a scoped marks export</li>
 *   <li>{@link #STUDENT} - only their own result</li>
 * </ul>
 */
public enum Role {
    ADMIN("Administrator", EnumSet.allOf(Permission.class)),
    PROFESSOR("Professor", EnumSet.of(
            Permission.VIEW_RUNS, Permission.VIEW_CLASS_RESULTS, Permission.VIEW_ANALYTICS,
            Permission.VIEW_TEST_DETAILS, Permission.VIEW_DIAGNOSTICS, Permission.VIEW_DIAGNOSTIC_EVIDENCE,
            Permission.EXPORT_MARKS, Permission.EXPORT_COURSE_SCORESHEET, Permission.RUN_GRADING,
            Permission.CANCEL_GRADING, Permission.CHANGE_INPUTS, Permission.VIEW_SECTIONS)),
    TA("Teaching assistant", EnumSet.of(
            Permission.VIEW_RUNS, Permission.VIEW_CLASS_RESULTS, Permission.VIEW_ANALYTICS,
            Permission.VIEW_TEST_DETAILS, Permission.VIEW_DIAGNOSTICS, Permission.EXPORT_MARKS,
            Permission.VIEW_SECTIONS)),
    STUDENT("Student", EnumSet.of(Permission.VIEW_RUNS, Permission.VIEW_OWN_RESULT, Permission.VIEW_SECTIONS));

    private final String label;
    private final Set<Permission> permissions;

    Role(String label, Set<Permission> permissions) {
        this.label = label;
        this.permissions = Collections.unmodifiableSet(EnumSet.copyOf(permissions));
    }

    public String label() {
        return label;
    }

    /** Default permissions for the role. */
    public Set<Permission> permissions() {
        return permissions;
    }

    /** Parses "admin", "professor", "ta", "teaching-assistant", "student" in any case. */
    public static Role parse(String text) {
        String key = text == null ? "" : text.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        if (key.equals("TEACHING_ASSISTANT")) {
            return TA;
        }
        try {
            return Role.valueOf(key);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown role '" + text + "' (use admin, professor, ta or student)");
        }
    }
}

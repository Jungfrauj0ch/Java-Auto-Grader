package rbac;

/**
 * Something a signed-in user may do. Roles grant sets of permissions; section
 * scope (see {@link AccessPolicy#scopeOf}) then limits which students they apply to.
 */
public enum Permission {
    VIEW_RUNS("View saved grading runs"),
    VIEW_CLASS_RESULTS("View marks of students in their sections"),
    VIEW_OWN_RESULT("View their own marks"),
    VIEW_ANALYTICS("View class analytics for their sections"),
    VIEW_TEST_DETAILS("See expected/actual values and raw tester output"),
    VIEW_DIAGNOSTICS("View run diagnostics for their sections"),
    VIEW_DIAGNOSTIC_EVIDENCE("Open diagnostic evidence (stdout, stderr, compiler output)"),
    EXPORT_MARKS("Export the marks sheet for their sections"),
    EXPORT_COURSE_SCORESHEET("Export the official course scoresheet"),
    RUN_GRADING("Start a grading run"),
    CANCEL_GRADING("Cancel a running grading job"),
    CHANGE_INPUTS("Change submission, tester and config locations"),
    VIEW_SECTIONS("View course sections and their teaching staff"),
    MANAGE_USERS("Create users, change roles and section assignments"),
    VIEW_AUDIT_LOG("View the access audit log");

    private final String description;

    Permission(String description) {
        this.description = description;
    }

    public String description() {
        return description;
    }
}

package rbac;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import grading.GradingRun;
import grading.Roster;
import grading.StudentResult;
import report.diagnostics.DiagnosticEntry;
import report.diagnostics.RunDiagnostics;

/**
 * The single source of truth for "may this user do this, for these students?" Used by the web
 * server, the Swing GUI and the CLI so every interface enforces the same rules.
 *
 * <p>Two checks combine: the user's role must grant the {@link Permission}, and the data must be
 * inside the user's {@link AccessScope}. Scoping works on the frozen section stored with each
 * student in a saved run. Students the roster left {@code Unassigned} are visible only to users
 * who cover every section. Deactivated users can do nothing.
 */
public final class AccessPolicy {

    private final Map<Role, Set<Permission>> grants;

    /** A policy with custom role grants, e.g. to give TAs course-scoresheet export. */
    public AccessPolicy(Map<Role, Set<Permission>> grants) {
        Map<Role, Set<Permission>> copy = new EnumMap<>(Role.class);
        for (Role role : Role.values()) {
            Set<Permission> granted = grants.get(role);
            copy.put(role, granted == null || granted.isEmpty()
                    ? Collections.unmodifiableSet(EnumSet.noneOf(Permission.class))
                    : Collections.unmodifiableSet(EnumSet.copyOf(granted)));
        }
        this.grants = Collections.unmodifiableMap(copy);
    }

    /** The default grants from {@link Role#permissions()}. */
    public static AccessPolicy standard() {
        Map<Role, Set<Permission>> grants = new EnumMap<>(Role.class);
        for (Role role : Role.values()) {
            grants.put(role, role.permissions());
        }
        return new AccessPolicy(grants);
    }

    // ------------------------------------------------------------- permissions

    public boolean can(User user, Permission permission) {
        return user != null && user.active() && grants.get(user.role()).contains(permission);
    }

    public void require(User user, Permission permission) {
        if (!can(user, permission)) {
            throw new AccessDeniedException(permission, (user == null ? "Not signed in" : user.role().label())
                    + " cannot " + permission.description().toLowerCase(Locale.ROOT));
        }
    }

    /** Every permission the user currently holds, in declaration order. */
    public Set<Permission> permissionsOf(User user) {
        if (user == null || !user.active()) {
            return Collections.unmodifiableSet(EnumSet.noneOf(Permission.class));
        }
        return grants.get(user.role());
    }

    // ------------------------------------------------------------------- scope

    public AccessScope scopeOf(User user) {
        if (user == null || !user.active()) {
            return new AccessScope(false, Set.of(), "");
        }
        if (user.role() == Role.STUDENT) {
            return new AccessScope(false, Set.of(), user.username());
        }
        return new AccessScope(user.allSections(), user.sections(), "");
    }

    /** True when the section (as saved with a student) is inside the user's scope. */
    public boolean sectionAllowed(User user, String section) {
        AccessScope scope = scopeOf(user);
        if (scope.selfOnly() || section == null) {
            return false;
        }
        if (scope.allSections()) {
            return true;
        }
        if (section.equalsIgnoreCase(Roster.UNASSIGNED)) {
            return false;
        }
        return scope.sections().stream().anyMatch(s -> s.equalsIgnoreCase(section.trim()));
    }

    public void requireSection(User user, String section) {
        if (!sectionAllowed(user, section)) {
            throw new AccessDeniedException(null, "Section '" + section + "' is outside your access");
        }
    }

    /** True when the user may see this student's row at all (class view or their own). */
    public boolean canSeeStudent(User user, StudentResult student) {
        if (user == null || !user.active() || student == null) {
            return false;
        }
        AccessScope scope = scopeOf(user);
        if (scope.selfOnly()) {
            return can(user, Permission.VIEW_OWN_RESULT) && isSameStudent(student.username(), scope.selfLogin());
        }
        return sectionAllowed(user, student.section());
    }

    /** A copy of the run holding only the students the user may see. */
    public GradingRun scope(User user, GradingRun run) {
        List<StudentResult> visible = run.students().stream().filter(s -> canSeeStudent(user, s)).toList();
        return new GradingRun(run.runId(), run.createdAt(), run.source(), visible);
    }

    /** Sections present in the run that the user may look at, sorted. */
    public List<String> visibleSections(User user, GradingRun run) {
        return run.sections().stream().filter(s -> sectionAllowed(user, s)).toList();
    }

    /** Catalogue sections the user teaches or covers (a student sees their own section, if known). */
    public List<CourseSection> visibleCatalog(User user, SectionDirectory directory, GradingRun latestRun) {
        AccessScope scope = scopeOf(user);
        if (scope.selfOnly()) {
            Set<String> own = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            if (latestRun != null) {
                latestRun.students().stream().filter(s -> isSameStudent(s.username(), scope.selfLogin()))
                        .map(StudentResult::section).forEach(own::add);
            }
            return directory.all().stream().filter(s -> own.contains(s.id())).toList();
        }
        return directory.all().stream().filter(s -> sectionAllowed(user, s.id())).toList();
    }

    /**
     * A copy of the diagnostics keeping only entries about students in {@code scopedRun}. Batch-level
     * entries (no student) are kept only for users covering every section.
     */
    public RunDiagnostics scope(User user, RunDiagnostics report, GradingRun scopedRun) {
        boolean all = scopeOf(user).allSections();
        Set<String> students = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        scopedRun.students().forEach(s -> students.add(s.username()));
        List<DiagnosticEntry> kept = report.entries().stream()
                .filter(e -> e.student().isBlank() ? all : students.contains(e.student()))
                .toList();
        return new RunDiagnostics(report.attemptId(), report.runId(), report.outcome(), report.coverage(),
                report.startedAt(), report.finishedAt(), report.source(), kept);
    }

    // ---------------------------------------------------------------- identity

    /**
     * True when a username saved in a run belongs to a login. Saved names can carry a term prefix
     * ({@code 2023-2024-chee.teo.2022}); the comparison ignores it and letter case, matching the
     * rule the scoresheet export uses.
     */
    public static boolean isSameStudent(String savedUsername, String login) {
        if (savedUsername == null || login == null || login.isBlank()) {
            return false;
        }
        return key(savedUsername).equals(key(login));
    }

    private static String key(String value) {
        return value.trim().toLowerCase(Locale.ROOT).replaceFirst("^\\d{4}-\\d{4}-", "");
    }
}

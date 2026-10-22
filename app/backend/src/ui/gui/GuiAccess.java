package ui.gui;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;

import grading.GradingRun;
import rbac.AccessPolicy;
import rbac.AccessScope;
import rbac.Permission;
import rbac.Role;
import rbac.User;
import report.diagnostics.DiagnosticEntry;
import report.diagnostics.RunDiagnostics;

/**
 * What the person at the desktop may do in the grading window. Either a signed-in {@link User}
 * checked through {@link AccessPolicy}, or the local operator (no sign-in configured), who may do
 * everything the window offers.
 *
 * <p>Holds no Swing state so the rules can be tested headlessly. The GUI checks are advisory: a
 * desktop user can read {@code results.dir} directly, so the web server remains the enforcement
 * boundary for shared data.
 */
final class GuiAccess {

    /** Section-filter entry meaning "every student in the run"; offered only to all-sections users. */
    static final String ALL_SECTIONS = "All sections";

    /** Shown when a student account tries to use the desktop window. */
    static final String STUDENT_REFUSAL = "Students use the web dashboard (grade serve).";

    private final User user;
    private final AccessPolicy policy;
    private final AtomicReference<Runnable> signOut;

    private GuiAccess(User user, AccessPolicy policy, Runnable signOut) {
        this.user = user;
        this.policy = policy;
        this.signOut = new AtomicReference<>(signOut);
    }

    /** Full access with no sign-in, used when {@code rbac.gui.login} is off. */
    static GuiAccess localOperator() {
        return new GuiAccess(null, null, null);
    }

    static GuiAccess signedIn(User user, AccessPolicy policy) {
        return signedIn(user, policy, null);
    }

    /**
     * @param signOut run once by {@link #signOut()}, e.g. to end the session; may be null
     */
    static GuiAccess signedIn(User user, AccessPolicy policy, Runnable signOut) {
        return new GuiAccess(Objects.requireNonNull(user, "user"), Objects.requireNonNull(policy, "policy"), signOut);
    }

    /** Why this account may not open the desktop window, or null when it may. */
    static String refusal(User user) {
        if (user == null || !user.active()) {
            return "This account cannot sign in.";
        }
        return user.role() == Role.STUDENT ? STUDENT_REFUSAL : null;
    }

    boolean isLocalOperator() {
        return user == null;
    }

    /** The signed-in user, or null for the local operator. */
    User user() {
        return user;
    }

    /** Ends the session (at most once). Does nothing for the local operator. */
    void signOut() {
        Runnable action = signOut.getAndSet(null);
        if (action != null) {
            action.run();
        }
    }

    // ------------------------------------------------------------- permissions

    boolean can(Permission permission) {
        return isLocalOperator() || policy.can(user, permission);
    }

    /** True when the user covers every section, including students the roster left unassigned. */
    boolean allSections() {
        return isLocalOperator() || policy.scopeOf(user).allSections();
    }

    boolean canGrade() {
        return can(Permission.RUN_GRADING);
    }

    boolean canCancel() {
        return can(Permission.CANCEL_GRADING);
    }

    boolean canChangeInputs() {
        return can(Permission.CHANGE_INPUTS);
    }

    /** Dropping files changes the inputs for the next grading run, so it needs both permissions. */
    boolean canDropInputs() {
        return canGrade() && canChangeInputs();
    }

    boolean canOpenRuns() {
        return can(Permission.VIEW_RUNS);
    }

    /** Overview, question analysis and ranks. */
    boolean canViewAnalytics() {
        return can(Permission.VIEW_ANALYTICS);
    }

    boolean canExportMarks() {
        return can(Permission.EXPORT_MARKS);
    }

    /** The course scoresheet always covers the whole run, so it also needs every section. */
    boolean canExportCourse() {
        return can(Permission.EXPORT_COURSE_SCORESHEET) && allSections();
    }

    boolean canViewDiagnostics() {
        return can(Permission.VIEW_DIAGNOSTICS);
    }

    /** Failed-attempt reports have no saved run to scope against, so they need every section. */
    boolean canViewAttemptDiagnostics() {
        return canViewDiagnostics() && allSections();
    }

    boolean canViewDiagnosticEvidence() {
        return can(Permission.VIEW_DIAGNOSTIC_EVIDENCE);
    }

    boolean canViewTestDetails() {
        return can(Permission.VIEW_TEST_DETAILS);
    }

    boolean canManageUsers() {
        return can(Permission.MANAGE_USERS);
    }

    // ------------------------------------------------------------------- scope

    /**
     * Entries for the section filter: {@link #ALL_SECTIONS} first when the user covers every
     * section, then the run's sections the user may look at. A null run gives just the sentinel
     * (or nothing for a section-limited user).
     */
    List<String> sectionChoices(GradingRun run) {
        List<String> choices = new ArrayList<>();
        if (allSections()) {
            choices.add(ALL_SECTIONS);
        }
        if (run != null) {
            choices.addAll(isLocalOperator() ? run.sections() : policy.visibleSections(user, run));
        }
        return List.copyOf(choices);
    }

    /**
     * The run limited to students this user may see; the same run for the local operator. Staff
     * also need {@link Permission#VIEW_CLASS_RESULTS}, which {@link AccessPolicy#scope} does not
     * check for them; without it the run keeps no students.
     */
    GradingRun visibleRun(GradingRun run) {
        if (run == null || isLocalOperator()) {
            return run;
        }
        if (!policy.scopeOf(user).selfOnly() && !can(Permission.VIEW_CLASS_RESULTS)) {
            return new GradingRun(run.runId(), run.createdAt(), run.source(), List.of());
        }
        return policy.scope(user, run);
    }

    /**
     * The diagnostics this user may read. All-sections users keep every entry, including batch
     * entries and students missing from the saved run; others keep only entries about students in
     * their {@link #visibleRun visible run}. Evidence text (stdout, stderr, compiler output) is
     * removed unless the user may open it.
     *
     * @param run the saved run the report belongs to, or null for a failed attempt
     */
    RunDiagnostics visibleDiagnostics(RunDiagnostics report, GradingRun run) {
        if (report == null || isLocalOperator()) {
            return report;
        }
        RunDiagnostics scoped;
        if (allSections()) {
            scoped = report;
        } else if (run == null) {
            scoped = rebuild(report, List.of());
        } else {
            scoped = policy.scope(user, report, visibleRun(run));
        }
        if (canViewDiagnosticEvidence()) {
            return scoped;
        }
        return rebuild(scoped, scoped.entries().stream().map(GuiAccess::withoutEvidence).toList());
    }

    private static RunDiagnostics rebuild(RunDiagnostics report, List<DiagnosticEntry> entries) {
        return new RunDiagnostics(report.attemptId(), report.runId(), report.outcome(), report.coverage(),
                report.startedAt(), report.finishedAt(), report.source(), entries);
    }

    private static DiagnosticEntry withoutEvidence(DiagnosticEntry e) {
        if (e.evidence().isEmpty()) {
            return e;
        }
        return new DiagnosticEntry(e.stage(), e.code(), e.severity(), e.student(), e.question(), e.part(),
                e.tester(), e.source(), e.detail(), e.autoFixed(), e.executionStatus(), e.gradeStatus(),
                e.exitCode(), e.durationMillis(), e.outputTruncated(), Map.of());
    }

    // ----------------------------------------------------------------- display

    /** Window-title suffix, e.g. {@code " - Prof. Tan (Professor)"}; empty for the local operator. */
    String titleSuffix() {
        return isLocalOperator() ? "" : " - " + user.displayName() + " (" + user.role().label() + ")";
    }

    /** Status-bar text, e.g. {@code "Signed in as Prof. Tan (Professor · G2, G3)"}. */
    String describe() {
        if (isLocalOperator()) {
            return "Local operator (full access)";
        }
        return "Signed in as " + user.displayName() + " (" + user.role().label() + " · " + scopeText() + ")";
    }

    private String scopeText() {
        AccessScope scope = policy.scopeOf(user);
        if (scope.selfOnly()) {
            return "own results";
        }
        if (scope.allSections()) {
            return "all sections";
        }
        return scope.sections().isEmpty() ? "no sections" : String.join(", ", new TreeSet<>(scope.sections()));
    }
}

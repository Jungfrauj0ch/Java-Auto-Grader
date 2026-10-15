package ui.gui;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import grading.GradingRun;
import grading.Roster;
import grading.StudentResult;
import rbac.AccessPolicy;
import rbac.Permission;
import rbac.Role;
import rbac.User;
import report.diagnostics.DiagnosticEntry;
import report.diagnostics.RunDiagnostics;

/**
 * Role rules of the desktop window, checked headlessly: which actions each role gets, which
 * sections it may pick, which students and diagnostics it sees. Synthetic accounts and students only.
 */
public final class GuiAccessTest {

    private static final AccessPolicy POLICY = AccessPolicy.standard();
    private static final String ALL = GuiAccess.ALL_SECTIONS;
    private static final String PREFIXED_SELF = "2023-2024-stu.one";

    private static final User ADMIN = new User("admin.t", "Admin T", Role.ADMIN, true, Set.of(), true);
    private static final User PROF_ALL = new User("prof.all", "Prof All", Role.PROFESSOR, true, Set.of(), true);
    private static final User PROF_G2 = new User("prof.g2", "Prof G2", Role.PROFESSOR, false, Set.of("G2"), true);
    private static final User TA_G1 = new User("ta.g1", "TA G1", Role.TA, false, Set.of("G1"), true);
    private static final User STUDENT = new User("stu.one", "Stu One", Role.STUDENT, false, Set.of(), true);

    private static int checks;

    private GuiAccessTest() {
    }

    public static void main(String[] args) {
        GradingRun run = run();
        permissions();
        sectionChoices(run);
        visibleRuns(run);
        diagnostics(run);
        display();
        signInRules();
        customPolicies(run);
        System.out.println("GuiAccessTest: " + checks + " checks passed.");
    }

    // ------------------------------------------------------------- permissions

    private static void permissions() {
        GuiAccess local = GuiAccess.localOperator();
        check(local.isLocalOperator() && local.user() == null, "local operator has no signed-in user");
        check(allTrue(local), "local operator may do everything the window offers");

        GuiAccess admin = GuiAccess.signedIn(ADMIN, POLICY);
        check(!admin.isLocalOperator() && admin.user().equals(ADMIN), "signed-in access keeps its user");
        check(allTrue(admin), "admin may do everything, including managing users");

        GuiAccess profAll = GuiAccess.signedIn(PROF_ALL, POLICY);
        check(profAll.canGrade() && profAll.canCancel() && profAll.canChangeInputs() && profAll.canDropInputs(),
                "professor may grade, cancel and change inputs");
        check(profAll.canOpenRuns() && profAll.canViewAnalytics() && profAll.canExportMarks(),
                "professor may open runs, see analytics and export marks");
        check(profAll.allSections() && profAll.canExportCourse(), "all-sections professor may export the course scoresheet");
        check(profAll.canViewDiagnostics() && profAll.canViewAttemptDiagnostics() && profAll.canViewDiagnosticEvidence(),
                "all-sections professor sees saved and attempt diagnostics with evidence");
        check(profAll.canViewTestDetails() && !profAll.canManageUsers(), "professor sees test details but cannot manage users");

        GuiAccess profG2 = GuiAccess.signedIn(PROF_G2, POLICY);
        check(profG2.canGrade() && profG2.canCancel() && profG2.canChangeInputs() && profG2.canDropInputs(),
                "section professor may still grade and change inputs");
        check(!profG2.allSections() && !profG2.canExportCourse(),
                "section professor cannot export the whole-run course scoresheet");
        check(profG2.canViewDiagnostics() && !profG2.canViewAttemptDiagnostics() && profG2.canViewDiagnosticEvidence(),
                "section professor sees saved-run diagnostics but not unscoped attempt reports");
        check(profG2.canExportMarks() && profG2.canViewTestDetails() && !profG2.canManageUsers(),
                "section professor exports scoped marks, sees test details, cannot manage users");

        GuiAccess ta = GuiAccess.signedIn(TA_G1, POLICY);
        check(!ta.canGrade() && !ta.canCancel() && !ta.canChangeInputs() && !ta.canDropInputs(),
                "TA cannot grade, cancel, change inputs or drop files");
        check(ta.canOpenRuns() && ta.canViewAnalytics() && ta.canExportMarks() && ta.canViewTestDetails(),
                "TA may open runs, see analytics, export scoped marks and see test details");
        check(!ta.canExportCourse() && !ta.allSections(), "TA cannot export the course scoresheet");
        check(ta.canViewDiagnostics() && !ta.canViewAttemptDiagnostics() && !ta.canViewDiagnosticEvidence(),
                "TA sees scoped diagnostics without attempt reports or evidence");
        check(!ta.canManageUsers(), "TA cannot manage users");

        GuiAccess student = GuiAccess.signedIn(STUDENT, POLICY);
        check(!student.canGrade() && !student.canCancel() && !student.canChangeInputs() && !student.canDropInputs(),
                "student cannot change anything");
        check(!student.canViewAnalytics() && !student.canExportMarks() && !student.canExportCourse(),
                "student has no analytics or exports");
        check(!student.canViewDiagnostics() && !student.canViewAttemptDiagnostics() && !student.canViewDiagnosticEvidence(),
                "student has no diagnostics");
        check(!student.canViewTestDetails() && !student.canManageUsers() && !student.allSections(),
                "student sees no test details and covers no sections");

        GuiAccess inactive = GuiAccess.signedIn(PROF_ALL.withActive(false), POLICY);
        check(!inactive.canOpenRuns() && !inactive.canGrade() && !inactive.allSections() && !inactive.canExportMarks(),
                "a deactivated account can do nothing");
    }

    private static boolean allTrue(GuiAccess a) {
        return a.canGrade() && a.canCancel() && a.canChangeInputs() && a.canDropInputs() && a.canOpenRuns()
                && a.canViewAnalytics() && a.canExportMarks() && a.canExportCourse() && a.canViewDiagnostics()
                && a.canViewAttemptDiagnostics() && a.canViewDiagnosticEvidence() && a.canViewTestDetails()
                && a.canManageUsers() && a.allSections();
    }

    // ------------------------------------------------------------------- scope

    private static void sectionChoices(GradingRun run) {
        List<String> everything = List.of(ALL, "G1", "G2", "G3", Roster.UNASSIGNED);
        check(GuiAccess.localOperator().sectionChoices(run).equals(everything),
                "local operator keeps the 'All sections' entry and every section");
        check(GuiAccess.signedIn(ADMIN, POLICY).sectionChoices(run).equals(everything),
                "admin gets 'All sections' and every section, Unassigned included");
        check(GuiAccess.signedIn(PROF_ALL, POLICY).sectionChoices(run).equals(everything),
                "all-sections professor gets the same choices as admin");
        check(GuiAccess.signedIn(PROF_G2, POLICY).sectionChoices(run).equals(List.of("G2")),
                "section professor gets only their section, no 'All sections'");
        check(GuiAccess.signedIn(TA_G1, POLICY).sectionChoices(run).equals(List.of("G1")),
                "TA gets only their section, no 'All sections'");
        check(GuiAccess.signedIn(STUDENT, POLICY).sectionChoices(run).isEmpty(), "student gets no section choices");

        check(GuiAccess.signedIn(ADMIN, POLICY).sectionChoices(null).equals(List.of(ALL)),
                "without a run an all-sections user sees just 'All sections'");
        check(GuiAccess.signedIn(TA_G1, POLICY).sectionChoices(null).isEmpty(),
                "without a run a section-limited user has no choices");

        GradingRun onlyG3 = new GradingRun("20261013-130000", LocalDateTime.of(2026, 10, 13, 13, 0), "synthetic",
                List.of(student("dave", "G3")));
        check(GuiAccess.signedIn(TA_G1, POLICY).sectionChoices(onlyG3).isEmpty(),
                "a run without the TA's section offers the TA nothing");
        check(GuiAccess.signedIn(TA_G1, POLICY).visibleRun(onlyG3).students().isEmpty(),
                "a run without the TA's section shows the TA no students");
    }

    private static void visibleRuns(GradingRun run) {
        check(GuiAccess.localOperator().visibleRun(run) == run, "local operator sees the run unchanged");
        check(GuiAccess.localOperator().visibleRun(null) == null && GuiAccess.signedIn(TA_G1, POLICY).visibleRun(null) == null,
                "no run stays no run");

        List<String> all = names(run);
        check(names(GuiAccess.signedIn(ADMIN, POLICY).visibleRun(run)).equals(all), "admin sees every student");
        check(names(GuiAccess.signedIn(PROF_ALL, POLICY).visibleRun(run)).equals(all),
                "all-sections professor sees every student");
        check(names(GuiAccess.signedIn(ADMIN, POLICY).visibleRun(run)).contains("erin"),
                "Unassigned students are visible to all-sections users");

        GradingRun g2 = GuiAccess.signedIn(PROF_G2, POLICY).visibleRun(run);
        check(names(g2).equals(List.of("bob", "carol")), "section professor sees only G2 students");
        check(g2.runId().equals(run.runId()) && g2.createdAt().equals(run.createdAt()) && g2.source().equals(run.source()),
                "the scoped run keeps the run's identity");

        GradingRun g1 = GuiAccess.signedIn(TA_G1, POLICY).visibleRun(run);
        check(names(g1).equals(List.of(PREFIXED_SELF, "alice")), "TA sees only G1 students");
        check(!names(g1).contains("erin") && !names(g2).contains("erin"),
                "Unassigned students are hidden from section-limited users");
        check(g1.sections().equals(List.of("G1")), "the TA's run contains no other section");

        GradingRun own = GuiAccess.signedIn(STUDENT, POLICY).visibleRun(run);
        check(names(own).equals(List.of(PREFIXED_SELF)), "a student sees only their own row, despite the term prefix");
    }

    // ------------------------------------------------------------- diagnostics

    private static void diagnostics(GradingRun run) {
        DiagnosticEntry batch = entry("", "BATCH_NOTE");
        DiagnosticEntry alice = entry("alice", "COMPILE_ERROR");
        DiagnosticEntry self = entry(PREFIXED_SELF, "TIMEOUT");
        DiagnosticEntry bob = entry("bob", "TEST_FAILED");
        DiagnosticEntry ghost = entry("ghost", "MISSING_FILE");
        RunDiagnostics report = new RunDiagnostics("attempt-1", run.runId(), RunDiagnostics.Outcome.COMPLETED,
                RunDiagnostics.Coverage.COMPLETE, Instant.parse("2026-10-13T04:00:00Z"),
                Instant.parse("2026-10-13T04:05:00Z"), "synthetic", List.of(batch, alice, self, bob, ghost));

        check(GuiAccess.localOperator().visibleDiagnostics(report, run) == report,
                "local operator sees the report unchanged");
        check(GuiAccess.localOperator().visibleDiagnostics(null, run) == null, "no report stays no report");

        RunDiagnostics forAdmin = GuiAccess.signedIn(ADMIN, POLICY).visibleDiagnostics(report, run);
        check(forAdmin.entries().size() == 5 && forAdmin.entries().contains(batch) && forAdmin.entries().contains(ghost),
                "admin keeps batch entries and every student");
        check(forAdmin.entries().stream().allMatch(e -> !e.evidence().isEmpty()), "admin keeps evidence");

        RunDiagnostics forTa = GuiAccess.signedIn(TA_G1, POLICY).visibleDiagnostics(report, run);
        check(students(forTa).equals(List.of(PREFIXED_SELF, "alice")),
                "TA keeps only entries about G1 students");
        check(forTa.entries().stream().noneMatch(e -> e.student().isBlank()), "TA loses batch entries");
        check(forTa.entries().stream().allMatch(e -> e.evidence().isEmpty()), "TA loses captured evidence");
        check(forTa.entries().stream().anyMatch(e -> e.code().equals("COMPILE_ERROR") && e.detail().equals("detail alice")),
                "TA keeps the entry's metadata");
        check(forTa.attemptId().equals("attempt-1") && forTa.runId().equals(run.runId())
                && forTa.outcome() == RunDiagnostics.Outcome.COMPLETED && forTa.coverage() == RunDiagnostics.Coverage.COMPLETE,
                "the scoped report keeps the attempt's identity and outcome");
        check(forTa.severityCounts().get(DiagnosticEntry.Severity.WARNING) == 2,
                "totals count only the TA's entries");

        RunDiagnostics forProf = GuiAccess.signedIn(PROF_G2, POLICY).visibleDiagnostics(report, run);
        check(students(forProf).equals(List.of("bob")), "section professor keeps only G2 entries");
        check(forProf.entries().get(0).evidence().containsKey("stdout"), "professor keeps evidence");

        RunDiagnostics attemptForTa = GuiAccess.signedIn(TA_G1, POLICY).visibleDiagnostics(report, null);
        check(attemptForTa.entries().isEmpty(), "a report with no saved run shows a section-limited user nothing");
        RunDiagnostics attemptForAdmin = GuiAccess.signedIn(ADMIN, POLICY).visibleDiagnostics(report, null);
        check(attemptForAdmin.entries().size() == 5, "a report with no saved run stays whole for admin");

        RunDiagnostics forStudent = GuiAccess.signedIn(STUDENT, POLICY).visibleDiagnostics(report, run);
        check(students(forStudent).stream().allMatch(PREFIXED_SELF::equals), "a student never sees other students' entries");
    }

    // ---------------------------------------------------------------- display

    private static void display() {
        check(GuiAccess.localOperator().titleSuffix().isEmpty(), "local operator keeps the plain title");
        check(GuiAccess.localOperator().describe().equals("Local operator (full access)"), "local operator description");
        check(GuiAccess.signedIn(PROF_G2, POLICY).titleSuffix().equals(" - Prof G2 (Professor)"),
                "title shows display name and role");
        check(GuiAccess.signedIn(PROF_G2, POLICY).describe().equals("Signed in as Prof G2 (Professor · G2)"),
                "status bar shows name, role and sections");
        check(GuiAccess.signedIn(ADMIN, POLICY).describe().equals("Signed in as Admin T (Administrator · all sections)"),
                "status bar shows all sections for admin");
        check(GuiAccess.signedIn(TA_G1, POLICY).describe().equals("Signed in as TA G1 (Teaching assistant · G1)"),
                "status bar shows the TA's section");
        User twoSections = new User("prof.two", "Prof Two", Role.PROFESSOR, false, Set.of("G3", "G1"), true);
        check(GuiAccess.signedIn(twoSections, POLICY).describe().endsWith("(Professor · G1, G3)"),
                "several sections are listed in order");
        check(GuiAccess.signedIn(STUDENT, POLICY).describe().endsWith("(Student · own results)"),
                "a student is described by their own results");
    }

    private static void signInRules() {
        check(GuiAccess.refusal(STUDENT).equals("Students use the web dashboard (grade serve)."),
                "students are sent to the web dashboard");
        check(GuiAccess.refusal(STUDENT).equals(GuiAccess.STUDENT_REFUSAL), "refusal text is the shared constant");
        check(GuiAccess.refusal(ADMIN) == null && GuiAccess.refusal(PROF_G2) == null && GuiAccess.refusal(TA_G1) == null,
                "staff may open the window");
        check(GuiAccess.refusal(TA_G1.withActive(false)) != null && GuiAccess.refusal(null) != null,
                "deactivated or missing accounts are refused");

        AtomicInteger signOuts = new AtomicInteger();
        GuiAccess session = GuiAccess.signedIn(PROF_G2, POLICY, signOuts::incrementAndGet);
        session.signOut();
        session.signOut();
        check(signOuts.get() == 1, "sign-out ends the session exactly once");
        GuiAccess.localOperator().signOut();
        GuiAccess.signedIn(TA_G1, POLICY).signOut();
        check(signOuts.get() == 1, "sign-out without a session action does nothing");
        check(throwsNpe(() -> GuiAccess.signedIn(null, POLICY)) && throwsNpe(() -> GuiAccess.signedIn(TA_G1, null)),
                "a signed-in access needs a user and a policy");
    }

    private static void customPolicies(GradingRun run) {
        AccessPolicy generousTa = new AccessPolicy(Map.of(Role.TA, EnumSet.of(Permission.VIEW_RUNS,
                Permission.VIEW_CLASS_RESULTS, Permission.EXPORT_COURSE_SCORESHEET, Permission.VIEW_DIAGNOSTICS)));
        GuiAccess ta = GuiAccess.signedIn(TA_G1, generousTa);
        check(!ta.canExportCourse(), "course export still needs every section, whatever the grant");
        check(ta.canViewDiagnostics() && !ta.canViewAttemptDiagnostics(),
                "attempt reports still need every section, whatever the grant");
        check(!ta.canViewTestDetails() && !ta.canViewAnalytics(), "ungranted permissions stay off");

        AccessPolicy runsOnly = new AccessPolicy(Map.of(Role.TA, EnumSet.of(Permission.VIEW_RUNS)));
        GuiAccess listOnly = GuiAccess.signedIn(TA_G1, runsOnly);
        check(listOnly.canOpenRuns() && listOnly.visibleRun(run).students().isEmpty(),
                "without class results a staff member sees no students");
        check(listOnly.visibleRun(run).runId().equals(run.runId()), "the empty view still names the run");
    }

    // ---------------------------------------------------------------- fixtures

    private static GradingRun run() {
        return new GradingRun("20261013-120000", LocalDateTime.of(2026, 10, 13, 12, 0), "synthetic submissions",
                List.of(student("alice", "G1"), student(PREFIXED_SELF, "G1"), student("bob", "G2"),
                        student("carol", "G2"), student("dave", "G3"), student("erin", Roster.UNASSIGNED)));
    }

    private static StudentResult student(String username, String section) {
        return new StudentResult(username, section, List.of(), 0, List.of(), List.of());
    }

    private static DiagnosticEntry entry(String student, String code) {
        return DiagnosticEntry.builder("EXECUTION", code, DiagnosticEntry.Severity.WARNING)
                .student(student).detail("detail " + (student.isEmpty() ? "batch" : student))
                .evidence("stdout", "synthetic output for " + code).build();
    }

    private static List<String> names(GradingRun run) {
        return run.students().stream().map(StudentResult::username).toList();
    }

    private static List<String> students(RunDiagnostics report) {
        return report.entries().stream().map(DiagnosticEntry::student).sorted().toList();
    }

    private static boolean throwsNpe(Runnable action) {
        try {
            action.run();
            return false;
        } catch (NullPointerException e) {
            return true;
        }
    }

    private static void check(boolean condition, String description) {
        if (!condition) {
            throw new AssertionError(description);
        }
        checks++;
    }
}

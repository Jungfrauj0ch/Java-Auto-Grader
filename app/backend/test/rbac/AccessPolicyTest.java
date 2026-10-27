package rbac;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import analytics.ClassAnalytics;
import marking.GradeStatus;
import marking.GradingRun;
import marking.PartResult;
import marking.QuestionResult;
import marking.StudentResult;
import report.diagnostics.DiagnosticEntry;
import report.diagnostics.DiagnosticsFormatter;
import report.diagnostics.RunDiagnostics;

/**
 * Role parsing, the permission matrix and section scoping of {@link AccessPolicy}: which students,
 * sections, catalogue entries and diagnostics each kind of user may see. Synthetic identities only.
 */
public final class AccessPolicyTest {

    private static final String AMY_SAVED = "2023-2024-amy.tan.2025";
    private static final Instant START = Instant.parse("2026-10-14T05:00:00Z");

    private static final AccessPolicy POLICY = AccessPolicy.standard();

    private static final User ADMIN = new User("admin.t", "Admin", Role.ADMIN, false, Set.of("G1"), true);
    private static final User PROF_ALL = new User("prof.all", "Coordinator", Role.PROFESSOR, true, Set.of(), true);
    private static final User PROF_G23 = new User("prof.g23", "Prof", Role.PROFESSOR, false, Set.of("G2", "g3"), true);
    private static final User TA_G1 = new User("ta.g1", "TA", Role.TA, false, Set.of("g1"), true);
    private static final User AMY = new User("amy.tan.2025", "Amy", Role.STUDENT, true, Set.of("G1"), true);

    private static int checks;

    private AccessPolicyTest() {
    }

    public static void main(String[] args) {
        roleParsing();
        roleMatrix();
        permissionChecks();
        customGrants();
        userNormalisation();
        scopes();
        sectionChecks();
        identity();
        runScoping();
        analyticsStayInScope();
        diagnosticsScoping();
        catalogue();
        System.out.println("AccessPolicyTest: " + checks + " checks passed.");
    }

    // ------------------------------------------------------------------ roles

    private static void roleParsing() {
        Map<String, Role> accepted = new HashMap<>();
        accepted.put("admin", Role.ADMIN);
        accepted.put("ADMIN", Role.ADMIN);
        accepted.put(" Admin ", Role.ADMIN);
        accepted.put("professor", Role.PROFESSOR);
        accepted.put("Professor", Role.PROFESSOR);
        accepted.put("ta", Role.TA);
        accepted.put("TA", Role.TA);
        accepted.put("teaching-assistant", Role.TA);
        accepted.put("Teaching Assistant", Role.TA);
        accepted.put("TEACHING_ASSISTANT", Role.TA);
        accepted.put("student", Role.STUDENT);
        accepted.put("\tSTUDENT\t", Role.STUDENT);
        accepted.forEach((text, role) -> check(Role.parse(text) == role,
                "Role.parse('" + text + "') is " + role));

        for (String bad : new String[] {null, "", "   ", "administrator", "prof", "t a", "teacher", "students",
                "Role.ADMIN", "admin;ta", "*"}) {
            String message = "";
            try {
                Role.parse(bad);
            } catch (IllegalArgumentException e) {
                message = e.getMessage();
            }
            check(message.startsWith("Unknown role '" + bad + "'") && message.contains("admin, professor, ta or student"),
                    "Role.parse rejects '" + bad + "' naming the input and the choices (was: " + message + ")");
        }

        Locale before = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            check(Role.parse("admin") == Role.ADMIN && Role.parse("student") == Role.STUDENT
                    && Role.parse("teaching-assistant") == Role.TA, "role parsing ignores a Turkish default locale");
            check(new User("IAN.LIM", null, Role.STUDENT, false, Set.of(), true).key().equals("ian.lim"),
                    "user keys ignore a Turkish default locale");
            check(AccessPolicy.isSameStudent("2023-2024-IAN.LIM", "ian.lim"),
                    "student matching ignores a Turkish default locale");
        } finally {
            Locale.setDefault(before);
        }
        for (Role role : Role.values()) {
            check(!role.label().isBlank(), role + " has a label");
        }
    }

    private static void roleMatrix() {
        // The implemented Role enum is the source of truth for these sets.
        Map<Role, Set<Permission>> expected = new EnumMap<>(Role.class);
        expected.put(Role.ADMIN, EnumSet.allOf(Permission.class));
        expected.put(Role.PROFESSOR, EnumSet.of(Permission.VIEW_RUNS, Permission.VIEW_CLASS_RESULTS,
                Permission.VIEW_ANALYTICS, Permission.VIEW_TEST_DETAILS, Permission.VIEW_DIAGNOSTICS,
                Permission.VIEW_DIAGNOSTIC_EVIDENCE, Permission.EXPORT_MARKS, Permission.EXPORT_COURSE_SCORESHEET,
                Permission.RUN_GRADING, Permission.CANCEL_GRADING, Permission.CHANGE_INPUTS, Permission.VIEW_SECTIONS));
        expected.put(Role.TA, EnumSet.of(Permission.VIEW_RUNS, Permission.VIEW_CLASS_RESULTS,
                Permission.VIEW_ANALYTICS, Permission.VIEW_TEST_DETAILS, Permission.VIEW_DIAGNOSTICS,
                Permission.EXPORT_MARKS, Permission.VIEW_SECTIONS));
        expected.put(Role.STUDENT, EnumSet.of(Permission.VIEW_RUNS, Permission.VIEW_OWN_RESULT, Permission.VIEW_SECTIONS));
        for (Role role : Role.values()) {
            check(role.permissions().equals(expected.get(role)), role + " has exactly its documented permissions");
            check(throwsUnsupported(() -> role.permissions().add(Permission.MANAGE_USERS)),
                    role + " permissions cannot be widened at run time");
        }

        // Security invariants from the role matrix that must hold whatever else changes.
        for (Role role : List.of(Role.PROFESSOR, Role.TA, Role.STUDENT)) {
            check(!role.permissions().contains(Permission.MANAGE_USERS), role + " cannot manage users");
            check(!role.permissions().contains(Permission.VIEW_AUDIT_LOG), role + " cannot read the audit log");
        }
        for (Permission staffOnly : List.of(Permission.VIEW_CLASS_RESULTS, Permission.VIEW_ANALYTICS,
                Permission.VIEW_TEST_DETAILS, Permission.VIEW_DIAGNOSTICS, Permission.VIEW_DIAGNOSTIC_EVIDENCE,
                Permission.EXPORT_MARKS, Permission.EXPORT_COURSE_SCORESHEET, Permission.RUN_GRADING,
                Permission.CANCEL_GRADING, Permission.CHANGE_INPUTS)) {
            check(!Role.STUDENT.permissions().contains(staffOnly), "a student lacks " + staffOnly);
        }
        for (Permission notTa : List.of(Permission.VIEW_DIAGNOSTIC_EVIDENCE, Permission.EXPORT_COURSE_SCORESHEET,
                Permission.RUN_GRADING, Permission.CANCEL_GRADING, Permission.CHANGE_INPUTS)) {
            check(!Role.TA.permissions().contains(notTa), "a TA lacks " + notTa);
        }
        check(!Role.PROFESSOR.permissions().contains(Permission.VIEW_OWN_RESULT)
                && !Role.TA.permissions().contains(Permission.VIEW_OWN_RESULT), "staff results are class views, not self views");
        for (Permission p : Permission.values()) {
            check(!p.description().isBlank(), p + " has a description");
        }

        for (Role role : Role.values()) {
            User user = userWithRole(role, true);
            for (Permission p : Permission.values()) {
                check(POLICY.can(user, p) == role.permissions().contains(p), "can(" + role + ", " + p + ")");
            }
            check(POLICY.permissionsOf(user).equals(role.permissions()), "permissionsOf(" + role + ") matches the role");
        }
    }

    private static void permissionChecks() {
        for (Role role : Role.values()) {
            User inactive = userWithRole(role, false);
            for (Permission p : Permission.values()) {
                check(!POLICY.can(inactive, p), "an inactive " + role + " cannot " + p);
                check(!POLICY.can(null, p), "nobody signed in cannot " + p);
            }
            check(POLICY.permissionsOf(inactive).isEmpty(), "an inactive " + role + " holds no permissions");
            check(throwsUnsupported(() -> POLICY.permissionsOf(inactive).add(Permission.VIEW_RUNS)),
                    "the empty permission set is read-only");
            check(throwsUnsupported(() -> POLICY.permissionsOf(userWithRole(role, true)).add(Permission.MANAGE_USERS)),
                    "permissionsOf(" + role + ") is read-only");
        }
        check(POLICY.permissionsOf(null).isEmpty(), "nobody signed in holds no permissions");

        POLICY.require(TA_G1, Permission.EXPORT_MARKS);
        check(true, "require passes silently when the permission is held");
        AccessDeniedException denied = denied(() -> POLICY.require(TA_G1, Permission.RUN_GRADING));
        check(denied != null && denied.permission() == Permission.RUN_GRADING
                && denied.getMessage().startsWith("Teaching assistant cannot start a grading run"),
                "require names the role and the missing permission");
        AccessDeniedException anonymous = denied(() -> POLICY.require(null, Permission.VIEW_RUNS));
        check(anonymous != null && anonymous.getMessage().startsWith("Not signed in"), "require refuses a missing user");
        AccessDeniedException inactiveAdmin = denied(() -> POLICY.require(ADMIN.withActive(false), Permission.VIEW_RUNS));
        check(inactiveAdmin != null && inactiveAdmin.permission() == Permission.VIEW_RUNS, "require refuses an inactive admin");
        check(RuntimeException.class.isAssignableFrom(AccessDeniedException.class), "access denial is unchecked");

        AccessDeniedException outside = denied(() -> POLICY.requireSection(TA_G1, "G2"));
        check(outside != null && outside.permission() == null && outside.getMessage().contains("'G2'"),
                "requireSection reports the section with no permission attached");
        POLICY.requireSection(TA_G1, "G1");
        check(true, "requireSection passes for an assigned section");
    }

    private static void customGrants() {
        Map<Role, Set<Permission>> grants = new EnumMap<>(Role.class);
        Set<Permission> taGrants = EnumSet.of(Permission.VIEW_RUNS, Permission.EXPORT_COURSE_SCORESHEET);
        grants.put(Role.TA, taGrants);
        grants.put(Role.STUDENT, EnumSet.noneOf(Permission.class));
        AccessPolicy custom = new AccessPolicy(grants);
        taGrants.add(Permission.MANAGE_USERS);
        grants.put(Role.PROFESSOR, EnumSet.allOf(Permission.class));

        check(custom.can(TA_G1, Permission.EXPORT_COURSE_SCORESHEET), "custom grants can widen a role");
        check(!custom.can(TA_G1, Permission.MANAGE_USERS), "the policy copies grant sets at construction");
        check(!custom.can(PROF_ALL, Permission.VIEW_RUNS), "the policy copies the grant map at construction");
        check(custom.permissionsOf(ADMIN).isEmpty(), "a role missing from custom grants holds nothing");
        check(custom.permissionsOf(AMY).isEmpty(), "an empty grant set holds nothing");
        check(custom.scope(AMY, run()).students().isEmpty(),
                "a student without VIEW_OWN_RESULT does not see their own row");
        check(custom.sectionAllowed(TA_G1, "G1"), "section scope does not depend on grants");

        for (Role role : Role.values()) {
            check(AccessPolicy.standard().permissionsOf(userWithRole(role, true)).equals(role.permissions()),
                    "standard() uses the role defaults for " + role);
        }
    }

    private static void userNormalisation() {
        check(ADMIN.allSections() && ADMIN.sections().isEmpty(), "an administrator always covers every section");
        check(!AMY.allSections() && AMY.sections().equals(Set.of("G1")), "a student never covers every section");
        User coordinator = new User("prof.x", "", Role.PROFESSOR, true, Set.of("G1"), true);
        check(coordinator.allSections() && coordinator.sections().isEmpty(), "every-section users carry no section list");
        check(coordinator.displayName().equals("prof.x"), "a blank display name falls back to the username");
        check(new User(" ta.x ", " T ", Role.TA, false, new TreeSet<>(List.of(" G1 ", "", "g1")), true)
                .equals(new User("ta.x", "T", Role.TA, false, Set.of("G1"), true)),
                "usernames, names and sections are trimmed, blanks dropped and sections deduplicated ignoring case");
        check(throwsUnsupported(() -> TA_G1.sections().add("G2")), "a user's sections are read-only");
        for (String bad : new String[] {null, "", " ", "-lead", ".dot", "has space", "semi;colon", "comma,name",
                "slash/name", "a".repeat(65), "new\nline", "\u00E9mile"}) {
            boolean rejected = false;
            try {
                new User(bad, "x", Role.STUDENT, false, Set.of(), true);
            } catch (IllegalArgumentException e) {
                rejected = true;
            }
            check(rejected, "username '" + String.valueOf(bad).replace("\n", "\\n") + "' is rejected");
        }
        check(new User("a".repeat(64), null, Role.STUDENT, false, Set.of(), true).username().length() == 64,
                "a 64-character username is accepted");
        check(new User("x@y.z-1_2", null, Role.STUDENT, false, Set.of(), true).key().equals("x@y.z-1_2"),
                "usernames may contain . _ @ -");
        boolean nullRole = false;
        try {
            new User("x", "x", null, false, Set.of(), true);
        } catch (NullPointerException e) {
            nullRole = true;
        }
        check(nullRole, "a user needs a role");
        User demoted = PROF_ALL.withRole(Role.TA, false, Set.of("G2"));
        check(demoted.role() == Role.TA && !demoted.allSections() && demoted.sections().equals(Set.of("G2"))
                && demoted.username().equals("prof.all") && demoted.active(), "withRole keeps identity and status");
        check(!TA_G1.withActive(false).active() && TA_G1.withActive(false).sections().equals(TA_G1.sections()),
                "withActive changes only the status");
        check(TA_G1.withDisplayName("New").displayName().equals("New"), "withDisplayName renames");
    }

    // ------------------------------------------------------------------ scope

    private static void scopes() {
        AccessScope admin = POLICY.scopeOf(ADMIN);
        check(admin.allSections() && admin.sections().isEmpty() && !admin.selfOnly(), "admin scope is every section");
        AccessScope coordinator = POLICY.scopeOf(PROF_ALL);
        check(coordinator.allSections() && !coordinator.selfOnly(), "a '*' professor covers every section");
        AccessScope prof = POLICY.scopeOf(PROF_G23);
        check(!prof.allSections() && ci(prof.sections()).equals(ci(Set.of("G2", "G3"))) && !prof.selfOnly(),
                "a section professor covers only the listed sections");
        AccessScope ta = POLICY.scopeOf(TA_G1);
        check(!ta.allSections() && ci(ta.sections()).equals(ci(Set.of("G1"))) && ta.selfLogin().isEmpty(),
                "a TA covers only their sections");
        AccessScope student = POLICY.scopeOf(AMY);
        check(student.selfOnly() && student.selfLogin().equals("amy.tan.2025") && !student.allSections()
                && student.sections().isEmpty(), "a student's scope is themselves only");
        check(throwsUnsupported(() -> ta.sections().add("G2")), "scope sections are read-only");

        for (Role role : Role.values()) {
            AccessScope none = POLICY.scopeOf(userWithRole(role, false));
            check(!none.allSections() && none.sections().isEmpty() && !none.selfOnly(),
                    "an inactive " + role + " has an empty scope");
        }
        AccessScope nobody = POLICY.scopeOf(null);
        check(!nobody.allSections() && nobody.sections().isEmpty() && !nobody.selfOnly(), "no user has an empty scope");
        check(new AccessScope(false, Set.of(), null).selfLogin().isEmpty(), "a null self login becomes empty");
    }

    private static void sectionChecks() {
        for (String g1 : List.of("G1", "g1", " G1 ")) {
            check(POLICY.sectionAllowed(TA_G1, g1), "TA G1 may see section '" + g1 + "'");
        }
        for (String other : List.of("G2", "G3", "G10", "G", "G1;G2", "*", "", " ", "Unassigned")) {
            check(!POLICY.sectionAllowed(TA_G1, other), "TA G1 may not see section '" + other + "'");
        }
        check(POLICY.sectionAllowed(PROF_G23, "g2") && POLICY.sectionAllowed(PROF_G23, "G3")
                && !POLICY.sectionAllowed(PROF_G23, "G1"), "a section professor sees only their sections");
        for (String unassigned : List.of(StudentResult.UNASSIGNED_SECTION, "UNASSIGNED", "unassigned")) {
            check(!POLICY.sectionAllowed(TA_G1, unassigned) && !POLICY.sectionAllowed(PROF_G23, unassigned),
                    "'" + unassigned + "' is hidden from section-scoped staff");
            check(POLICY.sectionAllowed(ADMIN, unassigned) && POLICY.sectionAllowed(PROF_ALL, unassigned),
                    "'" + unassigned + "' is visible to every-section staff");
        }
        User unassignedTa = new User("ta.u", "x", Role.TA, false, Set.of(StudentResult.UNASSIGNED_SECTION), true);
        check(!POLICY.sectionAllowed(unassignedTa, StudentResult.UNASSIGNED_SECTION),
                "listing 'Unassigned' does not grant the unassigned students");
        for (User user : List.of(ADMIN, PROF_ALL, PROF_G23, TA_G1, AMY)) {
            check(!POLICY.sectionAllowed(user, null), user.username() + " gets nothing for a null section");
        }
        check(POLICY.sectionAllowed(ADMIN, "G9") && POLICY.sectionAllowed(PROF_ALL, "anything"),
                "every-section users pass any section name");
        for (String section : List.of("G1", "g1", StudentResult.UNASSIGNED_SECTION)) {
            check(!POLICY.sectionAllowed(AMY, section), "a student passes no section check, even their own: " + section);
            check(!POLICY.sectionAllowed(ADMIN.withActive(false), section), "an inactive admin passes no section check");
            check(!POLICY.sectionAllowed(null, section), "no user passes no section check");
        }
    }

    private static void identity() {
        check(AccessPolicy.isSameStudent(AMY_SAVED, "amy.tan.2025"), "a term prefix is ignored");
        check(AccessPolicy.isSameStudent("amy.tan.2025", "amy.tan.2025"), "an unprefixed name matches");
        check(AccessPolicy.isSameStudent(AMY_SAVED, "AMY.TAN.2025"), "case is ignored");
        check(AccessPolicy.isSameStudent(" amy.tan.2025 ", "amy.tan.2025"), "surrounding spaces are ignored");
        check(AccessPolicy.isSameStudent("amy.tan.2025", "2023-2024-amy.tan.2025"),
                "a prefixed login is stripped the same way");
        check(!AccessPolicy.isSameStudent(AMY_SAVED, "tan.2025"), "a suffix of the name does not match");
        check(!AccessPolicy.isSameStudent(AMY_SAVED, "amy.tan.2025x"), "a longer name does not match");
        check(!AccessPolicy.isSameStudent("amy.tan.2025x", "amy.tan.2025"), "a longer saved name does not match");
        check(!AccessPolicy.isSameStudent("tan.2025", "amy.tan.2025"), "a shorter saved name does not match");
        check(!AccessPolicy.isSameStudent("2023-24-amy.tan.2025", "amy.tan.2025"), "a short term prefix is not stripped");
        check(!AccessPolicy.isSameStudent("12023-2024-amy", "amy"), "the prefix must be anchored at the start");
        check(!AccessPolicy.isSameStudent("x2023-2024-amy", "amy"), "text before the prefix keeps it");
        check(!AccessPolicy.isSameStudent("2022-2023-2023-2024-amy", "amy"), "only one term prefix is stripped");
        check(!AccessPolicy.isSameStudent("\u0662\u0660\u0662\u0663-\u0662\u0660\u0662\u0664-amy", "amy"),
                "only ASCII digits form a term prefix");
        check(!AccessPolicy.isSameStudent("2023-2024-amy", "2023-2024-"), "a bare prefix login does not match");
        check(!AccessPolicy.isSameStudent(null, "amy") && !AccessPolicy.isSameStudent("amy", null)
                && !AccessPolicy.isSameStudent("", "") && !AccessPolicy.isSameStudent("  ", "  ")
                && !AccessPolicy.isSameStudent("", " "), "null and blank names never match");
    }

    private static void runScoping() {
        GradingRun run = run();
        check(run.students().size() == 8 && run.sections().contains(StudentResult.UNASSIGNED_SECTION), "fixture has an Unassigned student");

        GradingRun admin = POLICY.scope(ADMIN, run);
        check(admin.students().equals(run.students()), "admin sees every student, including Unassigned");
        check(admin.runId().equals(run.runId()) && admin.createdAt().equals(run.createdAt())
                && admin.source().equals(run.source()), "scoping keeps the run identity");
        check(POLICY.scope(PROF_ALL, run).students().equals(run.students()), "a '*' professor sees every student");
        check(names(POLICY.scope(PROF_G23, run)).equals(List.of("amy.tan.2025x", "ben.lim.2025", "cara.ong.2025")),
                "a G2;G3 professor sees only G2 and G3 students");
        check(names(POLICY.scope(TA_G1, run)).equals(List.of(AMY_SAVED, "eve.ng.2025", "tan.2025")),
                "TA G1 sees G1 students in either case and nobody Unassigned");

        GradingRun amy = POLICY.scope(AMY, run);
        check(names(amy).equals(List.of(AMY_SAVED)), "a student sees only the row matching their login");
        User amyUpper = new User("AMY.TAN.2025", "Amy", Role.STUDENT, false, Set.of(), true);
        check(names(POLICY.scope(amyUpper, run)).equals(List.of(AMY_SAVED)), "a student's login matches in any case");
        User tan = new User("tan.2025", "Tan", Role.STUDENT, false, Set.of(), true);
        check(names(POLICY.scope(tan, run)).equals(List.of("tan.2025")), "'tan.2025' does not see amy.tan.2025");
        User longer = new User("amy.tan.2025x", "X", Role.STUDENT, false, Set.of(), true);
        check(names(POLICY.scope(longer, run)).equals(List.of("amy.tan.2025x")), "'amy.tan.2025x' sees only itself");
        User dan = new User("dan.koh.2025", "Dan", Role.STUDENT, false, Set.of(), true);
        check(names(POLICY.scope(dan, run)).equals(List.of("dan.koh.2025")), "an Unassigned student still sees themselves");
        User absent = new User("zed.2025", "Zed", Role.STUDENT, false, Set.of(), true);
        check(POLICY.scope(absent, run).students().isEmpty(), "a student missing from the run sees nobody");

        for (User user : List.of(ADMIN, PROF_ALL, TA_G1, AMY)) {
            check(POLICY.scope(user.withActive(false), run).students().isEmpty(),
                    "an inactive " + user.role() + " sees nobody");
        }
        check(POLICY.scope((User) null, run).students().isEmpty(), "no user sees nobody");
        check(run.students().size() == 8, "scoping never changes the original run");
        GradingRun empty = new GradingRun("20261013-120000", LocalDateTime.of(2026, 10, 13, 12, 0), "src", List.of());
        check(POLICY.scope(TA_G1, empty).students().isEmpty() && POLICY.visibleSections(TA_G1, empty).isEmpty(),
                "an empty run scopes to an empty run");

        check(POLICY.visibleSections(ADMIN, run).equals(run.sections()), "admin sees every section of the run");
        check(POLICY.visibleSections(PROF_ALL, run).contains(StudentResult.UNASSIGNED_SECTION), "a '*' professor sees Unassigned");
        check(POLICY.visibleSections(TA_G1, run).equals(List.of("G1", "g1")), "TA G1 sees both spellings of G1 only");
        check(POLICY.visibleSections(PROF_G23, run).equals(List.of("G2", "G3")), "a G2;G3 professor sees G2 and G3");
        check(POLICY.visibleSections(AMY, run).isEmpty(), "a student is offered no section filter");
        check(POLICY.visibleSections(TA_G1.withActive(false), run).isEmpty(), "an inactive TA is offered no section");

        for (User user : List.of(ADMIN, PROF_ALL, PROF_G23, TA_G1, AMY)) {
            GradingRun scoped = POLICY.scope(user, run);
            for (StudentResult s : scoped.students()) {
                check(POLICY.canSeeStudent(user, s), user.username() + " can see scoped student " + s.username());
            }
            for (StudentResult s : run.students()) {
                check(POLICY.canSeeStudent(user, s) == scoped.students().contains(s),
                        "canSeeStudent agrees with scope for " + user.username() + "/" + s.username());
            }
        }
        check(!POLICY.canSeeStudent(ADMIN, null), "a missing student is not visible");
    }

    private static void analyticsStayInScope() {
        GradingRun run = run();
        for (User user : List.of(ADMIN, PROF_ALL, PROF_G23, TA_G1, AMY)) {
            GradingRun scoped = POLICY.scope(user, run);
            ClassAnalytics analytics = ClassAnalytics.compute(scoped.students());
            Set<String> keys = analytics.sections().keySet();
            for (String key : keys) {
                boolean allowed = POLICY.sectionAllowed(user, key)
                        || user.role() == Role.STUDENT && scoped.students().stream().anyMatch(s -> s.section().equals(key));
                check(allowed, user.username() + " analytics section '" + key + "' is inside their scope");
            }
            check(analytics.size() == scoped.students().size(), user.username() + " analytics cover only scoped students");
        }
        Set<String> taKeys = ClassAnalytics.compute(POLICY.scope(TA_G1, run).students()).sections().keySet();
        check(taKeys.equals(Set.of("G1", "g1")), "TA G1 section statistics never mention G2, G3 or Unassigned");
        Set<String> profKeys = ClassAnalytics.compute(POLICY.scope(PROF_G23, run).students()).sections().keySet();
        check(profKeys.equals(Set.of("G2", "G3")), "G2;G3 section statistics never mention G1 or Unassigned");
        Set<String> amyKeys = ClassAnalytics.compute(POLICY.scope(AMY, run).students()).sections().keySet();
        check(amyKeys.equals(Set.of("G1")), "a student's statistics mention only their own section");
        check(ClassAnalytics.compute(run.students()).sections().containsKey(StudentResult.UNASSIGNED_SECTION),
                "unscoped analytics do include Unassigned, which is why scoping must come first");

        ClassAnalytics outside = ClassAnalytics.compute(POLICY.scope(TA_G1, run).students(), "G2",
                ClassAnalytics.Settings.DEFAULT);
        check(outside.size() == 0 && outside.sections().keySet().equals(Set.of("G1", "g1")),
                "asking for an outside section yields no students and still no outside statistics");
    }

    private static void diagnosticsScoping() {
        GradingRun run = run();
        DiagnosticEntry batch = DiagnosticEntry.message("PREPARING", "INPUT_WARNING", DiagnosticEntry.Severity.WARNING,
                "batch-level message with C:/absolute/path");
        DiagnosticEntry batchError = DiagnosticEntry.message("CLEANUP", "CLEANUP_FAILED", DiagnosticEntry.Severity.ERROR,
                "cleanup");
        DiagnosticEntry amy = entry(AMY_SAVED, "Q1a", DiagnosticEntry.Severity.ERROR, "TIMEOUT");
        DiagnosticEntry amyInfo = entry(AMY_SAVED, "Q1b", DiagnosticEntry.Severity.INFO, "NOTE");
        DiagnosticEntry eve = entry("eve.ng.2025", "Q1a", DiagnosticEntry.Severity.WARNING, "SLOW");
        DiagnosticEntry tan = entry("tan.2025", "Q1a", DiagnosticEntry.Severity.INFO, "NOTE");
        DiagnosticEntry ben = DiagnosticEntry.builder("EXECUTION", "RUNTIME_ERROR", DiagnosticEntry.Severity.ERROR)
                .student("ben.lim.2025").part("Q1a").evidence("stderr", "ben's stack trace").build();
        DiagnosticEntry cara = entry("cara.ong.2025", "Q1a", DiagnosticEntry.Severity.ERROR, "COMPILE_ERROR");
        DiagnosticEntry dan = entry("dan.koh.2025", "Q1a", DiagnosticEntry.Severity.WARNING, "MISSING");
        RunDiagnostics report = new RunDiagnostics("attempt-1", run.runId(), RunDiagnostics.Outcome.COMPLETED,
                RunDiagnostics.Coverage.COMPLETE, START, START.plusSeconds(90), "C:/synthetic/submissions",
                List.of(batch, batchError, amy, amyInfo, eve, tan, ben, cara, dan));

        RunDiagnostics ta = POLICY.scope(TA_G1, report, POLICY.scope(TA_G1, run));
        check(Set.copyOf(ta.entries()).equals(Set.of(amy, amyInfo, eve, tan)),
                "TA G1 keeps only entries about G1 students");
        check(ta.entries().stream().noneMatch(e -> e.student().isBlank()), "TA G1 loses batch entries");
        check(ta.affectedStudents().equals(Set.of(AMY_SAVED, "eve.ng.2025", "tan.2025")),
                "TA G1 report references only their students");
        check(ta.attemptId().equals("attempt-1") && ta.runId().equals(run.runId())
                && ta.outcome() == RunDiagnostics.Outcome.COMPLETED && ta.coverage() == RunDiagnostics.Coverage.COMPLETE
                && ta.startedAt().equals(START) && ta.finishedAt().equals(START.plusSeconds(90))
                && ta.source().equals(report.source()), "the scoped report keeps the report header");
        check(DiagnosticsFormatter.summary(ta).startsWith("4 diagnostic records: 1 error, 1 warning, 2 informational; 3 students"),
                "summary counts only the TA's students (was: " + DiagnosticsFormatter.summary(ta) + ")");
        check(ta.codeCounts().keySet().equals(Set.of("TIMEOUT", "NOTE", "SLOW")), "code counts exclude other students");
        check(ta.withOutcome(RunDiagnostics.Outcome.FAILED, START.plusSeconds(100)).entries().size() == 4,
                "the scoped report is a valid record");
        check(report.entries().size() == 9, "scoping never changes the original report");

        RunDiagnostics admin = POLICY.scope(ADMIN, report, POLICY.scope(ADMIN, run));
        check(admin.entries().equals(report.entries()), "admin keeps every entry including batch ones");
        RunDiagnostics coordinator = POLICY.scope(PROF_ALL, report, POLICY.scope(PROF_ALL, run));
        check(coordinator.entries().equals(report.entries()), "a '*' professor keeps every entry");
        RunDiagnostics prof = POLICY.scope(PROF_G23, report, POLICY.scope(PROF_G23, run));
        check(Set.copyOf(prof.entries()).equals(Set.of(ben, cara)), "a G2;G3 professor keeps G2/G3 entries, no batch");
        RunDiagnostics student = POLICY.scope(AMY, report, POLICY.scope(AMY, run));
        check(Set.copyOf(student.entries()).equals(Set.of(amy, amyInfo)), "a student keeps only their own entries");
        RunDiagnostics inactive = POLICY.scope(ADMIN.withActive(false), report, POLICY.scope(ADMIN.withActive(false), run));
        check(inactive.entries().isEmpty(), "an inactive admin keeps nothing");
        RunDiagnostics nobody = POLICY.scope(null, report, POLICY.scope((User) null, run));
        check(nobody.entries().isEmpty() && DiagnosticsFormatter.summary(nobody).startsWith("0 diagnostic records"),
                "no user keeps nothing");

        RunDiagnostics unavailable = RunDiagnostics.unavailable(run.runId(), "legacy");
        RunDiagnostics scopedUnavailable = POLICY.scope(TA_G1, unavailable, POLICY.scope(TA_G1, run));
        check(scopedUnavailable.equals(unavailable), "an unavailable report stays unavailable and valid");
        RunDiagnostics running = new RunDiagnostics("attempt-2", "", RunDiagnostics.Outcome.RUNNING,
                RunDiagnostics.Coverage.PARTIAL, START, null, "src", List.of(batch, amy, ben));
        RunDiagnostics scopedRunning = POLICY.scope(TA_G1, running, POLICY.scope(TA_G1, run));
        check(scopedRunning.entries().equals(List.of(amy)) && scopedRunning.finishedAt() == null
                && scopedRunning.outcome() == RunDiagnostics.Outcome.RUNNING, "a running report scopes and stays valid");
    }

    private static void catalogue() {
        SectionDirectory sections = SectionDirectory.of(List.of(
                new CourseSection("G1", "IS442", "Monday"),
                new CourseSection("G2", "IS442", "Wednesday"),
                new CourseSection("G3", "IS442", "Friday"),
                new CourseSection("X9", "IS999", "Elective")));
        GradingRun run = run();
        check(ids(POLICY.visibleCatalog(ADMIN, sections, run)).equals(List.of("G1", "G2", "G3", "X9")),
                "admin sees the whole catalogue");
        check(ids(POLICY.visibleCatalog(PROF_ALL, sections, null)).equals(List.of("G1", "G2", "G3", "X9")),
                "a '*' professor sees the whole catalogue");
        check(ids(POLICY.visibleCatalog(PROF_G23, sections, run)).equals(List.of("G2", "G3")),
                "a G2;G3 professor sees their sections in catalogue spelling");
        check(ids(POLICY.visibleCatalog(TA_G1, sections, run)).equals(List.of("G1")), "TA G1 sees only G1");
        check(ids(POLICY.visibleCatalog(AMY, sections, run)).equals(List.of("G1")), "a student sees their own section");
        User eve = new User("eve.ng.2025", "Eve", Role.STUDENT, false, Set.of(), true);
        check(ids(POLICY.visibleCatalog(eve, sections, run)).equals(List.of("G1")),
                "a student's saved section matches the catalogue ignoring case");
        User dan = new User("dan.koh.2025", "Dan", Role.STUDENT, false, Set.of(), true);
        check(POLICY.visibleCatalog(dan, sections, run).isEmpty(), "an Unassigned student sees no section");
        check(POLICY.visibleCatalog(AMY, sections, null).isEmpty(), "with no run a student sees no section");
        User absent = new User("zed.2025", "Zed", Role.STUDENT, false, Set.of(), true);
        check(POLICY.visibleCatalog(absent, sections, run).isEmpty(), "a student missing from the run sees no section");
        StudentResult lost = student("zoe.2025", "Z5", 5);
        GradingRun other = new GradingRun("20261013-130000", LocalDateTime.of(2026, 10, 13, 13, 0), "src", List.of(lost));
        User zoe = new User("zoe.2025", "Zoe", Role.STUDENT, false, Set.of(), true);
        check(POLICY.visibleCatalog(zoe, sections, other).isEmpty(), "a section missing from the catalogue is not invented");
        for (User user : List.of(ADMIN, PROF_ALL, TA_G1, AMY)) {
            check(POLICY.visibleCatalog(user.withActive(false), sections, run).isEmpty(),
                    "an inactive " + user.role() + " sees no catalogue");
        }
        check(POLICY.visibleCatalog(null, sections, run).isEmpty(), "no user sees no catalogue");
    }

    // ---------------------------------------------------------------- fixtures

    private static GradingRun run() {
        List<StudentResult> students = new ArrayList<>();
        students.add(student(AMY_SAVED, "G1", 9));
        students.add(student("tan.2025", "G1", 4));
        students.add(student("eve.ng.2025", "g1", 6));
        students.add(student("amy.tan.2025x", "G2", 7));
        students.add(student("ben.lim.2025", "G2", 3));
        students.add(student("cara.ong.2025", "G3", 10));
        students.add(student("dan.koh.2025", StudentResult.UNASSIGNED_SECTION, 5));
        students.add(student("fay.2025", "G4", 8));
        return new GradingRun("20261013-120000", LocalDateTime.of(2026, 10, 13, 12, 0),
                "C:/synthetic/submissions", students);
    }

    private static StudentResult student(String username, String section, double awarded) {
        PartResult part = new PartResult("Q1a", "Q1", "Q1aTester", 10, awarded,
                awarded >= 10 ? GradeStatus.FULL_MARKS : GradeStatus.PARTIAL, List.of(), List.of(), "raw");
        return new StudentResult(username, section, List.of(new QuestionResult("Q1", 1, List.of(part))), 0,
                List.of(), List.of());
    }

    private static DiagnosticEntry entry(String student, String part, DiagnosticEntry.Severity severity, String code) {
        return DiagnosticEntry.builder("EXECUTION", code, severity).student(student).question("Q1").part(part).build();
    }

    private static User userWithRole(Role role, boolean active) {
        switch (role) {
            case ADMIN:
                return ADMIN.withActive(active);
            case PROFESSOR:
                return PROF_G23.withActive(active);
            case TA:
                return TA_G1.withActive(active);
            default:
                return AMY.withActive(active);
        }
    }

    private static List<String> names(GradingRun run) {
        return run.students().stream().map(StudentResult::username).toList();
    }

    private static List<String> ids(List<CourseSection> sections) {
        return sections.stream().map(CourseSection::id).toList();
    }

    private static Set<String> ci(Set<String> values) {
        Set<String> set = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        set.addAll(values);
        return set;
    }

    private static AccessDeniedException denied(Runnable action) {
        try {
            action.run();
            return null;
        } catch (AccessDeniedException e) {
            return e;
        }
    }

    private static boolean throwsUnsupported(Runnable action) {
        try {
            action.run();
            return false;
        } catch (UnsupportedOperationException e) {
            return true;
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
        checks++;
    }
}

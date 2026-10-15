package rbac;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import auth.PasswordHasher;
import config.AppConfig;

/**
 * Loading, validation, editing and writing of {@code users.csv} through {@link UserDirectory}, plus the
 * {@link AccessSettings} that locate it. Uses temporary files, synthetic users and synthetic passwords.
 */
public final class UserDirectoryTest {

    private static final String HEADER = "username,name,role,sections,active,password_hash";

    private static int checks;
    private static String hashA;
    private static String hashB;

    private UserDirectoryTest() {
    }

    public static void main(String[] args) throws Exception {
        hashA = PasswordHasher.hash("synthetic-pass-A".toCharArray());
        hashB = PasswordHasher.hash("synthetic-pass-B".toCharArray());
        Path root = Files.createTempDirectory("rbac-users-");
        try {
            SectionDirectory sections = sections(root);
            loading(root, sections);
            rejected(root, sections);
            missingFiles(root, sections);
            edits(root, sections);
            roundTrip(root, sections);
            settings(root);
        } finally {
            deleteTree(root);
        }
        System.out.println("UserDirectoryTest: " + checks + " checks passed.");
    }

    private static SectionDirectory sections(Path root) throws IOException {
        Path file = write(root, "sections.csv", "section,course,title", "G1,IS442,Monday", "G2,IS442,Wednesday",
                "G3,IS442,Friday");
        return SectionDirectory.load(file);
    }

    private static void loading(Path root, SectionDirectory sections) throws IOException {
        Path file = write(root, "users.csv",
                "\uFEFF# synthetic accounts for tests",
                "",
                "# the header may follow comment lines",
                HEADER,
                "admin.t,Test Admin,admin,*,yes," + hashA,
                "prof.all,\"Prof, All\",Professor,*,true," + hashB,
                "prof.g23,Prof Two,professor,G2;g3,y,",
                "",
                "ta.one,TA One,teaching-assistant, G1 ; ,yes," + hashA,
                "# a comment between users",
                "stu.one,Student One,student,G1,no," + hashA,
                "stu.two,,STUDENT,,,",
                "stu.three,Student Three,student",
                "old.admin,Old Admin,admin,G2,N,");
        UserDirectory directory = UserDirectory.load(file, sections);
        List<User> users = directory.users();
        check(users.stream().map(User::username).toList().equals(List.of("admin.t", "prof.all", "prof.g23", "ta.one",
                "stu.one", "stu.two", "stu.three", "old.admin")),
                "users load in file order, skipping BOM, comments, blank lines and the header");
        check(throwsUnsupported(() -> directory.users().add(users.get(0))), "users() is read-only");
        check(directory.sections() == sections, "the directory keeps its section catalogue");

        User admin = directory.find("admin.t").orElseThrow();
        check(admin.role() == Role.ADMIN && admin.allSections() && admin.active() && admin.displayName().equals("Test Admin"),
                "an admin row is read");
        check(directory.find("ADMIN.T").isPresent() && directory.find("  Admin.T  ").isPresent(),
                "find ignores case and surrounding spaces");
        check(directory.find("admin").isEmpty() && directory.find("admin.t2").isEmpty() && directory.find("").isEmpty()
                && directory.find(null).isEmpty(), "find needs the whole username");

        User coordinator = directory.find("prof.all").orElseThrow();
        check(coordinator.displayName().equals("Prof, All") && coordinator.role() == Role.PROFESSOR
                && coordinator.allSections() && coordinator.active(), "a quoted name, '*' and 'true' are read");
        User prof = directory.find("prof.g23").orElseThrow();
        check(!prof.allSections() && prof.sections().size() == 2 && prof.sections().contains("G2")
                && prof.sections().contains("G3") && prof.active(), "a professor's ';' list and 'y' are read");
        check(directory.passwordHash("prof.g23").isEmpty(), "a blank hash means no password");
        User ta = directory.find("ta.one").orElseThrow();
        check(ta.role() == Role.TA && ta.sections().equals(Set.of("G1")) && !ta.allSections(),
                "'teaching-assistant' and a padded, trailing-';' section list are read");
        User inactive = directory.find("stu.one").orElseThrow();
        check(!inactive.active() && inactive.role() == Role.STUDENT, "'no' marks an inactive account");
        check(directory.passwordHash("stu.one").orElse("").equals(hashA), "an inactive account keeps its hash");
        User blank = directory.find("stu.two").orElseThrow();
        check(blank.displayName().equals("stu.two") && blank.active() && blank.sections().isEmpty(),
                "blank name, sections and active cells take their defaults");
        check(directory.find("stu.three").map(User::active).orElse(false) && directory.passwordHash("stu.three").isEmpty(),
                "a short row with no active or hash cells is an active account without a password");
        User oldAdmin = directory.find("old.admin").orElseThrow();
        check(!oldAdmin.active() && oldAdmin.allSections() && oldAdmin.sections().isEmpty(),
                "an admin covers every section even when the row lists one; 'N' is inactive");

        check(directory.passwordHash("admin.t").orElse("").equals(hashA)
                && directory.passwordHash(" ADMIN.T ").orElse("").equals(hashA), "passwordHash finds the stored hash");
        check(directory.passwordHash("nobody").isEmpty() && directory.passwordHash(null).isEmpty(),
                "unknown users have no hash");
        check(directory.activeAdmins() == 1, "only active admins are counted");

        Path crlf = root.resolve("users-crlf.csv");
        Files.writeString(crlf, HEADER + "\r\nadmin.t,A,admin,*,yes," + hashA + "\r\nta.one,T,ta,G2,yes,\r\n",
                StandardCharsets.UTF_8);
        UserDirectory windows = UserDirectory.load(crlf, sections);
        check(windows.users().size() == 2 && windows.find("ta.one").map(u -> u.sections().equals(Set.of("G2"))).orElse(false),
                "CRLF files load");
        Path noHeader = write(root, "users-no-header.csv", "admin.t,A,admin,*,yes,");
        check(UserDirectory.load(noHeader, sections).users().size() == 1, "the header row is optional");
        Path empty = write(root, "users-empty.csv");
        check(UserDirectory.load(empty, sections).users().isEmpty(), "an empty users file loads with no users");
        Path headerOnly = write(root, "users-header.csv", "# comment", HEADER);
        UserDirectory none = UserDirectory.load(headerOnly, sections);
        check(none.users().isEmpty() && none.activeAdmins() == 0, "a header-only file has no users and no admins");
    }

    private static void rejected(Path root, SectionDirectory sections) throws IOException {
        rejects(root, sections, "duplicate username ignoring case", "line 3: duplicate username 'Admin.T'",
                HEADER, "admin.t,A,admin,*,yes,", "Admin.T,B,admin,*,yes,");
        rejects(root, sections, "duplicate username with padding", "duplicate username",
                HEADER, "ta.one,A,ta,G1,yes,", " ta.one ,B,ta,G2,yes,");
        rejects(root, sections, "unknown role", "Unknown role 'superuser'", HEADER, "x.user,X,superuser,G1,yes,");
        rejects(root, sections, "blank role", "Unknown role", HEADER, "x.user,X,,G1,yes,");
        rejects(root, sections, "TA with no sections", "needs at least one section", HEADER, "ta.x,X,ta,,yes,");
        rejects(root, sections, "TA with only separators", "needs at least one section", HEADER, "ta.x,X,ta, ; ;,yes,");
        rejects(root, sections, "'*' on a TA", "cannot cover every section", HEADER, "ta.x,X,ta,*,yes,");
        rejects(root, sections, "'*' on a student", "cannot cover every section", HEADER, "stu.x,X,student, * ,yes,");
        rejects(root, sections, "unknown section on a TA", "unknown section 'G9'", HEADER, "ta.x,X,ta,G1;G9,yes,");
        rejects(root, sections, "unknown section on a professor", "unknown section 'G9'", HEADER,
                "prof.x,X,professor,G9,yes,");
        rejects(root, sections, "unknown section on a student", "unknown section 'G9'", HEADER,
                "stu.x,X,student,G9,yes,");
        rejects(root, sections, "'*' mixed with a section", "unknown section '*'", HEADER, "prof.x,X,professor,*;G1,yes,");
        rejects(root, sections, "a comma-separated section list", "unknown section", HEADER,
                "ta.x,X,ta,\"G1,G2\",yes,");
        rejects(root, sections, "professor with no sections", "or * for every section", HEADER,
                "prof.x,X,professor,,yes,");
        rejects(root, sections, "bad active value", "active must be yes or no, not 'maybe'", HEADER,
                "ta.x,X,ta,G1,maybe,");
        rejects(root, sections, "numeric active value", "active must be yes or no", HEADER, "ta.x,X,ta,G1,1,");
        rejects(root, sections, "plain-text password", "is not a pbkdf2-sha256 hash", HEADER,
                "ta.x,X,ta,G1,yes,Synthetic-Plain-1");
        rejects(root, sections, "bcrypt hash", "is not a pbkdf2-sha256 hash", HEADER,
                "ta.x,X,ta,G1,yes,$2a$10$abcdefghijklmnopqrstuv");
        rejects(root, sections, "hash in another pbkdf2 format", "is not a pbkdf2-sha256 hash", HEADER,
                "ta.x,X,ta,G1,yes,pbkdf2$210000$AAAA$BBBB");
        rejects(root, sections, "upper-case hash prefix", "is not a pbkdf2-sha256 hash", HEADER,
                "ta.x,X,ta,G1,yes," + hashA.toUpperCase(java.util.Locale.ROOT));
        rejects(root, sections, "username with a space", "Invalid username", HEADER, "bad user,X,ta,G1,yes,");
        rejects(root, sections, "username starting with a dash", "Invalid username", HEADER, "-lead,X,ta,G1,yes,");
        rejects(root, sections, "header repeated after data", "line 3: Unknown role 'role'",
                HEADER, "ta.x,X,ta,G1,yes,", HEADER);
        rejects(root, sections, "malformed CSV", "Invalid CSV", HEADER, "ta.x,\"X,ta,G1,yes,");
        rejects(root, sections, "line numbers count comments and blank lines", "line 5:",
                "# one", "", HEADER, "ta.ok,X,ta,G1,yes,", "ta.bad,X,ta,G9,yes,");

        String leaked = "";
        try {
            UserDirectory.load(write(root, "plain.csv", HEADER, "ta.x,X,ta,G1,yes,Synthetic-Plain-1"), sections);
        } catch (IOException e) {
            leaked = e.getMessage();
        }
        check(!leaked.isEmpty() && !leaked.contains("Synthetic-Plain-1"),
                "a rejected password cell is not echoed in the error message");
    }

    private static void missingFiles(Path root, SectionDirectory sections) {
        check(failsWith(() -> UserDirectory.load(root.resolve("absent.csv"), sections), "Users file not found"),
                "a missing users file is an IOException");
        check(failsWith(() -> UserDirectory.load(null, sections), "not configured"),
                "an unconfigured users file is an IOException");
        check(failsWith(() -> UserDirectory.load(root, sections), "Users file not found"),
                "a directory is not a users file");
    }

    private static void edits(Path root, SectionDirectory sections) throws IOException {
        Path file = write(root, "edit.csv", HEADER,
                "admin.t,Admin,admin,*,yes," + hashA,
                "ta.one,TA One,ta,G1,yes," + hashA,
                "stu.one,Student,student,G1,yes,");
        UserDirectory original = UserDirectory.load(file, sections);

        User newTa = new User("ta.two", "TA Two", Role.TA, false, Set.of("G2", "G3"), true);
        UserDirectory added = original.withUser(newTa, null);
        check(added.find("TA.TWO").orElseThrow().equals(newTa) && added.passwordHash("ta.two").isEmpty(),
                "withUser adds a user without a password when the hash is null");
        check(original.find("ta.two").isEmpty() && original.users().size() == 3, "withUser leaves the original unchanged");
        check(added.users().get(3).username().equals("ta.two"), "new users are appended");

        UserDirectory withHash = added.withUser(newTa, hashB);
        check(withHash.passwordHash("ta.two").orElse("").equals(hashB), "withUser sets a new hash");
        User moved = new User("TA.ONE", "Renamed", Role.TA, false, Set.of("G2"), false);
        UserDirectory replaced = withHash.withUser(moved, null);
        check(replaced.users().size() == 4 && replaced.users().get(1).equals(moved),
                "replacing a user matches ignoring case and keeps their position");
        check(replaced.passwordHash("ta.one").orElse("").equals(hashA), "a null hash keeps the existing one");
        check(withHash.withUser(moved, "").passwordHash("ta.one").isEmpty(), "an empty hash removes the password");

        User promoted = new User("prof.new", "Prof", Role.PROFESSOR, true, Set.of(), true);
        check(original.withUser(promoted, null).find("prof.new").map(User::allSections).orElse(false),
                "a professor may be added with every section");
        User admin2 = new User("admin.two", "A2", Role.ADMIN, false, Set.of(), true);
        check(original.withUser(admin2, null).activeAdmins() == 2, "a second active admin is counted");
        check(original.withUser(original.find("admin.t").orElseThrow().withActive(false), null).activeAdmins() == 0,
                "deactivating the only admin leaves no active admin (callers must refuse this)");

        check(rejectsEdit(() -> original.withUser(new User("ta.x", "X", Role.TA, false, Set.of(), true), null),
                "needs at least one section"), "withUser rejects a TA with no section");
        check(rejectsEdit(() -> original.withUser(new User("ta.x", "X", Role.TA, true, Set.of(), true), null),
                "cannot cover every section"), "withUser rejects a TA covering every section");
        check(rejectsEdit(() -> original.withUser(
                original.find("ta.one").orElseThrow().withRole(Role.TA, true, Set.of()), null),
                "cannot cover every section"), "withUser rejects widening a TA to every section");
        check(rejectsEdit(() -> original.withUser(new User("ta.x", "X", Role.TA, false, Set.of("G7"), true), null),
                "unknown section 'G7'"), "withUser rejects an unknown section");
        check(rejectsEdit(() -> original.withUser(new User("prof.x", "X", Role.PROFESSOR, false, Set.of(), true), null),
                "or * for every section"), "withUser rejects a professor with no sections");
        check(rejectsEdit(() -> UserDirectory.validate(new User("stu.x", "X", Role.STUDENT, false, Set.of(), true), true,
                sections), "cannot cover every section"), "validate rejects '*' requested for a student");

        UserDirectory removed = withHash.withoutUser(" TA.TWO ");
        check(removed.find("ta.two").isEmpty() && removed.passwordHash("ta.two").isEmpty() && removed.users().size() == 3,
                "withoutUser removes ignoring case and spaces, with the hash");
        check(withHash.find("ta.two").isPresent(), "withoutUser leaves the original unchanged");
        check(withHash.withoutUser("nobody").users().equals(withHash.users())
                && withHash.withoutUser(null).users().equals(withHash.users()), "removing an unknown user changes nothing");
        check(original.withoutUser("admin.t").activeAdmins() == 0, "removing the only admin leaves none (callers must refuse)");

        UserDirectory empty = UserDirectory.empty(sections);
        check(empty.users().isEmpty() && empty.activeAdmins() == 0 && empty.sections() == sections,
                "an empty directory has no users");
        check(empty.withUser(newTa, hashA).find("ta.two").isPresent(), "an empty directory can be filled");
    }

    private static void roundTrip(Path root, SectionDirectory sections) throws IOException {
        UserDirectory start = UserDirectory.empty(sections)
                .withUser(new User("admin.t", "Admin, \"Chief\"", Role.ADMIN, true, Set.of(), true), hashA)
                .withUser(new User("prof.all", "Coordinator", Role.PROFESSOR, true, Set.of(), true), hashB)
                .withUser(new User("prof.g23", "Two Sections", Role.PROFESSOR, false, Set.of("g3", "G2"), true), null)
                .withUser(new User("ta.one", "Line\nBreak", Role.TA, false, Set.of("G1"), false), hashB)
                .withUser(new User("stu.one", "=cmd|' /C calc'!A0", Role.STUDENT, false, Set.of("G1"), false), hashA)
                .withUser(new User("stu.two", null, Role.STUDENT, false, Set.of(), true), null);
        Path nested = root.resolve("out").resolve("deeper").resolve("users.csv");
        start.write(nested);
        UserDirectory loaded = UserDirectory.load(nested, sections);
        check(loaded.users().equals(start.users()), "write then load keeps every user, field and order");
        for (User user : start.users()) {
            check(loaded.passwordHash(user.username()).equals(start.passwordHash(user.username())),
                    "write then load keeps the hash of " + user.username());
        }
        check(!loaded.find("ta.one").orElseThrow().active() && !loaded.find("stu.one").orElseThrow().active(),
                "inactive users stay inactive");
        check(loaded.find("ta.one").orElseThrow().displayName().equals("Line\nBreak")
                && loaded.find("admin.t").orElseThrow().displayName().equals("Admin, \"Chief\""),
                "names with commas, quotes and line breaks survive");
        check(loaded.find("stu.one").orElseThrow().displayName().equals("=cmd|' /C calc'!A0"),
                "formula-like names are stored verbatim (the CSV is not a spreadsheet export)");

        List<String> lines = Files.readAllLines(nested, StandardCharsets.UTF_8);
        check(lines.get(0).startsWith("#") && lines.get(1).startsWith("#") && lines.get(2).equals(HEADER),
                "the written file starts with comments and the header");
        check(lines.contains("prof.g23,Two Sections,professor,G2;g3,yes,"),
                "sections are written sorted and ';'-separated, with an empty hash cell");
        check(lines.contains("admin.t,\"Admin, \"\"Chief\"\"\",admin,*,yes," + hashA), "'*' and the hash are written");
        String raw = Files.readString(nested, StandardCharsets.UTF_8);
        check(raw.endsWith("\r\n") && !raw.contains("synthetic-pass"), "lines end in CRLF and no plaintext is written");

        loaded.withoutUser("stu.two").write(nested);
        UserDirectory second = UserDirectory.load(nested, sections);
        check(second.users().size() == 5 && second.find("stu.two").isEmpty(), "write replaces an existing file");
        second.write(nested);
        String once = Files.readString(nested, StandardCharsets.UTF_8);
        UserDirectory.load(nested, sections).write(nested);
        check(Files.readString(nested, StandardCharsets.UTF_8).equals(once), "writing is stable across round trips");
        try (Stream<Path> files = Files.list(nested.getParent())) {
            check(files.map(p -> p.getFileName().toString()).toList().equals(List.of("users.csv")),
                    "no temporary files are left behind");
        }
        Path fresh = Files.createTempFile(root, "users-", ".csv");
        UserDirectory.empty(sections).write(fresh);
        check(UserDirectory.load(fresh, sections).users().isEmpty(), "an empty directory writes a loadable file");
    }

    private static void settings(Path root) throws IOException {
        Path props = write(root, "app.properties", "rbac.users.file=conf/u.csv", "rbac.sections.file=conf/s.csv",
                "rbac.audit.file=logs/audit.csv", "rbac.session.minutes=45", "rbac.gui.login=Yes");
        AccessSettings custom = AccessSettings.from(AppConfig.load(props));
        check(custom.usersFile().equals(Path.of("conf/u.csv")) && custom.sectionsFile().equals(Path.of("conf/s.csv"))
                && custom.auditFile().equals(Path.of("logs/audit.csv")), "configured paths are used");
        check(custom.sessionTimeout().equals(Duration.ofMinutes(45)) && custom.guiLogin(), "minutes and gui.login are read");

        AccessSettings defaults = AccessSettings.from(AppConfig.load(write(root, "blank.properties", "# none")));
        check(defaults.usersFile().equals(Path.of("app/backend/config/users.csv"))
                && defaults.sectionsFile().equals(Path.of("app/backend/config/sections.csv"))
                && defaults.auditFile().equals(Path.of("output/audit/access-log.csv"))
                && defaults.sessionTimeout().equals(Duration.ofMinutes(60)) && !defaults.guiLogin(),
                "every access key has a default");
        for (String on : List.of("true", "on", "YES")) {
            check(AccessSettings.from(AppConfig.load(write(root, "on.properties", "rbac.gui.login=" + on))).guiLogin(),
                    "'" + on + "' turns the GUI login on");
        }
        for (String off : List.of("false", "no", "1", "maybe")) {
            check(!AccessSettings.from(AppConfig.load(write(root, "off.properties", "rbac.gui.login=" + off))).guiLogin(),
                    "'" + off + "' leaves the GUI login off");
        }
        for (String ok : List.of("1", "1440")) {
            check(AccessSettings.from(AppConfig.load(write(root, "ok.properties", "rbac.session.minutes=" + ok)))
                    .sessionTimeout().toMinutes() == Long.parseLong(ok), ok + " minutes is accepted");
        }
        for (String bad : List.of("0", "-5", "1441", "abc", "1.5", "99999999999999999999")) {
            boolean rejected = false;
            try {
                AccessSettings.from(AppConfig.load(write(root, "bad.properties", "rbac.session.minutes=" + bad)));
            } catch (IllegalStateException e) {
                rejected = e.getMessage().contains("rbac.session.minutes");
            }
            check(rejected, "session minutes '" + bad + "' is rejected");
        }
    }

    // ---------------------------------------------------------------- helpers

    private interface Action {
        void run() throws Exception;
    }

    private static void rejects(Path root, SectionDirectory sections, String label, String fragment, String... lines)
            throws IOException {
        Path file = write(root, "bad-" + Integer.toHexString(label.hashCode()) + ".csv", lines);
        String message = "";
        try {
            UserDirectory.load(file, sections);
        } catch (IOException e) {
            message = e.getMessage();
        }
        check(message.contains(fragment), "rejects " + label + " (message was: " + message + ")");
    }

    private static boolean rejectsEdit(Action action, String fragment) {
        try {
            action.run();
            return false;
        } catch (IllegalArgumentException e) {
            return e.getMessage().contains(fragment);
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean failsWith(Action action, String fragment) {
        try {
            action.run();
            return false;
        } catch (IOException e) {
            return e.getMessage().contains(fragment);
        } catch (Exception e) {
            return false;
        }
    }

    private static Path write(Path root, String name, String... lines) throws IOException {
        Path file = root.resolve(name);
        Files.writeString(file, lines.length == 0 ? "" : String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
        return file;
    }

    private static boolean throwsUnsupported(Runnable action) {
        try {
            action.run();
            return false;
        } catch (UnsupportedOperationException e) {
            return true;
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
        checks++;
    }
}

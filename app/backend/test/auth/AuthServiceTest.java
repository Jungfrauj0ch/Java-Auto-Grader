package auth;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import rbac.Role;
import rbac.SectionDirectory;
import rbac.User;
import rbac.UserDirectory;

/**
 * Password hashing, session expiry and sign-in (including lockout) of the {@code auth} package.
 * Time is driven by a mutable test clock; users and passwords are synthetic and live in temp files.
 */
public final class AuthServiceTest {

    private static final Instant T0 = Instant.parse("2026-10-14T05:00:00Z");
    private static final Duration IDLE = Duration.ofMinutes(30);
    private static final String ADMIN_PW = "Synthetic-Admin-Pass-1";
    private static final String TA_PW = "Synthetic-Ta-Pass-2";
    private static final String STUDENT_PW = "Synthetic-Student-Pass-3";

    private static int checks;

    private AuthServiceTest() {
    }

    /** A clock tests can move forwards and backwards. */
    private static final class MutableClock extends Clock {
        private volatile Instant now;

        MutableClock(Instant start) {
            now = start;
        }

        void advance(Duration step) {
            now = now.plus(step);
        }

        void set(Instant value) {
            now = value;
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    public static void main(String[] args) throws Exception {
        hashFormat();
        verification();
        malformedHashes();
        sessions();
        sessionLimits();
        Path root = Files.createTempDirectory("auth-service-");
        try {
            UserDirectory users = directory(root);
            signIn(users);
            lockout(users);
            liveDirectory(users);
            timing(users);
        } finally {
            deleteTree(root);
        }
        System.out.println("AuthServiceTest: " + checks + " checks passed.");
    }

    // ---------------------------------------------------------- PasswordHasher

    private static void hashFormat() {
        char[] password = "synthetic-pass-A".toCharArray();
        String hash = PasswordHasher.hash(password);
        check(hash.matches("pbkdf2-sha256\\$210000\\$[A-Za-z0-9+/]{22}\\$[A-Za-z0-9+/]{43}"),
                "hashes are pbkdf2-sha256$<iterations>$<salt>$<key> without padding (was: " + hash + ")");
        String[] parts = hash.split("\\$");
        check(parts.length == 4 && parts[0].equals(PasswordHasher.PREFIX)
                && Integer.parseInt(parts[1]) == PasswordHasher.DEFAULT_ITERATIONS, "prefix and work factor are recorded");
        check(Base64.getDecoder().decode(parts[2]).length == 16, "the salt is 16 bytes");
        check(Base64.getDecoder().decode(parts[3]).length == 32, "the derived key is 256 bits");
        check(!hash.contains(",") && !hash.contains("\"") && !hash.contains("\n"), "hashes are safe in a CSV cell");
        check(new String(password).equals("synthetic-pass-A"), "hashing leaves the caller's array for the caller to wipe");

        String again = PasswordHasher.hash("synthetic-pass-A".toCharArray());
        check(!again.equals(hash), "the same password hashes differently each time");
        check(!again.split("\\$")[2].equals(parts[2]), "every hash gets a fresh salt");
        Set<String> salts = new HashSet<>();
        for (int i = 0; i < 5; i++) {
            salts.add(PasswordHasher.hash(new char[] {'x'}, randomSalt(i), 1000).split("\\$")[2]);
        }
        check(salts.size() == 5, "different salts give different encodings");

        byte[] salt = randomSalt(42);
        String fixed = PasswordHasher.hash("synthetic".toCharArray(), salt, 1000);
        check(fixed.equals(PasswordHasher.hash("synthetic".toCharArray(), salt, 1000)),
                "a fixed salt and work factor give a deterministic hash");
        check(!fixed.equals(PasswordHasher.hash("synthetic".toCharArray(), salt, 1001)),
                "the work factor changes the key");
        check(fixed.startsWith("pbkdf2-sha256$1000$"), "a custom work factor is recorded");
    }

    private static void verification() {
        String hash = PasswordHasher.hash("synthetic-pass-A".toCharArray());
        check(PasswordHasher.verify("synthetic-pass-A".toCharArray(), hash), "the right password verifies");
        for (String wrong : List.of("synthetic-pass-a", "synthetic-pass-", "synthetic-pass-AA", " synthetic-pass-A",
                "synthetic-pass-A ", "", "synthetic-pass-B")) {
            check(!PasswordHasher.verify(wrong.toCharArray(), hash), "'" + wrong + "' does not verify");
        }
        check(!PasswordHasher.verify(null, hash), "a null password does not verify");
        check(!PasswordHasher.verify("x".toCharArray(), null), "a null hash does not verify");

        String unicode = "p\u00E4ssw\u00F6rd-\u2713-\uD83D\uDD12";
        String unicodeHash = PasswordHasher.hash(unicode.toCharArray());
        check(PasswordHasher.verify(unicode.toCharArray(), unicodeHash), "non-ASCII passwords verify");
        check(!PasswordHasher.verify("passw\u00F6rd-\u2713-\uD83D\uDD12".toCharArray(), unicodeHash),
                "a near-miss non-ASCII password does not verify");

        String legacy = PasswordHasher.hash("synthetic-old".toCharArray(), randomSalt(7), 1000);
        check(PasswordHasher.verify("synthetic-old".toCharArray(), legacy),
                "a hash with a different work factor still verifies");

        String[] parts = hash.split("\\$");
        String otherSalt = Base64.getEncoder().withoutPadding().encodeToString(randomSalt(9));
        check(!PasswordHasher.verify("synthetic-pass-A".toCharArray(), parts[0] + "$" + parts[1] + "$" + otherSalt + "$" + parts[3]),
                "a swapped salt does not verify");
        check(!PasswordHasher.verify("synthetic-pass-A".toCharArray(), parts[0] + "$210001$" + parts[2] + "$" + parts[3]),
                "a changed work factor does not verify");
        char[] key = parts[3].toCharArray();
        key[10] = key[10] == 'A' ? 'B' : 'A';
        check(!PasswordHasher.verify("synthetic-pass-A".toCharArray(), parts[0] + "$" + parts[1] + "$" + parts[2] + "$"
                + new String(key)), "a tampered key does not verify");

        char[] burned = "synthetic".toCharArray();
        PasswordHasher.burnTime(burned);
        PasswordHasher.burnTime(null);
        check(new String(burned).equals("synthetic"), "burnTime runs without throwing or touching the array");
    }

    private static void malformedHashes() {
        String hash = PasswordHasher.hash("synthetic-pass-A".toCharArray(), randomSalt(3), 1000);
        String[] p = hash.split("\\$");
        String pre = p[0] + "$";
        List<String> malformed = new ArrayList<>(List.of(
                "", "$", "$$$", "pbkdf2-sha256", "pbkdf2-sha256$", "pbkdf2-sha256$1000",
                "pbkdf2$" + p[1] + "$" + p[2] + "$" + p[3],
                "PBKDF2-SHA256$" + p[1] + "$" + p[2] + "$" + p[3],
                "pbkdf2-sha1$" + p[1] + "$" + p[2] + "$" + p[3],
                "$" + hash, " " + hash, hash + " ", hash + "\n", hash + "$extra",
                pre + p[1] + "$" + p[2],
                pre + "$" + p[2] + "$" + p[3],
                pre + "0$" + p[2] + "$" + p[3],
                pre + "-1$" + p[2] + "$" + p[3],
                pre + "abc$" + p[2] + "$" + p[3],
                pre + " 1000$" + p[2] + "$" + p[3],
                pre + "0x10$" + p[2] + "$" + p[3],
                pre + "1e3$" + p[2] + "$" + p[3],
                pre + "99999999999$" + p[2] + "$" + p[3],
                pre + "2147483648$" + p[2] + "$" + p[3],
                pre + p[1] + "$$" + p[3],
                pre + p[1] + "$@@@@$" + p[3],
                pre + p[1] + "$a$" + p[3],
                pre + p[1] + "$" + p[2] + "$!!!!",
                pre + p[1] + "$" + p[2] + "$a",
                pre + p[1] + "$" + p[2] + "$" + p[3].substring(0, p[3].length() - 4),
                pre + p[1] + "$" + p[2] + "$" + p[3] + "AAAA"));
        for (String bad : malformed) {
            boolean result;
            try {
                result = PasswordHasher.verify("synthetic-pass-A".toCharArray(), bad);
            } catch (RuntimeException e) {
                throw new AssertionError("verify threw " + e + " for malformed hash '" + bad + "'", e);
            }
            check(!result, "malformed hash '" + bad.replace("\n", "\\n") + "' is rejected without throwing");
        }

        for (String absurd : List.of("2147483647", "5000001", "1000000000")) {
            long started = System.nanoTime();
            boolean result = PasswordHasher.verify("x".toCharArray(), pre + absurd + "$" + p[2] + "$" + p[3]);
            long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            check(!result && millis < 1000, "an absurd work factor " + absurd + " is refused before hashing (" + millis + " ms)");
        }

        Random random = new Random(20261014L);
        String[] prefixes = {"pbkdf2-sha256", "pbkdf2", "", "x", "pbkdf2-sha256 "};
        String[] counts = {"1", "0", "-1", "abc", "", "2147483648", "12", "+3", "\u0661\u0662"};
        String alphabet = "ABCxyz019+/=-_$!@ \t\u00E9";
        for (int i = 0; i < 300; i++) {
            StringBuilder text = new StringBuilder(prefixes[random.nextInt(prefixes.length)]);
            int extra = random.nextInt(5);
            for (int part = 0; part < extra; part++) {
                text.append('$');
                if (part == 0) {
                    text.append(counts[random.nextInt(counts.length)]);
                } else {
                    for (int c = random.nextInt(30); c > 0; c--) {
                        text.append(alphabet.charAt(random.nextInt(alphabet.length())));
                    }
                }
            }
            try {
                PasswordHasher.verify("synthetic".toCharArray(), text.toString());
            } catch (RuntimeException e) {
                throw new AssertionError("verify threw " + e + " for '" + text + "'", e);
            }
        }
        check(true, "300 random malformed hashes never throw");
    }

    // ---------------------------------------------------------- SessionManager

    private static void sessions() {
        check(rejectsTimeout(Duration.ZERO) && rejectsTimeout(Duration.ofSeconds(-1)), "the idle timeout must be positive");
        MutableClock clock = new MutableClock(T0);
        SessionManager manager = new SessionManager(IDLE, clock);
        check(manager.idleTimeout().equals(IDLE), "the idle timeout is kept");

        Session session = manager.create("ta.one");
        check(session.token().matches("[A-Za-z0-9_-]{43}") && session.csrfToken().matches("[A-Za-z0-9_-]{43}"),
                "tokens are 32 random bytes in unpadded base64url");
        check(!session.token().equals(session.csrfToken()), "the CSRF token differs from the session token");
        check(session.username().equals("ta.one") && session.createdAt().equals(T0)
                && session.expiresAt().equals(T0.plus(IDLE)), "a new session expires one idle period after sign-in");

        clock.advance(Duration.ofMinutes(20));
        Session touched = manager.find(session.token()).orElseThrow();
        check(touched.expiresAt().equals(T0.plus(Duration.ofMinutes(50))), "using a session slides its expiry");
        check(touched.createdAt().equals(T0) && touched.token().equals(session.token())
                && touched.csrfToken().equals(session.csrfToken()) && touched.username().equals("ta.one"),
                "sliding keeps the session identity");
        clock.advance(IDLE.minusMillis(1));
        check(manager.find(session.token()).isPresent(), "a session used just before expiry is still live");
        clock.advance(IDLE);
        check(manager.find(session.token()).isEmpty(), "a session idle for exactly the timeout has expired");
        clock.set(T0);
        check(manager.find(session.token()).isEmpty(), "an expired session does not come back when the clock moves back");

        clock.set(T0);
        Session idle = manager.create("stu.one");
        clock.advance(IDLE.minusMillis(1));
        check(manager.activeCount() == 1, "activeCount counts live sessions");
        clock.advance(Duration.ofMillis(1));
        check(manager.activeCount() == 0 && manager.find(idle.token()).isEmpty(), "unused sessions expire on time");

        clock.set(T0);
        Session a = manager.create("ta.one");
        Session b = manager.create("TA.ONE");
        Session c = manager.create("stu.one");
        Session d = manager.create("ta.one");
        manager.invalidate(a.token());
        check(manager.find(a.token()).isEmpty() && manager.find(b.token()).isPresent(), "invalidate ends one session only");
        manager.invalidate(a.token());
        manager.invalidate(null);
        manager.invalidate("");
        manager.invalidate("not-a-token");
        check(manager.activeCount() == 3, "invalidating unknown or empty tokens changes nothing");
        manager.invalidateUser("Ta.One");
        check(manager.find(b.token()).isEmpty() && manager.find(d.token()).isEmpty(),
                "invalidateUser ends every session of that user, ignoring case");
        check(manager.find(c.token()).isPresent(), "invalidateUser leaves other users signed in");
        manager.invalidateUser(null);
        manager.invalidateUser("nobody");
        check(manager.activeCount() == 1, "invalidateUser with unknown names changes nothing");

        String token = c.token();
        List<String> forged = List.of("", " ", token + "x", token.substring(1), " " + token, token + " ",
                token.toUpperCase(java.util.Locale.ROOT), c.csrfToken(), "a".repeat(128), "a".repeat(129),
                token.repeat(4), "x".repeat(100_000), token.substring(0, 42) + (token.charAt(42) == 'A' ? 'B' : 'A'));
        for (String bad : forged) {
            check(!bad.equals(token) && manager.find(bad).isEmpty(), "token '" + abbreviate(bad) + "' finds nothing");
        }
        check(manager.find(null).isEmpty(), "a null token finds nothing");
        check(manager.find(token).isPresent(), "the real token still works after the forgeries");

        check(SessionManager.tokensMatch(c.csrfToken(), c.csrfToken()), "tokensMatch accepts an equal token");
        check(SessionManager.tokensMatch(c.csrfToken(), new String(c.csrfToken().toCharArray())),
                "tokensMatch compares contents, not identity");
        check(!SessionManager.tokensMatch(c.csrfToken(), c.token()), "tokensMatch refuses a different token");
        check(!SessionManager.tokensMatch(c.csrfToken(), c.csrfToken().substring(1)), "tokensMatch refuses a shorter token");
        check(!SessionManager.tokensMatch(c.csrfToken(), c.csrfToken() + "x"), "tokensMatch refuses a longer token");
        check(!SessionManager.tokensMatch(c.csrfToken(), "") && !SessionManager.tokensMatch(c.csrfToken(), null)
                && !SessionManager.tokensMatch(null, c.csrfToken()) && !SessionManager.tokensMatch(null, null),
                "tokensMatch refuses missing tokens");
    }

    private static void sessionLimits() throws Exception {
        MutableClock clock = new MutableClock(T0);
        SessionManager manager = new SessionManager(IDLE, clock);
        Set<String> tokens = new HashSet<>();
        Set<String> csrf = new HashSet<>();
        for (int i = 0; i < 10_000; i++) {
            Session s = manager.create("user" + (i % 7));
            tokens.add(s.token());
            csrf.add(s.csrfToken());
        }
        check(tokens.size() == 10_000 && csrf.size() == 10_000, "10,000 sessions get 10,000 distinct tokens");
        tokens.retainAll(csrf);
        check(tokens.isEmpty(), "no session token is ever another session's CSRF token");
        boolean full = false;
        try {
            manager.create("one.more");
        } catch (IllegalStateException e) {
            full = e.getMessage().contains("Too many");
        }
        check(full, "the session table is capped");
        clock.advance(IDLE);
        check(manager.create("one.more").username().equals("one.more") && manager.activeCount() == 1,
                "expired sessions are purged to make room");

        SessionManager shared = new SessionManager(IDLE, clock);
        Set<String> concurrent = ConcurrentHashMap.newKeySet();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<?>> jobs = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                int thread = t;
                jobs.add(pool.submit(() -> {
                    for (int i = 0; i < 250; i++) {
                        Session s = shared.create("t" + thread);
                        concurrent.add(s.token());
                        if (shared.find(s.token()).isEmpty()) {
                            throw new AssertionError("a fresh session was not found");
                        }
                    }
                }));
            }
            for (Future<?> job : jobs) {
                job.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        check(concurrent.size() == 2000 && shared.activeCount() == 2000, "concurrent sign-ins get distinct live sessions");
    }

    // ------------------------------------------------------------- AuthService

    private static UserDirectory directory(Path root) throws IOException {
        Path sectionsFile = root.resolve("sections.csv");
        Files.writeString(sectionsFile, "section,course,title\nG1,IS442,Monday\nG2,IS442,Wednesday\n",
                StandardCharsets.UTF_8);
        Path usersFile = root.resolve("users.csv");
        Files.writeString(usersFile, String.join("\n",
                "username,name,role,sections,active,password_hash",
                "admin.t,Admin,admin,*,yes," + PasswordHasher.hash(ADMIN_PW.toCharArray()),
                "ta.one,TA One,ta,G1,yes," + PasswordHasher.hash(TA_PW.toCharArray()),
                "stu.one,Student One,student,G1,yes," + PasswordHasher.hash(STUDENT_PW.toCharArray()),
                "stu.off,Former Student,student,G2,no," + PasswordHasher.hash(STUDENT_PW.toCharArray()),
                "no.pass,No Password,ta,G2,yes,") + "\n", StandardCharsets.UTF_8);
        return UserDirectory.load(usersFile, SectionDirectory.load(sectionsFile));
    }

    private static void signIn(UserDirectory users) {
        MutableClock clock = new MutableClock(T0);
        SessionManager sessions = new SessionManager(IDLE, clock);
        AuthService auth = new AuthService(() -> users, sessions, clock);
        check(auth.sessions() == sessions, "the service exposes its session manager");

        char[] password = TA_PW.toCharArray();
        AuthService.LoginResult ok = auth.login("ta.one", password);
        check(ok.ok() && !ok.locked(), "the right password signs in");
        check(allZero(password), "the password array is wiped after a successful sign-in");
        Session session = ok.session().orElseThrow();
        check(session.username().equals("ta.one") && session.createdAt().equals(T0), "the session belongs to the user");
        check(sessions.find(session.token()).isPresent(), "the session is registered with the manager");
        check(auth.currentUser(session).map(User::role).orElse(null) == Role.TA, "currentUser resolves the session");

        AuthService.LoginResult padded = auth.login("  TA.ONE ", TA_PW.toCharArray());
        check(padded.ok() && padded.session().orElseThrow().username().equals("ta.one"),
                "usernames are matched ignoring case and spaces, and sessions use the stored spelling");
        check(!padded.session().orElseThrow().token().equals(session.token()), "each sign-in gets a new session");

        AuthService.LoginResult wrong = auth.login("stu.one", "Synthetic-Wrong-9".toCharArray());
        AuthService.LoginResult unknown = auth.login("nobody.here", STUDENT_PW.toCharArray());
        AuthService.LoginResult inactive = auth.login("stu.off", STUDENT_PW.toCharArray());
        AuthService.LoginResult noHash = auth.login("no.pass", "".toCharArray());
        AuthService.LoginResult anonymous = auth.login(null, null);
        AuthService.LoginResult empty = auth.login("", new char[0]);
        AuthService.LoginResult expected = new AuthService.LoginResult(Optional.empty(), false);
        for (AuthService.LoginResult failure : List.of(wrong, unknown, inactive, noHash, anonymous, empty)) {
            check(failure.equals(expected), "every failure looks the same: " + failure);
        }
        check(!wrong.ok() && wrong.session().isEmpty(), "a failure carries no session");
        check(sessions.activeCount() == 2, "failed sign-ins create no sessions");

        for (String[] attempt : new String[][] {{"stu.one", "wrong"}, {"nobody.here", "x"}, {"stu.off", STUDENT_PW},
                {"no.pass", "anything"}}) {
            char[] secret = attempt[1].toCharArray();
            auth.login(attempt[0], secret);
            check(allZero(secret), "the password array is wiped after a failed sign-in as " + attempt[0]);
        }

        auth.logout(session.token());
        check(sessions.find(session.token()).isEmpty(), "logout ends the session");
        check(sessions.find(padded.session().orElseThrow().token()).isPresent(), "logout leaves other sessions alone");
        auth.logout(null);
        auth.logout("unknown");
        check(true, "logout with a missing token is harmless");

        clock.advance(IDLE);
        check(sessions.find(padded.session().orElseThrow().token()).isEmpty(), "sessions from sign-in expire when idle");
    }

    private static void lockout(UserDirectory users) {
        MutableClock clock = new MutableClock(T0);
        AuthService auth = new AuthService(() -> users, new SessionManager(IDLE, clock), clock);
        check(AuthService.MAX_FAILURES == 5 && AuthService.LOCKOUT.equals(Duration.ofMinutes(5)),
                "five failures lock an account for five minutes");

        for (int i = 1; i <= 4; i++) {
            check(!auth.login("stu.one", ("wrong-" + i).toCharArray()).locked(), "failure " + i + " does not lock");
        }
        AuthService.LoginResult fifth = auth.login("stu.one", "wrong-5".toCharArray());
        check(!fifth.ok() && fifth.locked(), "the fifth failure locks the account");
        char[] right = STUDENT_PW.toCharArray();
        AuthService.LoginResult blocked = auth.login("stu.one", right);
        check(!blocked.ok() && blocked.locked(), "a locked account refuses even the right password");
        check(allZero(right), "the password array is wiped when the account is locked");
        check(auth.login("STU.ONE", STUDENT_PW.toCharArray()).locked() && auth.login(" stu.one ", STUDENT_PW.toCharArray()).locked(),
                "the lock applies whatever the username's case or padding");
        check(auth.login("ta.one", TA_PW.toCharArray()).ok(), "locking one account leaves others usable");

        clock.advance(Duration.ofMinutes(4));
        check(auth.login("stu.one", STUDENT_PW.toCharArray()).locked(), "attempts during the lock keep failing");
        clock.advance(Duration.ofSeconds(59));
        check(auth.login("stu.one", STUDENT_PW.toCharArray()).locked(), "the lock holds until the full period ends");
        clock.advance(Duration.ofSeconds(1));
        AuthService.LoginResult after = auth.login("stu.one", STUDENT_PW.toCharArray());
        check(after.ok() && !after.locked(), "attempts during the lock did not extend it; it lifts after five minutes");

        for (int i = 1; i <= 4; i++) {
            check(!auth.login("stu.one", ("again-" + i).toCharArray()).locked(),
                    "a successful sign-in reset the count (failure " + i + ")");
        }
        clock.advance(Duration.ofMinutes(15));
        check(auth.login("stu.one", "late".toCharArray()).locked(),
                "failures exactly fifteen minutes apart still count together");
        clock.advance(AuthService.LOCKOUT);
        check(!auth.login("stu.one", "fresh-1".toCharArray()).locked(), "the first failure after a lock starts a new count");
        for (int i = 2; i <= 4; i++) {
            check(!auth.login("stu.one", ("fresh-" + i).toCharArray()).locked(), "post-lock failure " + i + " does not lock");
        }
        check(auth.login("stu.one", "fresh-5".toCharArray()).locked(), "five more failures lock again");

        clock.advance(AuthService.LOCKOUT);
        check(auth.login("stu.one", STUDENT_PW.toCharArray()).ok(), "the second lock lifts too");
        for (int i = 1; i <= 4; i++) {
            auth.login("stu.one", ("window-" + i).toCharArray());
        }
        clock.advance(Duration.ofMinutes(15).plusSeconds(1));
        check(!auth.login("stu.one", "window-5".toCharArray()).locked(), "failures older than fifteen minutes are forgotten");
        for (int i = 6; i <= 8; i++) {
            check(!auth.login("stu.one", ("window-" + i).toCharArray()).locked(), "the new window counts from one (" + i + ")");
        }
        check(auth.login("stu.one", "window-9".toCharArray()).locked(), "the fifth failure in the new window locks");

        for (int i = 1; i <= 4; i++) {
            check(!auth.login("Ghost.User", "x".toCharArray()).locked(), "unknown user failure " + i + " does not lock");
        }
        check(auth.login("ghost.user", "x".toCharArray()).locked(),
                "unknown users lock exactly like real ones, so the lock flag reveals nothing");
        for (int i = 1; i <= 5; i++) {
            auth.login("stu.off", STUDENT_PW.toCharArray());
        }
        check(auth.login("stu.off", STUDENT_PW.toCharArray()).locked(), "deactivated accounts lock like the rest");
    }

    private static void liveDirectory(UserDirectory users) {
        MutableClock clock = new MutableClock(T0);
        SessionManager sessions = new SessionManager(IDLE, clock);
        AtomicReference<UserDirectory> current = new AtomicReference<>(users);
        AtomicInteger reads = new AtomicInteger();
        AuthService auth = new AuthService(() -> {
            reads.incrementAndGet();
            return current.get();
        }, sessions, clock);
        check(reads.get() == 0, "the directory is read lazily");

        Session session = auth.login("ta.one", TA_PW.toCharArray()).session().orElseThrow();
        User ta = users.find("ta.one").orElseThrow();
        check(auth.currentUser(session).orElseThrow().equals(ta), "currentUser returns the stored user");

        current.set(users.withUser(ta.withActive(false), null));
        check(auth.currentUser(session).isEmpty(), "deactivation takes effect on the next request");
        check(sessions.find(session.token()).isPresent(), "the session itself survives until it is invalidated");
        check(!auth.login("ta.one", TA_PW.toCharArray()).ok(), "a deactivated user cannot sign in again");
        current.set(users);
        check(auth.currentUser(session).isPresent(), "reactivation restores access to a live session");

        current.set(users.withUser(ta.withRole(Role.TA, false, Set.of("G2")), null));
        check(auth.currentUser(session).orElseThrow().sections().equals(Set.of("G2")), "section changes apply at once");
        current.set(users.withUser(ta.withRole(Role.STUDENT, false, Set.of("G1")), null));
        check(auth.currentUser(session).orElseThrow().role() == Role.STUDENT, "role changes apply at once");
        current.set(users.withoutUser("ta.one"));
        check(auth.currentUser(session).isEmpty(), "a removed user loses access at once");
        check(auth.currentUser(null).isEmpty(), "no session means no user");

        current.set(users.withUser(ta, PasswordHasher.hash("Synthetic-New-Pass-4".toCharArray())));
        check(!auth.login("ta.one", TA_PW.toCharArray()).ok(), "the old password stops working after a reset");
        check(auth.login("ta.one", "Synthetic-New-Pass-4".toCharArray()).ok(), "the new password works after a reset");
        sessions.invalidateUser("ta.one");
        check(sessions.find(session.token()).isEmpty(), "invalidateUser signs the user out everywhere");
        check(reads.get() >= 10, "every sign-in and lookup re-reads the directory");
    }

    private static void timing(UserDirectory users) {
        MutableClock clock = new MutableClock(T0);
        AuthService auth = new AuthService(() -> users, new SessionManager(IDLE, clock), clock);
        auth.login("ta.one", "warm-up".toCharArray());
        long wrong = Long.MAX_VALUE;
        long unknown = Long.MAX_VALUE;
        long noHash = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            clock.advance(Duration.ofHours(1));
            wrong = Math.min(wrong, time(() -> auth.login("ta.one", "Synthetic-Wrong".toCharArray())));
            unknown = Math.min(unknown, time(() -> auth.login("unknown." + System.nanoTime(), "Synthetic-Wrong".toCharArray())));
            noHash = Math.min(noHash, time(() -> auth.login("no.pass", "Synthetic-Wrong".toCharArray())));
        }
        check(unknown * 4 >= wrong && noHash * 4 >= wrong,
                "unknown users and password-less accounts cost a real hash check (wrong " + wrong / 1_000_000
                        + " ms, unknown " + unknown / 1_000_000 + " ms, no hash " + noHash / 1_000_000 + " ms)");
    }

    // ---------------------------------------------------------------- helpers

    private static long time(Runnable action) {
        long started = System.nanoTime();
        action.run();
        return System.nanoTime() - started;
    }

    private static boolean rejectsTimeout(Duration timeout) {
        try {
            new SessionManager(timeout, Clock.systemUTC());
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    private static byte[] randomSalt(long seed) {
        byte[] salt = new byte[16];
        new Random(seed).nextBytes(salt);
        return salt;
    }

    private static boolean allZero(char[] value) {
        char[] zeros = new char[value.length];
        return value.length > 0 && Arrays.equals(value, zeros);
    }

    private static String abbreviate(String value) {
        return value.length() > 40 ? value.substring(0, 20) + "...(" + value.length() + " chars)" : value;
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

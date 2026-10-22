package auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import rbac.User;
import rbac.UserDirectory;

/**
 * Signs users in and resolves sessions back to users.
 *
 * <ul>
 *   <li>Unknown users, wrong passwords, deactivated accounts and locked accounts all get the same
 *       generic failure, and unknown users cost the same hashing time as real ones.</li>
 *   <li>After {@value #MAX_FAILURES} failed attempts an account is locked for
 *       {@link #LOCKOUT}, which stops password guessing against the local server.</li>
 *   <li>The password array is wiped after use.</li>
 * </ul>
 * The directory is supplied lazily so changes made in the admin screen apply to the next sign-in.
 */
public final class AuthService {

    static final int MAX_FAILURES = 5;
    static final Duration LOCKOUT = Duration.ofMinutes(5);
    private static final Duration FAILURE_WINDOW = Duration.ofMinutes(15);

    /** Recent failures for one username. */
    private record Failures(int count, Instant first, Instant lockedUntil) {
    }

    private final Supplier<UserDirectory> directory;
    private final SessionManager sessions;
    private final Clock clock;
    private final Map<String, Failures> failures = new ConcurrentHashMap<>();

    public AuthService(Supplier<UserDirectory> directory, SessionManager sessions, Clock clock) {
        this.directory = directory;
        this.sessions = sessions;
        this.clock = clock;
    }

    public SessionManager sessions() {
        return sessions;
    }

    /** Outcome of a sign-in attempt. {@code session} is present only on success. */
    public record LoginResult(Optional<Session> session, boolean locked) {
        public boolean ok() {
            return session.isPresent();
        }
    }

    public LoginResult login(String username, char[] password) {
        try {
            String name = username == null ? "" : username.trim();
            String key = name.toLowerCase(Locale.ROOT);
            Instant now = clock.instant();
            Failures recent = failures.get(key);
            if (recent != null && recent.lockedUntil() != null && now.isBefore(recent.lockedUntil())) {
                PasswordHasher.burnTime(password);
                return new LoginResult(Optional.empty(), true);
            }

            UserDirectory users = directory.get();
            Optional<User> user = users.find(name);
            Optional<String> hash = users.passwordHash(name);
            boolean valid;
            if (user.isEmpty() || hash.isEmpty()) {
                PasswordHasher.burnTime(password);
                valid = false;
            } else {
                valid = PasswordHasher.verify(password, hash.get()) && user.get().active();
            }

            if (!valid) {
                return new LoginResult(Optional.empty(), recordFailure(key, now));
            }
            failures.remove(key);
            return new LoginResult(Optional.of(sessions.create(user.get().username())), false);
        } finally {
            if (password != null) {
                Arrays.fill(password, '\0');
            }
        }
    }

    /** The active user behind a session, looked up fresh; empty if the session or account is gone. */
    public Optional<User> currentUser(Session session) {
        if (session == null) {
            return Optional.empty();
        }
        return directory.get().find(session.username()).filter(User::active);
    }

    public void logout(String token) {
        sessions.invalidate(token);
    }

    private boolean recordFailure(String key, Instant now) {
        Failures updated = failures.compute(key, (k, old) -> {
            if (old == null || old.first().plus(FAILURE_WINDOW).isBefore(now)
                    || (old.lockedUntil() != null && !now.isBefore(old.lockedUntil()))) {
                return new Failures(1, now, null);
            }
            int count = old.count() + 1;
            return new Failures(count, old.first(), count >= MAX_FAILURES ? now.plus(LOCKOUT) : null);
        });
        if (failures.size() > 10_000) {
            failures.entrySet().removeIf(e -> e.getValue().first().plus(FAILURE_WINDOW).isBefore(now));
        }
        return updated.lockedUntil() != null;
    }
}

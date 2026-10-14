package auth;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory sessions with idle expiry. Tokens are 32 random bytes; sessions are keyed by a SHA-256
 * digest of the token so a heap dump does not reveal usable cookies. The {@link Clock} is injected
 * so tests can move time forward.
 */
public final class SessionManager {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int MAX_SESSIONS = 10_000;

    private final Duration idleTimeout;
    private final Clock clock;
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    public SessionManager(Duration idleTimeout, Clock clock) {
        if (idleTimeout.isNegative() || idleTimeout.isZero()) {
            throw new IllegalArgumentException("Session timeout must be positive");
        }
        this.idleTimeout = idleTimeout;
        this.clock = clock;
    }

    public Duration idleTimeout() {
        return idleTimeout;
    }

    public Session create(String username) {
        purgeExpired();
        if (sessions.size() >= MAX_SESSIONS) {
            throw new IllegalStateException("Too many active sessions");
        }
        Instant now = clock.instant();
        Session session = new Session(randomToken(), randomToken(), username, now, now.plus(idleTimeout));
        sessions.put(digest(session.token()), session);
        return session;
    }

    /** The live session for a token, with its expiry extended; empty if unknown or expired. */
    public Optional<Session> find(String token) {
        if (token == null || token.isEmpty() || token.length() > 128) {
            return Optional.empty();
        }
        String key = digest(token);
        Session session = sessions.get(key);
        if (session == null) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        if (!now.isBefore(session.expiresAt())) {
            sessions.remove(key);
            return Optional.empty();
        }
        Session touched = session.touch(now.plus(idleTimeout));
        sessions.put(key, touched);
        return Optional.of(touched);
    }

    public void invalidate(String token) {
        if (token != null && !token.isEmpty()) {
            sessions.remove(digest(token));
        }
    }

    /** Signs a user out everywhere, e.g. after deactivation or a password reset. */
    public void invalidateUser(String username) {
        sessions.values().removeIf(s -> s.username().equalsIgnoreCase(username));
    }

    public int activeCount() {
        purgeExpired();
        return sessions.size();
    }

    private void purgeExpired() {
        Instant now = clock.instant();
        sessions.values().removeIf(s -> !now.isBefore(s.expiresAt()));
    }

    /** Constant-time comparison for CSRF tokens. */
    public static boolean tokensMatch(String expected, String supplied) {
        if (expected == null || supplied == null) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8));
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String digest(String token) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}

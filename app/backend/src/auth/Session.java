package auth;

import java.time.Instant;

/**
 * A signed-in browser or desktop session. Only the username is kept: the current {@link rbac.User}
 * is looked up again on every request, so a role change or deactivation takes effect at once.
 *
 * @param token      random bearer secret (session cookie value)
 * @param csrfToken  random secret the client must echo on state-changing requests
 * @param username   who signed in
 * @param createdAt  sign-in time
 * @param expiresAt  idle expiry; extended on each use
 */
public record Session(String token, String csrfToken, String username, Instant createdAt, Instant expiresAt) {

    Session touch(Instant newExpiry) {
        return new Session(token, csrfToken, username, createdAt, newExpiry);
    }
}

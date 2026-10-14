/**
 * Sign-in for the web dashboard and the Swing GUI: PBKDF2 {@link auth.PasswordHasher password hashes},
 * expiring {@link auth.SessionManager sessions} and an {@link auth.AuthService} with lockout after
 * repeated failures. Who may do what is decided by the {@code rbac} package.
 */
package auth;

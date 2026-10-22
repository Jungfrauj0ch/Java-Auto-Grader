package auth;

import java.io.Console;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Password hashing with PBKDF2-HMAC-SHA256 and a random 16-byte salt. Hashes are stored as
 * {@code pbkdf2-sha256$<iterations>$<base64 salt>$<base64 hash>} so the work factor can be raised
 * later without invalidating existing accounts.
 *
 * <p>Run {@code java -cp app/backend/classes auth.PasswordHasher} to hash a password for
 * {@code users.csv}; it reads the password without echoing it.
 */
public final class PasswordHasher {

    static final String PREFIX = "pbkdf2-sha256";
    static final int DEFAULT_ITERATIONS = 210_000;
    private static final int MAX_ITERATIONS = 5_000_000;
    private static final int SALT_BYTES = 16;
    private static final int KEY_BITS = 256;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** A hash of a password nobody can type, used to keep failed logins for unknown users slow too. */
    private static final String DUMMY = hash("not-a-real-password".toCharArray(), new byte[SALT_BYTES], DEFAULT_ITERATIONS);

    private PasswordHasher() {
    }

    public static String hash(char[] password) {
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        return hash(password, salt, DEFAULT_ITERATIONS);
    }

    static String hash(char[] password, byte[] salt, int iterations) {
        Base64.Encoder b64 = Base64.getEncoder().withoutPadding();
        return PREFIX + "$" + iterations + "$" + b64.encodeToString(salt) + "$"
                + b64.encodeToString(derive(password, salt, iterations));
    }

    /** True when {@code password} matches {@code stored}. Malformed hashes never match. */
    public static boolean verify(char[] password, String stored) {
        if (password == null || stored == null) {
            return false;
        }
        String[] parts = stored.split("\\$");
        if (parts.length != 4 || !parts[0].equals(PREFIX)) {
            return false;
        }
        try {
            int iterations = Integer.parseInt(parts[1]);
            if (iterations < 1 || iterations > MAX_ITERATIONS) {
                return false;
            }
            byte[] salt = Base64.getDecoder().decode(parts[2]);
            byte[] expected = Base64.getDecoder().decode(parts[3]);
            byte[] actual = derive(password, salt, iterations);
            return expected.length == actual.length && MessageDigest.isEqual(expected, actual);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Spends the same time as a real check, so unknown usernames cannot be told apart by timing. */
    static void burnTime(char[] password) {
        verify(password, DUMMY);
    }

    private static byte[] derive(char[] password, byte[] salt, int iterations) {
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, KEY_BITS);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("PBKDF2WithHmacSHA256 is not available in this JDK", e);
        } finally {
            spec.clearPassword();
        }
    }

    /** Prints a hash for a password typed at the console (twice, without echo). */
    public static void main(String[] args) {
        Console console = System.console();
        if (console == null) {
            System.err.println("Run this from a terminal so the password can be read without echo.");
            System.exit(1);
            return;
        }
        char[] first = console.readPassword("New password: ");
        char[] second = console.readPassword("Repeat password: ");
        try {
            if (first == null || second == null || first.length < 8 || !Arrays.equals(first, second)) {
                System.err.println("Passwords must match and be at least 8 characters.");
                System.exit(1);
                return;
            }
            System.out.println(hash(first));
        } finally {
            if (first != null) {
                Arrays.fill(first, '\0');
            }
            if (second != null) {
                Arrays.fill(second, '\0');
            }
        }
    }
}

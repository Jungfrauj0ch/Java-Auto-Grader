package rbac;

import java.util.Collections;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * A person who can sign in.
 *
 * @param username    login name, compared ignoring case; for a student it is their grading username
 *                    (term prefixes such as {@code 2023-2024-} on saved runs are ignored when matching)
 * @param displayName name shown in the interfaces
 * @param role        what kind of user this is
 * @param allSections true when the user covers every section (administrators, course coordinators)
 * @param sections    section ids the user covers when {@code allSections} is false
 * @param active      false for a deactivated account, which can no longer sign in or do anything
 */
public record User(String username, String displayName, Role role, boolean allSections, Set<String> sections,
        boolean active) {

    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._@-]{0,63}");

    public User {
        Objects.requireNonNull(role, "role");
        username = username == null ? "" : username.trim();
        if (!USERNAME.matcher(username).matches()) {
            throw new IllegalArgumentException("Invalid username '" + username
                    + "' (letters, digits, . _ @ - only, up to 64 characters)");
        }
        displayName = displayName == null || displayName.isBlank() ? username : displayName.trim();
        TreeSet<String> sorted = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        if (sections != null) {
            sections.stream().filter(Objects::nonNull).map(String::trim).filter(s -> !s.isEmpty()).forEach(sorted::add);
        }
        if (role == Role.ADMIN) {
            allSections = true;
        }
        if (role == Role.STUDENT) {
            allSections = false;
        }
        sections = Collections.unmodifiableSet(allSections ? new TreeSet<>(String.CASE_INSENSITIVE_ORDER) : sorted);
    }

    /** Lower-case login used as a map key. */
    public String key() {
        return username.toLowerCase(Locale.ROOT);
    }

    public User withRole(Role newRole, boolean newAllSections, Set<String> newSections) {
        return new User(username, displayName, newRole, newAllSections, newSections, active);
    }

    public User withActive(boolean value) {
        return new User(username, displayName, role, allSections, sections, value);
    }

    public User withDisplayName(String value) {
        return new User(username, value, role, allSections, sections, active);
    }
}

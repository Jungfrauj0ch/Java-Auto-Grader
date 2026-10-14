package rbac;

import java.util.Set;

/**
 * Which students a user's permissions apply to.
 *
 * @param allSections every section, including students the roster left {@code Unassigned}
 * @param sections    section ids covered when {@code allSections} is false
 * @param selfLogin   for a student, their own login (only their own result is visible); otherwise empty
 */
public record AccessScope(boolean allSections, Set<String> sections, String selfLogin) {

    public AccessScope {
        sections = Set.copyOf(sections);
        selfLogin = selfLogin == null ? "" : selfLogin;
    }

    public boolean selfOnly() {
        return !selfLogin.isEmpty();
    }
}

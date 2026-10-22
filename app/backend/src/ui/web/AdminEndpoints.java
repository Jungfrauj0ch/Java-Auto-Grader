package ui.web;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.UnaryOperator;

import auth.PasswordHasher;
import rbac.AuditLog;
import rbac.Permission;
import rbac.Role;
import rbac.User;
import rbac.UserDirectory;

/**
 * User administration and the audit log.
 *
 * <ul>
 *   <li>Every change is validated by {@link UserDirectory} (known sections, TA sections, ...),
 *       written to {@code users.csv} atomically, and only then applied.</li>
 *   <li>The directory never loses its last active administrator, and nobody can deactivate
 *       themselves (409).</li>
 *   <li>Deactivation and password resets sign the user out everywhere; role and section changes
 *       apply on their next request because users are looked up per request.</li>
 *   <li>Responses never contain password hashes, and passwords are never logged.</li>
 * </ul>
 */
final class AdminEndpoints {

    static final int MIN_PASSWORD = 8;
    private static final int MAX_PASSWORD = 256;
    private static final int MAX_NAME = 100;
    private static final int MAX_SECTIONS = 64;
    private static final int DEFAULT_AUDIT_LIMIT = 100;
    private static final int MAX_AUDIT_LIMIT = 1000;

    private final WebContext ctx;

    AdminEndpoints(WebContext ctx) {
        this.ctx = ctx;
    }

    void register(ApiRouter router) {
        router.route("GET", "admin/users", this::users);
        router.route("POST", "admin/users", this::create);
        router.route("PUT", "admin/users/{username}", this::update);
        router.route("POST", "admin/users/{username}/password", this::resetPassword);
        router.route("GET", "admin/audit", this::audit);
    }

    private Reply users(ApiRequest request) {
        ctx.policy.require(request.user(), Permission.MANAGE_USERS);
        return Reply.json(Json.obj()
                .put("users", ctx.users().users().stream().map(JsonViews::user).toList())
                .put("roles", Arrays.stream(Role.values()).map(JsonViews::role).toList())
                .put("sections", ctx.sections.all().stream().map(JsonViews::section).toList()));
    }

    private Reply create(ApiRequest request) throws IOException {
        User admin = request.user();
        ctx.policy.require(admin, Permission.MANAGE_USERS);
        request.allowOnly(Set.of("username", "displayName", "role", "allSections", "sections", "password"));
        String username = request.text("username", true, 64).trim();
        String displayName = request.text("displayName", false, MAX_NAME);
        Role role = role(request.text("role", true, 40));
        boolean allSections = Boolean.TRUE.equals(request.bool("allSections"));
        List<String> sections = request.texts("sections", MAX_SECTIONS, 32);
        User user = newUser(username, displayName, role, allSections, sections == null ? List.of() : sections, true);
        String hash = hash(request.text("password", true, MAX_PASSWORD));

        UserDirectory updated = change(admin, "user.create", user.username(), directory -> {
            if (directory.find(user.username()).isPresent()) {
                throw ApiException.conflict("A user with that username already exists.");
            }
            return withUser(directory, user, hash);
        });
        record(admin, "user.create", user.username(), describe(user));
        return Reply.json(201, Json.obj().put("user", JsonViews.user(updated.find(user.username()).orElse(user))));
    }

    private Reply update(ApiRequest request) throws IOException {
        User admin = request.user();
        ctx.policy.require(admin, Permission.MANAGE_USERS);
        request.allowOnly(Set.of("displayName", "role", "allSections", "sections", "active"));
        String name = request.param("username");
        String displayName = request.text("displayName", false, MAX_NAME);
        String roleText = request.text("role", false, 40);
        Role role = roleText == null ? null : role(roleText);
        Boolean allSections = request.bool("allSections");
        List<String> sections = request.texts("sections", MAX_SECTIONS, 32);
        Boolean active = request.bool("active");

        User[] changed = new User[1];
        boolean[] deactivated = new boolean[1];
        UserDirectory updated = change(admin, "user.update", name, directory -> {
            User existing = directory.find(name)
                    .orElseThrow(() -> ApiException.notFound("No user with that username."));
            Role newRole = role == null ? existing.role() : role;
            boolean newActive = active == null ? existing.active() : active;
            boolean newAll = allSections != null ? allSections : newRole == existing.role() && existing.allSections();
            User user = newUser(existing.username(), displayName == null ? existing.displayName() : displayName,
                    newRole, newAll, sections == null ? List.copyOf(existing.sections()) : sections, newActive);
            if (!newActive && existing.username().equalsIgnoreCase(admin.username())) {
                throw ApiException.conflict("You cannot deactivate your own account.");
            }
            UserDirectory next = withUser(directory, user, null);
            if (next.activeAdmins() == 0) {
                throw ApiException.conflict("This is the last active administrator; add or reactivate another first.");
            }
            changed[0] = user;
            deactivated[0] = existing.active() && !newActive;
            return next;
        });
        User user = changed[0];
        if (deactivated[0]) {
            ctx.sessions.invalidateUser(user.username());
        }
        record(admin, "user.update", user.username(), describe(user));
        return Reply.json(Json.obj().put("user", JsonViews.user(updated.find(user.username()).orElse(user))));
    }

    private Reply resetPassword(ApiRequest request) throws IOException {
        User admin = request.user();
        ctx.policy.require(admin, Permission.MANAGE_USERS);
        request.allowOnly(Set.of("password"));
        String name = request.param("username");
        if (ctx.users().find(name).isEmpty()) {
            throw ApiException.notFound("No user with that username.");
        }
        String hash = hash(request.text("password", true, MAX_PASSWORD));
        User[] target = new User[1];
        change(admin, "user.password", name, directory -> {
            User existing = directory.find(name)
                    .orElseThrow(() -> ApiException.notFound("No user with that username."));
            target[0] = existing;
            return withUser(directory, existing, hash);
        });
        ctx.sessions.invalidateUser(target[0].username());
        record(admin, "user.password", target[0].username(), "reset; signed out everywhere");
        return Reply.json(Json.obj().put("ok", true));
    }

    private Reply audit(ApiRequest request) throws IOException {
        ctx.policy.require(request.user(), Permission.VIEW_AUDIT_LOG);
        String text = request.query("limit");
        int limit = DEFAULT_AUDIT_LIMIT;
        if (text != null && !text.isEmpty()) {
            limit = text.matches("\\d{1,4}") ? Integer.parseInt(text) : 0;
            if (limit < 1 || limit > MAX_AUDIT_LIMIT) {
                throw ApiException.badRequest("'limit' must be a whole number from 1 to " + MAX_AUDIT_LIMIT + ".");
            }
        }
        List<AuditLog.Event> events = ctx.audit.recent(limit);
        return Reply.json(Json.obj().put("events", events.stream().map(JsonViews::auditEvent).toList()));
    }

    // ---------------------------------------------------------------- helpers

    /** Applies a directory change; a rejected change is audited and answered with its 4xx. */
    private UserDirectory change(User admin, String action, String target,
            UnaryOperator<UserDirectory> edit) throws IOException {
        try {
            return ctx.updateUsers(edit);
        } catch (ApiException e) {
            record(admin, action, target, "rejected: " + e.getMessage());
            throw e;
        }
    }

    private static UserDirectory withUser(UserDirectory directory, User user, String hash) {
        try {
            return directory.withUser(user, hash);
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest(capitalise(e.getMessage()));
        }
    }

    private static User newUser(String username, String displayName, Role role, boolean allSections,
            List<String> sections, boolean active) {
        try {
            return new User(username, displayName, role, allSections, new HashSet<>(sections), active);
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest(e.getMessage());
        }
    }

    private static Role role(String text) {
        try {
            return Role.parse(text);
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("Unknown role (use ADMIN, PROFESSOR, TA or STUDENT).");
        }
    }

    /** Hashes a new password after checking its length; the char copy is wiped afterwards. */
    private static String hash(String password) {
        if (password.length() < MIN_PASSWORD) {
            throw ApiException.badRequest("Passwords must be at least " + MIN_PASSWORD + " characters.");
        }
        if (password.isBlank()) {
            throw ApiException.badRequest("Passwords cannot be only spaces.");
        }
        char[] chars = password.toCharArray();
        try {
            return PasswordHasher.hash(chars);
        } finally {
            Arrays.fill(chars, '\0');
        }
    }

    private void record(User admin, String action, String target, String outcome) {
        ctx.audit.record(admin.username(), action, target, outcome);
    }

    private static String describe(User user) {
        String scope = user.allSections() ? "*" : String.join(";", JsonViews.sorted(user.sections()));
        return "role=" + user.role().name().toLowerCase(Locale.ROOT) + " sections=" + scope
                + " active=" + (user.active() ? "yes" : "no");
    }

    private static String capitalise(String text) {
        return text == null || text.isEmpty() ? "Invalid user." : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }
}

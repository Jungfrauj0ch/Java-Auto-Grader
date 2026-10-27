package ui.web;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import auth.AuthService;
import auth.Session;
import auth.SessionManager;
import marking.GradingRun;
import marking.StudentResult;
import rbac.AccessDeniedException;
import rbac.AccessPolicy;
import rbac.AccessScope;
import rbac.CourseSection;
import rbac.Permission;
import rbac.Role;
import rbac.User;

/**
 * Handles everything under {@code /api/} (see {@code app/web/API.md}).
 *
 * <p>Every request goes through the same checks, in this order:
 * <ol>
 *   <li>{@code Host} must name this server (DNS-rebinding guard, see {@link HostCheck});</li>
 *   <li>the path must match a route (404) with that method (405);</li>
 *   <li>{@code Origin}, when present, must be this server ({@code 403 csrf});</li>
 *   <li>except on public routes, the {@code AG_SESSION} cookie must name a live session whose
 *       account is still active; the user is looked up again for every request, so role changes
 *       and deactivation apply at once (401);</li>
 *   <li>state-changing requests other than sign-in must echo the session's CSRF token in
 *       {@code X-CSRF-Token} ({@code 403 csrf}) and send a JSON body of at most 16 KiB.</li>
 * </ol>
 * Handlers then check permissions and section scope with {@link AccessPolicy}. Refusals are
 * written to the audit log. Unexpected failures answer a generic 500; details go only to the
 * server console.
 */
final class ApiRouter implements HttpHandler {

    /** Produces the reply for a matched route. */
    @FunctionalInterface
    interface Handler {
        Reply handle(ApiRequest request) throws IOException;
    }

    private record Route(String method, List<String> pattern, boolean open, Handler handler) {
    }

    private final WebContext ctx;
    private final List<Route> routes = new ArrayList<>();

    ApiRouter(WebContext ctx) {
        this.ctx = ctx;
        open("GET", "public", this::publicInfo);
        open("POST", "login", this::login);
        route("POST", "logout", this::logout);
        route("GET", "me", this::me);
        route("GET", "permissions", this::permissions);
        route("GET", "sections", this::sections);
        new RunEndpoints(ctx).register(this);
        new JobEndpoints(ctx).register(this);
        new AdminEndpoints(ctx).register(this);
    }

    /**
     * Adds a signed-in route. {@code pattern} is relative to {@code /api/}, with {@code {name}}
     * for a parameter. When two patterns match a path, the one registered first wins.
     */
    void route(String method, String pattern, Handler handler) {
        routes.add(new Route(method, List.of(pattern.split("/")), false, handler));
    }

    private void open(String method, String pattern, Handler handler) {
        routes.add(new Route(method, List.of(pattern.split("/")), true, handler));
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        try {
            HttpIO.apiHeaders(exchange.getResponseHeaders());
            Reply reply;
            try {
                reply = dispatch(exchange);
            } catch (ApiException e) {
                if (e.allow() != null) {
                    exchange.getResponseHeaders().set("Allow", e.allow());
                }
                reply = Reply.json(e.status(), HttpIO.error(e.status(), e.code(), e.getMessage()));
            } catch (IOException | RuntimeException e) {
                System.err.println("Request " + exchange.getRequestMethod() + " "
                        + HttpIO.printable(exchange.getRequestURI().getRawPath(), 200) + " failed:");
                e.printStackTrace();
                reply = Reply.json(500, HttpIO.error(500, "server_error",
                        "The server hit an unexpected problem. Details are in the server console."));
            }
            if (reply.fileName() != null) {
                exchange.getResponseHeaders().set("Content-Disposition",
                        "attachment; filename=\"" + reply.fileName() + "\"");
            }
            HttpIO.send(exchange, reply.status(), reply.contentType(), reply.body());
        } catch (IOException e) {
            // the client went away while the reply was being written; nothing more to do
        } finally {
            exchange.close();
        }
    }

    private Reply dispatch(HttpExchange exchange) throws IOException {
        if (!ctx.hosts.hostAllowed(exchange)) {
            throw ApiException.badRequest("Unrecognised Host header. Open the dashboard at the address the server printed.");
        }
        List<String> segments = HttpIO.segments(exchange.getRequestURI().getRawPath(), "/api/");
        if (segments == null || segments.isEmpty()) {
            throw ApiException.notFound("No such API address.");
        }
        String method = exchange.getRequestMethod();
        Route route = null;
        Map<String, String> params = null;
        Set<String> allowed = new LinkedHashSet<>();
        for (Route candidate : routes) {
            Map<String, String> matched = match(candidate.pattern(), segments);
            if (matched == null) {
                continue;
            }
            allowed.add(candidate.method());
            if (route == null && candidate.method().equals(method)) {
                route = candidate;
                params = matched;
            }
        }
        if (allowed.isEmpty()) {
            throw ApiException.notFound("No such API address.");
        }
        if (route == null) {
            throw ApiException.methodNotAllowed(String.join(", ", allowed));
        }
        if (!ctx.hosts.originAllowed(exchange)) {
            throw ApiException.csrf("Requests from other sites are not accepted.");
        }

        ApiRequest request = new ApiRequest(exchange, segments, params);
        boolean changes = !method.equals("GET");
        if (!route.open()) {
            authenticate(request);
            if (changes) {
                String supplied = exchange.getRequestHeaders().getFirst("X-CSRF-Token");
                if (!SessionManager.tokensMatch(request.session().csrfToken(), supplied)) {
                    throw ApiException.csrf("Missing or invalid X-CSRF-Token header. Reload the page and try again.");
                }
            }
        }
        if (changes) {
            readBody(request);
        }
        try {
            return route.handler().handle(request);
        } catch (AccessDeniedException e) {
            User user = request.user();
            ctx.audit.record(user == null ? "" : user.username(), "access.denied", method + " " + request.path(),
                    e.permission() == null ? "outside scope" : e.permission().name());
            throw ApiException.forbidden(e.getMessage());
        }
    }

    /** Path parameters when {@code segments} fit {@code pattern}, otherwise null. */
    private static Map<String, String> match(List<String> pattern, List<String> segments) {
        if (pattern.size() != segments.size()) {
            return null;
        }
        Map<String, String> params = new LinkedHashMap<>();
        for (int i = 0; i < pattern.size(); i++) {
            String part = pattern.get(i);
            if (part.startsWith("{") && part.endsWith("}")) {
                params.put(part.substring(1, part.length() - 1), segments.get(i));
            } else if (!part.equals(segments.get(i))) {
                return null;
            }
        }
        return params;
    }

    private void authenticate(ApiRequest request) {
        HttpExchange exchange = request.exchange();
        List<String> tokens = HttpIO.cookies(exchange, HttpIO.SESSION_COOKIE);
        for (String token : tokens) {
            Optional<Session> session = ctx.sessions.find(token);
            if (session.isEmpty()) {
                continue;
            }
            Optional<User> user = ctx.auth.currentUser(session.get());
            if (user.isPresent()) {
                request.signedIn(session.get(), user.get());
                return;
            }
            ctx.sessions.invalidate(token); // account removed or deactivated
        }
        if (!tokens.isEmpty()) {
            exchange.getResponseHeaders().add("Set-Cookie", HttpIO.clearedSessionCookie());
        }
        throw ApiException.unauthenticated();
    }

    private static void readBody(ApiRequest request) throws IOException {
        if (!HttpIO.isJson(request.exchange())) {
            throw ApiException.badRequest("Send the request body as application/json.");
        }
        String text = HttpIO.readBody(request.exchange());
        if (text.isBlank()) {
            request.body(Map.of());
            return;
        }
        try {
            request.body(Json.parseObject(text));
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("The request body is not a valid JSON object. " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ public

    private Reply publicInfo(ApiRequest request) {
        List<Json.Obj> accounts = new ArrayList<>();
        if (ctx.demoLogins) {
            for (User user : ctx.users().users()) {
                if (user.active() && ctx.users().passwordHash(user.username()).isPresent()) {
                    accounts.add(Json.obj()
                            .put("username", user.username())
                            .put("displayName", user.displayName())
                            .put("role", user.role().name())
                            .put("roleLabel", user.role().label())
                            .put("scope", scopeLabel(user)));
                }
            }
        }
        Json.Obj info = Json.obj()
                .put("appName", WebContext.APP_NAME)
                .put("course", ctx.sections.byCourse().keySet().stream().filter(c -> !c.isEmpty()).findFirst().orElse(""))
                .put("demoLogins", ctx.demoLogins);
        if (ctx.demoLogins) {
            info.put("demoPassword", ctx.demoPassword);
        }
        return Reply.json(info.put("demoAccounts", accounts));
    }

    private String scopeLabel(User user) {
        AccessScope scope = ctx.policy.scopeOf(user);
        if (scope.selfOnly()) {
            return "Own results";
        }
        return scope.allSections() ? "All sections" : String.join(", ", JsonViews.sorted(scope.sections()));
    }

    private Reply login(ApiRequest request) {
        String username = request.text("username", true, 256);
        String password = request.text("password", true, 1024);
        // a fresh session on every sign-in: whatever session the browser held is ended (no fixation)
        for (String token : HttpIO.cookies(request.exchange(), HttpIO.SESSION_COOKIE)) {
            ctx.sessions.invalidate(token);
        }
        String attempted = HttpIO.printable(username.trim(), 64);
        AuthService.LoginResult result = ctx.auth.login(username, password.toCharArray());
        if (result.locked()) {
            ctx.audit.record(attempted, "login", "", "locked");
            throw ApiException.locked();
        }
        if (!result.ok()) {
            ctx.audit.record(attempted, "login", "", "failed");
            throw ApiException.invalidCredentials();
        }
        Session session = result.session().get();
        Optional<User> user = ctx.auth.currentUser(session);
        if (user.isEmpty()) { // deactivated in the meantime
            ctx.sessions.invalidate(session.token());
            throw ApiException.invalidCredentials();
        }
        request.exchange().getResponseHeaders().add("Set-Cookie", HttpIO.sessionCookie(session.token()));
        ctx.audit.record(user.get().username(), "login", "", "ok");
        return Reply.json(Json.obj().put("user", JsonViews.user(user.get())).put("csrfToken", session.csrfToken()));
    }

    // --------------------------------------------------------------- signed in

    private Reply logout(ApiRequest request) {
        ctx.auth.logout(request.session().token());
        Headers headers = request.exchange().getResponseHeaders();
        headers.add("Set-Cookie", HttpIO.clearedSessionCookie());
        ctx.audit.record(request.user().username(), "logout", "", "ok");
        return Reply.json(Json.obj().put("ok", true));
    }

    private Reply me(ApiRequest request) {
        User user = request.user();
        AccessScope scope = ctx.policy.scopeOf(user);
        List<String> permissions = ctx.policy.permissionsOf(user).stream().map(Permission::name).toList();
        return Reply.json(Json.obj()
                .put("user", JsonViews.user(user))
                .put("csrfToken", request.session().csrfToken())
                .put("permissions", permissions)
                .put("scope", Json.obj()
                        .put("allSections", scope.allSections())
                        .put("sections", JsonViews.sorted(scope.sections()))
                        .put("selfOnly", scope.selfOnly()))
                .put("sessionExpiresAt", request.session().expiresAt()));
    }

    private Reply permissions(ApiRequest request) {
        List<Json.Obj> permissions = new ArrayList<>();
        for (Permission permission : Permission.values()) {
            permissions.add(Json.obj().put("name", permission.name()).put("description", permission.description()));
        }
        List<Json.Obj> roles = new ArrayList<>();
        for (Role role : Role.values()) {
            roles.add(JsonViews.role(role)
                    .put("permissions", role.permissions().stream().map(Permission::name).toList()));
        }
        return Reply.json(Json.obj().put("permissions", permissions).put("roles", roles));
    }

    private Reply sections(ApiRequest request) throws IOException {
        User user = request.user();
        ctx.policy.require(user, Permission.VIEW_SECTIONS);
        AccessScope scope = ctx.policy.scopeOf(user);
        boolean classView = ctx.policy.can(user, Permission.VIEW_CLASS_RESULTS);

        // the newest run that concerns this user: any run for staff, one containing them for a student
        GradingRun latest = null;
        for (GradingRun summary : ctx.catalog.summaries()) {
            if (!scope.selfOnly() || !ctx.policy.scope(user, summary).students().isEmpty()) {
                latest = classView ? ctx.catalog.run(summary.runId()).orElse(null) : summary;
                break;
            }
        }
        GradingRun scoped = latest == null ? null : ctx.policy.scope(user, latest);

        Map<String, List<Json.Obj>> courses = new LinkedHashMap<>();
        for (CourseSection section : ctx.policy.visibleCatalog(user, ctx.sections, latest)) {
            Json.Obj view = JsonViews.section(section)
                    .put("professors", staff(Role.PROFESSOR, section.id()))
                    .put("tas", staff(Role.TA, section.id()));
            Integer students = null;
            Double mean = null;
            if (classView && scoped != null) {
                List<StudentResult> members = scoped.students().stream()
                        .filter(s -> s.section().equalsIgnoreCase(section.id())).toList();
                students = members.size();
                mean = members.isEmpty() ? null
                        : members.stream().mapToDouble(StudentResult::percent).average().orElse(Double.NaN);
            }
            view.put("students", students).put("meanPercent", mean);
            courses.computeIfAbsent(section.course(), c -> new ArrayList<>()).add(view);
        }
        List<Json.Obj> list = new ArrayList<>();
        courses.forEach((code, sections) -> list.add(Json.obj().put("code", code).put("sections", sections)));
        return Reply.json(Json.obj().put("courses", list));
    }

    /** Active staff of one role who cover a section (course coordinators cover every section). */
    private List<Json.Obj> staff(Role role, String sectionId) {
        List<Json.Obj> people = new ArrayList<>();
        for (User user : ctx.users().users()) {
            if (user.active() && user.role() == role && (user.allSections() || user.sections().contains(sectionId))) {
                people.add(Json.obj().put("username", user.username()).put("displayName", user.displayName()));
            }
        }
        return people;
    }
}

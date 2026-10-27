package ui.web;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import auth.PasswordHasher;
import config.AppConfig;
import marking.GradeStatus;
import marking.GradingRun;
import marking.PartResult;
import marking.QuestionResult;
import marking.ResultStore;
import marking.StudentResult;
import marking.TestCaseResult;
import marking.TestOutcome;
import grader.PipelineStage;
import rbac.Permission;
import rbac.SectionDirectory;
import rbac.UserDirectory;
import report.diagnostics.DiagnosticEntry;
import report.diagnostics.RunDiagnostics;
import ui.LaunchOptions;

/**
 * The web server over real HTTP on 127.0.0.1 with a free port: sign-in, sessions and CSRF, section
 * scoping for each role, answer-key protection for students, path and static-file traversal,
 * exports, user administration and grading jobs. Uses synthetic users, sections and a saved run
 * in a temporary folder; the project's real users.csv is never read.
 */
public final class WebServerTest {

    private static final String PASSWORD = "Synthetic-Pass-42";
    private static final String NEW_PASSWORD = "Another-Synthetic-7";
    private static final String RUN = "20261013-120000";
    private static final String SECOND_RUN = "20261014-090000";
    private static final String ALPHA = "2023-2024-stu.alpha";
    private static final String GAMMA = "2023-2024-stu.gamma";
    private static final String BETA = "2023-2024-stu.beta";
    private static final String DELTA = "2023-2024-stu.delta";
    private static final String CSP = "default-src 'self'; img-src 'self' data:; object-src 'none'; base-uri 'none'; "
            + "frame-ancestors 'none'; form-action 'self'";

    private static int checks;
    private static HttpClient http;

    private WebServerTest() {
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("web-server-test-");
        WebServer server = null;
        WebServer jobServer = null;
        try {
            Path config = fixture(root);
            http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                    .connectTimeout(Duration.ofSeconds(10)).build();

            server = WebServer.start(new LaunchOptions(config), "127.0.0.1", 0);
            URI base = server.address();
            check(base.getPort() > 0 && base.toString().equals("http://127.0.0.1:" + base.getPort() + "/"),
                    "address() reports the port actually bound (was " + base + ")");

            startupFailures(config, root, base.getPort());
            publicInfoAndStaticFiles(base);
            signIn(base);
            teachingAssistantScope(base);
            staffWithEverySection(base);
            studentScope(base);
            pathsMethodsAndBodies(base);
            courseScoresheet(base, config, root);
            userAdministration(base, root);

            jobServer = WebServer.start(AppConfig.load(config), "127.0.0.1", 0, fakeRunner(root.resolve("results")),
                    new PrintStream(OutputStream.nullOutputStream()));
            gradingJobs(jobServer.address());

            server.stop();
            server.stop(); // safe twice
            check(!reachable(base), "a stopped server releases its port");
            server = null;
        } finally {
            if (server != null) {
                server.stop();
            }
            if (jobServer != null) {
                jobServer.stop();
            }
            deleteTree(root);
        }
        System.out.println("WebServerTest: " + checks + " checks passed.");
    }

    // ------------------------------------------------------------------ tests

    private static void startupFailures(Path config, Path root, int busyPort) throws Exception {
        PrintStream quiet = new PrintStream(OutputStream.nullOutputStream());
        GradingJobs.Runner never = (listener, control) -> {
            throw new IOException("not used");
        };
        AppConfig base = AppConfig.load(config);

        Throwable busy = startFailure(() -> WebServer.start(new LaunchOptions(config), "127.0.0.1", busyPort));
        check(causedBy(busy, java.net.BindException.class), "a busy port keeps a BindException in the cause chain (was " + busy + ")");
        Throwable host = startFailure(() -> WebServer.start(base, "no-such-host.invalid", 0, never, quiet));
        check(host instanceof java.net.UnknownHostException, "an unknown host is reported (was " + host + ")");
        Throwable port = startFailure(() -> WebServer.start(base, "127.0.0.1", 70000, never, quiet));
        check(port instanceof IllegalArgumentException, "an out-of-range port is refused");
        Throwable users = startFailure(() -> WebServer.start(
                base.with("rbac.users.file", slashes(root.resolve("missing-users.csv"))), "127.0.0.1", 0, never, quiet));
        check(users instanceof IOException && users.getMessage().contains("Users file not found"), "a missing users file fails fast");
        Throwable overlap = startFailure(() -> WebServer.start(
                base.with("web.static.dir", slashes(root)), "127.0.0.1", 0, never, quiet));
        check(overlap instanceof IOException && overlap.getMessage().contains("must not contain"),
                "a static folder holding results or users is refused (was " + overlap + ")");

        check(HostCheck.loopbackHost("127.0.0.1:8090", 8090) && HostCheck.loopbackHost("LOCALHOST:8090", 8090)
                && HostCheck.loopbackHost("[::1]:8090", 8090) && HostCheck.loopbackHost("127.1.2.3:8090", 8090),
                "loopback Host names");
        check(HostCheck.loopbackHost("localhost", 80) && !HostCheck.loopbackHost("localhost", 8090), "a missing port means 80");
        for (String bad : List.of("evil.example:8090", "127.0.0.1.evil.example:8090", "localhost.evil:8090", "127.0.0.1:8091",
                "127.0.0.1:", "127.0.0.1:80a", "[::2]:8090", "[::1]x", "127.0.0.256:8090", "10.0.0.1:8090", "", "[::1")) {
            check(!HostCheck.loopbackHost(bad, 8090), "Host '" + bad + "' is refused");
        }
    }

    @FunctionalInterface
    private interface Start {
        WebServer start() throws Exception;
    }

    private static Throwable startFailure(Start start) {
        try {
            WebServer server = start.start();
            server.stop();
            return null;
        } catch (Exception e) {
            return e;
        }
    }

    private static boolean causedBy(Throwable error, Class<? extends Throwable> type) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (type.isInstance(t)) {
                return true;
            }
        }
        return false;
    }

    private static void publicInfoAndStaticFiles(URI base) throws Exception {
        Client anon = new Client(base);
        Resp info = anon.get("api/public");
        check(info.status() == 200, "GET /api/public needs no session");
        check(info.header("Cache-Control").equals("no-store"), "API responses are not cached");
        check(info.header("X-Content-Type-Options").equals("nosniff"), "API responses send nosniff");
        check(info.header("Content-Type").startsWith("application/json"), "API responses are JSON");
        Map<String, Object> body = info.json();
        check(body.get("appName").equals(WebContext.APP_NAME) && body.get("course").equals("TEST101"), "app and course");
        check(Boolean.TRUE.equals(body.get("demoLogins")) && body.get("demoPassword").equals(PASSWORD),
                "demo sign-ins are listed on loopback when enabled");
        check(list(body.get("demoAccounts")).size() == 8, "every active account with a password is listed");
        check(!info.body().contains("pbkdf2"), "no password hashes are published");

        Resp index = anon.get("");
        check(index.status() == 200 && index.body().contains("Test app"), "/ serves index.html");
        check(index.header("Content-Type").startsWith("text/html"), "HTML content type");
        check(index.header("Content-Security-Policy").equals(CSP), "HTML carries the CSP from API.md");
        check(index.header("X-Frame-Options").equals("DENY") && index.header("Referrer-Policy").equals("no-referrer")
                && index.header("X-Content-Type-Options").equals("nosniff"), "static security headers");
        check(anon.get("index.html").status() == 200, "index.html by name");
        check(anon.get("app.js").header("Content-Type").startsWith("text/javascript"), "JavaScript content type");
        check(anon.get("css/app.css").header("Content-Type").startsWith("text/css"), "CSS content type");
        check(anon.get("notes.md").header("Content-Type").startsWith("text/plain"), "Markdown is served as plain text");
        check(anon.get("css/").status() == 404 && anon.get("css").status() == 404, "folders are never listed");
        check(anon.get(".hidden.json").status() == 404, "hidden files are not served");
        check(anon.get("data.bin").status() == 404, "unknown file types are not served");
        check(anon.get("missing.html").status() == 404, "missing files are a 404");
        check(anon.send("POST", "", "{}", false, Map.of()).status() == 405, "static files are read-only");

        int port = base.getPort();
        for (String path : List.of("/../secret.txt", "/..%2fsecret.txt", "/%2e%2e/secret.txt", "/%2E%2E/secret.txt",
                "/css/../../secret.txt", "/css/%2e%2e/%2e%2e/secret.txt", "/index.html%00.js", "/./index.html",
                "/../app.properties", "/%2e%2e/config/app.properties", "/C:/Windows/win.ini", "/css/..%5c..%5csecret.txt")) {
            RawResponse raw = rawGet(port, path, "127.0.0.1:" + port);
            check(raw.status() == 404 && !raw.text().contains("TOP-SECRET"), "static traversal " + path + " is a 404 (was "
                    + raw.status() + ")");
        }
        RawResponse backslash = rawGet(port, "/..\\secret.txt", "127.0.0.1:" + port);
        check(backslash.status() >= 400 && !backslash.text().contains("TOP-SECRET"), "a backslash path is refused");
        check(rawGet(port, "/", "localhost:" + port).status() == 200, "localhost is an accepted Host name");
        check(rawGet(port, "/", "evil.example:" + port).status() == 400, "a foreign Host header is refused (DNS rebinding)");
        check(rawGet(port, "/api/public", "evil.example:" + port).status() == 400, "the API refuses a foreign Host too");
        check(rawGet(port, "/api/public", "127.0.0.1:1").status() == 400, "the Host port must match");
    }

    private static void signIn(URI base) throws Exception {
        Client anon = new Client(base);
        Resp me = anon.get("api/me");
        check(me.status() == 401 && me.code().equals("unauthenticated"), "no session is a 401");
        check(anon.get("api/runs").status() == 401, "data endpoints need a session");

        Resp wrongPassword = anon.post("api/login", login("ta.one", "Wrong-Password-1"));
        Resp unknownUser = anon.post("api/login", login("no.such.user", PASSWORD));
        check(wrongPassword.status() == 401 && wrongPassword.code().equals("invalid_credentials"), "wrong password is a 401");
        check(unknownUser.status() == 401 && unknownUser.code().equals("invalid_credentials"), "unknown user is a 401");
        check(errorMessage(wrongPassword).equals(errorMessage(unknownUser)), "both failures read the same");
        check(wrongPassword.headers().allValues("set-cookie").isEmpty(), "a failed sign-in sets no cookie");
        check(anon.post("api/login", "{\"username\":\"ta.one\"}").status() == 400, "a missing password is a 400");

        Resp ok = anon.post("api/login", login("ta.one", PASSWORD));
        check(ok.status() == 200, "sign-in succeeds");
        String cookie = ok.headers().allValues("set-cookie").stream().filter(c -> c.startsWith("AG_SESSION=")).findFirst().orElse("");
        check(cookie.contains("HttpOnly") && cookie.contains("SameSite=Strict") && cookie.contains("Path=/"),
                "session cookie is HttpOnly, SameSite=Strict, Path=/ (was " + cookie + ")");
        check(!cookie.contains("Secure"), "no Secure flag on plain-HTTP loopback");
        Map<String, Object> user = obj(ok.json().get("user"));
        check(user.get("username").equals("ta.one") && user.get("role").equals("TA") && user.get("roleLabel").equals("Teaching assistant"),
                "sign-in returns the UserView");
        check(list(user.get("sections")).equals(List.of("G1")) && Boolean.TRUE.equals(user.get("active")), "UserView scope fields");
        check(ok.json().get("csrfToken") instanceof String token && token.length() >= 32, "sign-in returns a CSRF token");

        Client ta = signedIn(base, "ta.one", PASSWORD);
        Map<String, Object> profile = ta.get("api/me").json();
        check(obj(profile.get("user")).get("username").equals("ta.one"), "/api/me knows the user");
        check(profile.get("csrfToken").equals(ta.csrf), "/api/me repeats the session's CSRF token");
        List<Object> permissions = list(profile.get("permissions"));
        check(permissions.contains("VIEW_RUNS") && permissions.contains("EXPORT_MARKS") && !permissions.contains("RUN_GRADING")
                && !permissions.contains("MANAGE_USERS"), "TA permissions");
        Map<String, Object> scope = obj(profile.get("scope"));
        check(Boolean.FALSE.equals(scope.get("allSections")) && list(scope.get("sections")).equals(List.of("G1"))
                && Boolean.FALSE.equals(scope.get("selfOnly")), "TA scope");
        check(profile.get("sessionExpiresAt") instanceof String expiry && Instant.parse(expiry).isAfter(Instant.now()),
                "session expiry is an ISO instant in the future");
        Map<String, Object> matrix = ta.get("api/permissions").json();
        check(list(matrix.get("roles")).size() == 4 && list(matrix.get("permissions")).size() == Permission.values().length,
                "role matrix for display");

        Resp noToken = ta.send("POST", "api/logout", "{}", false, Map.of());
        check(noToken.status() == 403 && noToken.code().equals("csrf"), "a POST without X-CSRF-Token is refused");
        Resp wrongToken = ta.send("POST", "api/logout", "{}", false, Map.of("X-CSRF-Token", "not-the-token"));
        check(wrongToken.status() == 403 && wrongToken.code().equals("csrf"), "a wrong CSRF token is refused");
        Resp crossSite = ta.send("POST", "api/logout", "{}", true, Map.of("Origin", "http://evil.example"));
        check(crossSite.status() == 403 && crossSite.code().equals("csrf"), "a cross-site Origin is refused");
        Resp crossSiteGet = ta.send("GET", "api/me", null, true, Map.of("Origin", "http://evil.example"));
        check(crossSiteGet.status() == 403, "a cross-site Origin is refused on reads too");
        check(ta.send("GET", "api/me", null, true, Map.of("Origin", "http://127.0.0.1:" + base.getPort())).status() == 200,
                "the server's own Origin is accepted");
        check(ta.get("api/me").status() == 200, "refused requests did not end the session");

        Client forged = new Client(base);
        forged.cookie = "AG_SESSION=forged-token-value";
        Resp bad = forged.get("api/me");
        check(bad.status() == 401, "an unknown session token is a 401");
        check(bad.headers().allValues("set-cookie").stream().anyMatch(c -> c.startsWith("AG_SESSION=;") && c.contains("Max-Age=0")),
                "an unknown session cookie is cleared");

        Client second = signedIn(base, "ta.one", PASSWORD);
        Resp out = second.post("api/logout", "{}");
        check(out.status() == 200 && Boolean.TRUE.equals(out.json().get("ok")), "sign-out");
        check(out.headers().allValues("set-cookie").stream().anyMatch(c -> c.contains("Max-Age=0")), "sign-out clears the cookie");
        check(second.get("api/me").status() == 401, "the old session no longer works after sign-out");
        check(ta.get("api/me").status() == 200, "other sessions of the same user are unaffected");

        Client fixation = signedIn(base, "ta.one", PASSWORD);
        String oldCookie = fixation.cookie;
        Client again = new Client(base);
        again.cookie = oldCookie;
        check(again.post("api/login", login("ta.one", PASSWORD)).status() == 200, "signing in again works");
        Client stale = new Client(base);
        stale.cookie = oldCookie;
        check(stale.get("api/me").status() == 401, "signing in ends the session the browser held before");

        String lastStatus = "";
        for (int i = 1; i <= 5; i++) {
            Resp attempt = anon.post("api/login", login("locked.out.user", "Wrong-Password-" + i));
            lastStatus = attempt.status() + " " + attempt.code();
        }
        check(lastStatus.equals("429 locked"), "repeated failures lock the username (was " + lastStatus + ")");
    }

    private static void teachingAssistantScope(URI base) throws Exception {
        Client ta = signedIn(base, "ta.one", PASSWORD);

        List<Object> runs = list(ta.get("api/runs").json().get("runs"));
        check(runs.size() == 1, "one saved run");
        Map<String, Object> listed = obj(runs.get(0));
        check(listed.get("runId").equals(RUN) && listed.get("createdAt").equals("2026-10-13T12:00"), "run id and time");
        check(listed.get("students").equals(2L) && list(listed.get("sections")).equals(List.of("G1")),
                "the run list counts only the TA's students and sections");
        check(listed.get("source") == null && Boolean.TRUE.equals(listed.get("latest")), "source is hidden from scoped staff");
        check(obj(ta.get("api/runs/latest").json()).get("runId").equals(RUN), "/api/runs/latest");

        Resp detail = ta.get("api/runs/" + RUN);
        check(detail.status() == 200, "TA may open the run");
        check(usernames(detail.json().get("students")).equals(List.of(ALPHA, GAMMA)), "the TA sees only G1 students");
        check(!detail.body().contains("stu.beta") && !detail.body().contains("stu.delta"),
                "no G2 or Unassigned student appears anywhere in the response");
        check(list(detail.json().get("sections")).equals(List.of("G1")), "only visible sections");
        check(names(detail.json().get("questions")).equals(List.of("Q1", "Q2"))
                && names(detail.json().get("parts")).equals(List.of("Q1a", "Q2")), "question and part columns");
        Map<String, Object> row = obj(list(detail.json().get("students")).get(0));
        check(number(row.get("percent")) == 80.0 && row.get("total").equals(8L) && row.get("maxTotal").equals(10L),
                "student row marks");
        check(obj(row.get("questions")).get("Q1").equals(2L), "per-question marks");

        Resp other = ta.get("api/runs/" + RUN + "/students/" + BETA);
        check(other.status() == 403 && other.code().equals("forbidden"), "a G2 student is out of the TA's scope");
        check(ta.get("api/runs/" + RUN + "/students/" + DELTA).status() == 403, "Unassigned students are hidden from a TA");
        check(ta.get("api/runs/" + RUN + "/students/nobody.here").status() == 404, "an unknown student is a 404");
        Resp own = ta.get("api/runs/" + RUN + "/students/2023-2024-STU.ALPHA");
        check(own.status() == 200 && obj(own.json()).get("username").equals(ALPHA), "usernames match ignoring case");
        check(own.body().contains("\"expected\":\"EXPECTED-ALPHA\"") && own.body().contains("\"hasRawOutput\":true")
                && Boolean.TRUE.equals(own.json().get("canViewTestDetails")), "staff with VIEW_TEST_DETAILS see expected values");
        check(!own.body().contains("RAW-ALPHA-OUTPUT"), "raw output is fetched separately");
        Resp raw = ta.get("api/runs/" + RUN + "/students/" + ALPHA + "/raw/Q1a");
        check(raw.status() == 200 && raw.json().get("rawOutput").equals("RAW-ALPHA-OUTPUT"), "raw tester output");
        check(ta.get("api/runs/" + RUN + "/students/" + BETA + "/raw/Q1a").status() == 403, "no raw output out of scope");
        check(ta.get("api/runs/" + RUN + "/students/" + ALPHA + "/raw/Q9").status() == 404, "unknown part");

        Resp analytics = ta.get("api/runs/" + RUN + "/analytics");
        check(analytics.status() == 200 && analytics.json().get("students").equals(2L), "analytics over the TA's students");
        check(!analytics.json().containsKey("histogram") && analytics.json().containsKey("totals"),
                "analytics retains summary statistics without histogram data");
        List<Object> sections = list(analytics.json().get("sections"));
        check(sections.size() == 1 && obj(sections.get(0)).get("section").equals("G1"), "section comparison shows only G1");
        check(!analytics.body().contains("Unassigned") && !analytics.body().contains("stu.beta")
                && !analytics.body().contains("\"G2\""), "analytics leak nothing from other sections");
        check(!analytics.body().contains("NaN") && !analytics.body().contains("Infinity"), "no NaN or Infinity in JSON");
        Resp g2 = ta.get("api/runs/" + RUN + "/analytics?section=G2");
        check(g2.status() == 403 && g2.code().equals("forbidden"), "analytics for another section is a 403");
        check(ta.get("api/runs/" + RUN + "/analytics?section=Unassigned").status() == 403, "Unassigned analytics is a 403");
        Resp g1 = ta.get("api/runs/" + RUN + "/analytics?section=g1");
        check(g1.status() == 200 && "G1".equals(g1.json().get("section")), "own section filter, saved spelling");
        check(list(obj(g1.json()).get("questions")).size() == 2 && list(g1.json().get("parts")).size() == 2, "item analytics");
        check(obj(g1.json().get("statusTotals")).keySet().iterator().next().equals("FULL_MARKS"), "status totals in enum order");

        Map<String, Object> catalog = ta.get("api/sections").json();
        List<Object> courses = list(catalog.get("courses"));
        check(courses.size() == 1 && obj(courses.get(0)).get("code").equals("TEST101"), "sections grouped by course");
        List<Object> visible = list(obj(courses.get(0)).get("sections"));
        check(visible.size() == 1 && obj(visible.get(0)).get("id").equals("G1"), "a TA sees only their sections");
        Map<String, Object> g1Section = obj(visible.get(0));
        check(g1Section.get("students").equals(2L) && number(g1Section.get("meanPercent")) == 75.0, "section counts from the latest run");
        check(list(g1Section.get("tas")).stream().anyMatch(t -> obj(t).get("username").equals("ta.one"))
                && list(g1Section.get("professors")).stream().anyMatch(p -> obj(p).get("username").equals("prof.all")),
                "teaching staff per section");

        Resp diagnostics = ta.get("api/runs/" + RUN + "/diagnostics");
        check(diagnostics.status() == 200 && Boolean.TRUE.equals(diagnostics.json().get("available")), "diagnostics available");
        List<Object> entries = list(diagnostics.json().get("entries"));
        check(entries.size() == 1 && obj(entries.get(0)).get("student").equals(ALPHA), "TA diagnostics: own students only, no batch entries");
        check(list(obj(entries.get(0)).get("evidence")).equals(List.of("stdout")), "evidence channel names are listed");
        check(!diagnostics.body().contains("ALPHA-EVIDENCE") && !diagnostics.body().contains("batch-level")
                && !diagnostics.body().contains("stu.beta"), "no evidence text, batch notes or other students");
        check(obj(diagnostics.json().get("severityCounts")).get("ERROR").equals(1L)
                && obj(diagnostics.json().get("severityCounts")).get("WARNING").equals(0L), "counts describe the scoped list");
        check(String.valueOf(diagnostics.json().get("summary")).startsWith("1 diagnostic records"), "summary of the scoped list");
        check(ta.get("api/runs/" + RUN + "/diagnostics/1").status() == 403, "a TA cannot open diagnostic evidence");

        Resp csv = ta.get("api/runs/" + RUN + "/export/marks.csv");
        check(csv.status() == 200 && csv.header("Content-Type").startsWith("text/csv"), "marks export");
        check(csv.header("Content-Disposition").equals("attachment; filename=\"marks-" + RUN + ".csv\""), "export file name");
        check(csv.body().contains(ALPHA) && csv.body().contains(GAMMA), "export holds the TA's students");
        check(!csv.body().contains("stu.beta") && !csv.body().contains("stu.delta"), "export holds nobody else");
        check(ta.get("api/runs/" + RUN + "/export/marks.csv?section=G2").status() == 403, "no export of another section");
        Resp g1Csv = ta.get("api/runs/" + RUN + "/export/marks.csv?section=G1");
        check(g1Csv.status() == 200 && g1Csv.header("Content-Disposition").contains("marks-" + RUN + "-G1.csv"), "section export");

        check(ta.post("api/jobs", "{}").status() == 403, "a TA cannot start grading");
        check(ta.get("api/jobs").status() == 403, "a TA cannot see grading jobs");
        check(ta.get("api/admin/users").status() == 403, "a TA cannot manage users");
        check(ta.get("api/admin/audit").status() == 403, "a TA cannot read the audit log");
        check(ta.post("api/runs/" + RUN + "/export/scoresheet", "{}").status() == 403, "a TA cannot export the course sheet");
    }

    private static void staffWithEverySection(URI base) throws Exception {
        Client admin = signedIn(base, "root.admin", PASSWORD);
        Resp detail = admin.get("api/runs/" + RUN);
        check(usernames(detail.json().get("students")).equals(List.of(ALPHA, BETA, DELTA, GAMMA)), "an admin sees every student");
        check(list(detail.json().get("sections")).equals(List.of("G1", "G2", StudentResult.UNASSIGNED_SECTION)), "an admin sees every section");
        Map<String, Object> listed = obj(list(admin.get("api/runs").json().get("runs")).get(0));
        check(listed.get("source").equals("synthetic source") && listed.get("students").equals(4L), "all-section users see the source");
        check(admin.get("api/runs/" + RUN + "/students/" + DELTA).status() == 200, "an admin may open Unassigned students");

        Resp g2 = admin.get("api/runs/" + RUN + "/analytics?section=G2");
        check(g2.status() == 200 && g2.json().get("students").equals(1L), "analytics for one section");
        check(g2.body().contains("\"discrimination\":null") && !g2.body().contains("NaN"), "NaN statistics are sent as null");
        check(list(g2.json().get("sections")).size() == 3, "an admin compares every section");
        check(admin.get("api/runs/" + RUN + "/analytics?section=G3").status() == 404, "a section with no students in the run is a 404");

        Client prof = signedIn(base, "prof.all", PASSWORD);
        Resp diagnostics = prof.get("api/runs/" + RUN + "/diagnostics");
        check(list(diagnostics.json().get("entries")).size() == 3, "a coordinator sees every diagnostic, including batch notes");
        boolean found = false;
        for (int i = 1; i <= 3; i++) {
            Resp entry = prof.get("api/runs/" + RUN + "/diagnostics/" + i);
            check(entry.status() == 200 && entry.json().get("index").equals((long) i), "diagnostic " + i + " opens");
            found |= String.valueOf(entry.json().get("details")).contains("ALPHA-EVIDENCE");
        }
        check(found, "evidence text is shown in the detail view");
        for (String index : List.of("0", "4", "abc", "-1", "99999999999")) {
            check(prof.get("api/runs/" + RUN + "/diagnostics/" + index).status() == 404, "diagnostic index " + index + " is a 404");
        }
        Resp csv = prof.get("api/runs/" + RUN + "/export/marks.csv");
        check(csv.body().contains(BETA) && csv.body().contains(DELTA), "a coordinator exports every student");
        Resp sheet = prof.post("api/runs/" + RUN + "/export/scoresheet", "{}");
        check(sheet.status() == 409 && sheet.code().equals("conflict"), "no scoresheet template configured is a 409");
    }

    private static void studentScope(URI base) throws Exception {
        Client alpha = signedIn(base, "stu.alpha", PASSWORD);
        Map<String, Object> me = alpha.get("api/me").json();
        check(list(me.get("permissions")).equals(List.of("VIEW_RUNS", "VIEW_OWN_RESULT", "VIEW_SECTIONS")), "student permissions");
        check(Boolean.TRUE.equals(obj(me.get("scope")).get("selfOnly")), "a student is limited to themselves");

        List<Object> runs = list(alpha.get("api/runs").json().get("runs"));
        check(runs.size() == 1, "a student lists the runs that contain them");
        Map<String, Object> listed = obj(runs.get(0));
        check(listed.get("students").equals(1L) && list(listed.get("sections")).equals(List.of("G1")) && listed.get("source") == null,
                "a student's run summary describes only them");

        Resp results = alpha.get("api/me/results");
        check(results.status() == 200, "a student reads their own results");
        List<Object> list = list(results.json().get("results"));
        check(list.size() == 1, "one result per run containing the student");
        Map<String, Object> result = obj(list.get(0));
        Map<String, Object> student = obj(result.get("student"));
        check(result.get("runId").equals(RUN) && student.get("username").equals(ALPHA), "their own row");
        check(Boolean.FALSE.equals(student.get("canViewTestDetails")), "students do not get test details");
        check(!results.body().contains("\"expected\"") && !results.body().contains("\"actual\"")
                && !results.body().contains("hasRawOutput"), "expected/actual/raw markers are absent for students");
        check(!results.body().contains("EXPECTED-ALPHA") && !results.body().contains("ACTUAL-ALPHA")
                && !results.body().contains("RAW-ALPHA"), "no answer-key text reaches a student");
        check(!results.body().contains("stu.beta") && !results.body().contains("stu.gamma") && !results.body().contains("stu.delta"),
                "no other student's data");
        Map<String, Object> cohort = obj(result.get("class"));
        check(cohort.get("students").equals(4L) && number(cohort.get("meanPercent")) == 42.5
                && number(cohort.get("medianPercent")) == 45.0, "class aggregates only");

        Resp ownDetail = alpha.get("api/runs/" + RUN + "/students/" + ALPHA);
        check(ownDetail.status() == 200 && !ownDetail.body().contains("EXPECTED-ALPHA"), "own detail without the answer key");
        check(alpha.get("api/runs/" + RUN + "/students/" + BETA).status() == 403, "another student's detail is a 403");
        check(alpha.get("api/runs/" + RUN + "/students/2023-2024-no.such").status() == 403,
                "a student cannot probe for other usernames");
        check(alpha.get("api/runs/" + RUN + "/students/" + ALPHA + "/raw/Q1a").status() == 403, "no raw output for students");
        for (String path : List.of("api/runs/" + RUN, "api/runs/" + RUN + "/analytics", "api/runs/" + RUN + "/diagnostics",
                "api/runs/" + RUN + "/export/marks.csv", "api/jobs", "api/admin/users")) {
            Resp denied = alpha.get(path);
            check(denied.status() == 403 && denied.code().equals("forbidden"), "students get 403 on " + path);
        }
        List<Object> sections = list(obj(list(alpha.get("api/sections").json().get("courses")).get(0)).get("sections"));
        check(sections.size() == 1 && obj(sections.get(0)).get("id").equals("G1") && obj(sections.get(0)).get("students") == null,
                "a student sees only their own section, without class figures");

        Client beta = signedIn(base, "stu.beta", PASSWORD);
        Resp betaResults = beta.get("api/me/results");
        check(betaResults.body().contains(BETA) && !betaResults.body().contains("stu.alpha"), "each student sees only themselves");
    }

    private static void pathsMethodsAndBodies(URI base) throws Exception {
        Client admin = signedIn(base, "root.admin", PASSWORD);
        for (String path : List.of("api/runs/..%2F..", "api/runs/..%2f..%2fconfig", "api/runs/%2e%2e", "api/runs/..",
                "api/runs/20991231-000000", "api/runs/not-a-run", "api/runs/" + RUN + "%2F..%2F..",
                "api/runs/" + RUN + "-1", "api/runs/" + RUN + "/students/..%2F..%2Fsecret", "api/runs/%00",
                "api/runs/" + RUN + "/analytics/extra", "api/nope", "api/", "api/runs//" + RUN)) {
            Resp resp = admin.get(path);
            check(resp.status() == 404 && resp.code().equals("not_found"), path + " is a 404 (was " + resp.status() + ")");
        }
        Resp notFound = admin.get("api/runs/not-a-run");
        Map<String, Object> error = obj(notFound.json().get("error"));
        check(error.get("status").equals(404L) && error.get("message") instanceof String, "error envelope from API.md");

        Resp delete = admin.send("DELETE", "api/me", null, true, Map.of());
        check(delete.status() == 405 && delete.code().equals("method_not_allowed") && delete.header("Allow").equals("GET"),
                "wrong method is a 405 with Allow");
        check(admin.put("api/runs", "{}").status() == 405, "PUT on a read-only collection is a 405");

        Client anon = new Client(base);
        Resp plain = anon.send("POST", "api/login", login("ta.one", PASSWORD), false, Map.of("Content-Type", "text/plain"));
        check(plain.status() == 400, "a body that is not application/json is refused");
        check(anon.post("api/login", "{\"username\": \"ta.one\", ").status() == 400, "malformed JSON is a 400");
        check(anon.post("api/login", "[1,2]").status() == 400, "a JSON array body is a 400");
        Resp big = anon.post("api/login", "{\"username\":\"" + "x".repeat(17 * 1024) + "\"}");
        check(big.status() == 413 && big.code().equals("too_large"), "bodies over 16 KiB are a 413");
        check(admin.get("api/runs/" + RUN + "/analytics?section=G1&section=G2").status() == 400, "repeated query parameters are a 400");
        check(admin.get("api/jobs/job-1?after=-5").status() == 404 || admin.get("api/jobs/job-1?after=-5").status() == 400,
                "bad job queries are refused");
    }

    private static void courseScoresheet(URI base, Path config, Path root) throws Exception {
        String sheet = "api/runs/" + RUN + "/export/scoresheet";
        Client prof = signedIn(base, "prof.all", PASSWORD);
        Map<String, Object> none = prof.get(sheet).json();
        check(Boolean.FALSE.equals(none.get("canExport")) && none.get("template") == null
                && String.valueOf(none.get("problem")).contains("scoresheet.template"),
                "without a template the preview explains how to configure one");
        check(signedIn(base, "ta.one", PASSWORD).get(sheet).status() == 403, "a TA cannot preview the course sheet");
        Client partial = signedIn(base, "prof.two", PASSWORD);
        check(partial.get(sheet).status() == 403 && partial.post(sheet, "{}").status() == 403,
                "a professor of some sections can neither preview nor export the whole-course sheet");
        check(signedIn(base, "stu.alpha", PASSWORD).get(sheet).status() == 403, "a student cannot preview the course sheet");
        check(prof.get("api/runs/19990101-000000/export/scoresheet").status() == 404, "an unknown run is a 404");

        // A second server whose config names a template; the template is re-read for every request.
        Path template = root.resolve("course-template.csv");
        Path withTemplate = root.resolve("config/app-scoresheet.properties");
        Files.writeString(withTemplate, Files.readString(config) + "scoresheet.template=" + slashes(template) + "\n");
        GradingJobs.Runner never = (listener, control) -> {
            throw new IOException("not used");
        };
        WebServer server = WebServer.start(AppConfig.load(withTemplate), "127.0.0.1", 0, never,
                new PrintStream(OutputStream.nullOutputStream()));
        try {
            Client coordinator = signedIn(server.address(), "prof.all", PASSWORD);
            Map<String, Object> missing = coordinator.get(sheet).json();
            check(String.valueOf(missing.get("problem")).contains("course-template.csv was not found")
                    && Boolean.FALSE.equals(missing.get("canExport")), "a missing template file is reported by name");

            Files.writeString(template, "OrgDefinedId,Username\n#1,#stu.alpha\n");
            Map<String, Object> malformed = coordinator.get(sheet).json();
            check(String.valueOf(malformed.get("problem")).contains("header must match")
                    && "course-template.csv".equals(malformed.get("template")), "a malformed template is explained");
            check(coordinator.post(sheet, "{}").code().equals("conflict"), "a malformed template cannot be exported");

            String header = "OrgDefinedId,Username,Last Name,First Name,Email,Calculated Final Grade Numerator,"
                    + "Calculated Final Grade Denominator,End-of-Line Indicator\n";
            Files.writeString(template, header
                    + "#1001,#stu.alpha,Alpha,Stu,alpha@example.test,,10,#\n"
                    + "#1002,#stu.gamma,Gamma,Stu,gamma@example.test,7,10,#\n"
                    + "#1003,#stu.beta,Beta,Stu,beta@example.test,,10,#\n"
                    + "#1004,#stu.delta,Delta,Stu,delta@example.test,,10,#\n"
                    + "#1005,#stu.extra,Extra,Stu,extra@example.test,,10,#\n");
            Map<String, Object> ready = coordinator.get(sheet).json();
            check(Boolean.TRUE.equals(ready.get("canExport")) && ready.get("problem") == null
                    && ready.get("rows").equals(5L) && ready.get("matched").equals(4L), "every graded student matches, Unassigned included");
            check(ready.get("changeCount").equals(3L) && ready.get("conflictCount").equals(0L),
                    "blank marks are filled; a mark that already agrees is left alone");
            Map<String, Object> first = obj(list(ready.get("changes")).get(0));
            check(first.get("row").equals(2L) && first.get("username").equals("#stu.alpha")
                    && first.get("before").equals("") && first.get("after").equals("8"), "a change names its row, student and new mark");
            check(list(ready.get("warnings")).stream().anyMatch(w -> String.valueOf(w).contains("#stu.extra")
                    && String.valueOf(w).contains("no grading result")), "a template student without a result is a warning");

            Resp download = coordinator.post(sheet, "{}");
            check(download.status() == 200 && download.header("Content-Type").startsWith("text/csv")
                    && download.header("Content-Disposition").contains("course-scoresheet-" + RUN + ".csv"),
                    "the filled template downloads as CSV");
            check(download.body().contains("#stu.alpha,Alpha,Stu,alpha@example.test,8,10,#")
                    && download.body().contains("#stu.delta,Delta,Stu,delta@example.test,2,10,#")
                    && download.body().contains("#stu.extra,Extra,Stu,extra@example.test,,10,#"),
                    "computed marks fill the blanks and unmatched rows stay blank");
            check(Files.readString(template).contains("#stu.alpha,Alpha,Stu,alpha@example.test,,10,#"), "the template itself is not changed");

            Files.writeString(template, Files.readString(template).replace("alpha@example.test,,10", "alpha@example.test,5,10"));
            Map<String, Object> conflicting = coordinator.get(sheet).json();
            check(Boolean.FALSE.equals(conflicting.get("canExport")) && conflicting.get("conflictCount").equals(1L)
                    && String.valueOf(list(conflicting.get("conflicts")).get(0)).contains("existing mark 5 conflicts with computed mark 8"),
                    "a mark that disagrees with the run is a conflict in the preview");
            Resp blocked = coordinator.post(sheet, "{}");
            check(blocked.status() == 409 && blocked.body().contains("existing mark 5"), "and blocks the download");

            List<Object> events = list(signedIn(server.address(), "root.admin", PASSWORD).get("api/admin/audit?limit=200").json().get("events"));
            check(events.stream().map(WebServerTest::obj).anyMatch(e -> e.get("action").equals("export.scoresheet")
                    && e.get("outcome").equals("4 matched")) && events.stream().map(WebServerTest::obj)
                    .anyMatch(e -> e.get("action").equals("export.scoresheet") && e.get("outcome").equals("blocked")),
                    "course exports and blocked attempts are audited");
        } finally {
            server.stop();
        }
    }

    private static void userAdministration(URI base, Path root) throws Exception {
        Client admin = signedIn(base, "root.admin", PASSWORD);
        Resp users = admin.get("api/admin/users");
        check(users.status() == 200 && list(users.json().get("users")).size() == 10, "admins list users");
        check(!users.body().contains("pbkdf2") && !users.body().contains("password_hash"), "no password hashes are sent");
        check(list(users.json().get("roles")).size() == 4 && list(users.json().get("sections")).size() == 3, "roles and sections");

        check(admin.post("api/admin/users", newUser("ta.two", "TA", "[\"G2\"]", "short")).status() == 400, "passwords need 8 characters");
        check(admin.post("api/admin/users", newUser("ta.two", "TA", "[\"G9\"]", NEW_PASSWORD)).status() == 400, "unknown sections are refused");
        check(admin.post("api/admin/users", newUser("ta.two", "TA", "[]", NEW_PASSWORD)).status() == 400, "a TA needs a section");
        check(admin.post("api/admin/users", newUser("../x", "TA", "[\"G2\"]", NEW_PASSWORD)).status() == 400, "usernames are validated");
        check(admin.post("api/admin/users", newUser("ta.two", "WIZARD", "[\"G2\"]", NEW_PASSWORD)).status() == 400, "unknown roles are refused");
        String extra = newUser("ta.two", "TA", "[\"G2\"]", NEW_PASSWORD).replace("{", "{\"isAdmin\":true,");
        check(admin.post("api/admin/users", extra).status() == 400, "unexpected fields are refused");
        check(admin.send("POST", "api/admin/users", newUser("ta.two", "TA", "[\"G2\"]", NEW_PASSWORD), false, Map.of())
                .status() == 403, "user changes need the CSRF token");

        Resp created = admin.post("api/admin/users", newUser("ta.two", "TA", "[\"G2\"]", NEW_PASSWORD));
        check(created.status() == 201, "an admin creates a user (was " + created.status() + " " + created.body() + ")");
        check(obj(created.json().get("user")).get("username").equals("ta.two")
                && list(obj(created.json().get("user")).get("sections")).equals(List.of("G2")), "the created user");
        check(admin.post("api/admin/users", newUser("TA.TWO", "TA", "[\"G2\"]", NEW_PASSWORD)).status() == 409,
                "duplicate usernames (ignoring case) are a 409");
        Path usersFile = root.resolve("config/users.csv");
        UserDirectory saved = UserDirectory.load(usersFile, SectionDirectory.load(root.resolve("config/sections.csv")));
        check(saved.find("ta.two").isPresent(), "users.csv was rewritten with the new user");
        check(!Files.readString(usersFile).contains(NEW_PASSWORD), "users.csv holds no plaintext password");
        try (var leftovers = Files.list(usersFile.getParent())) {
            check(leftovers.noneMatch(p -> p.getFileName().toString().endsWith(".tmp")), "no temporary files are left behind");
        }
        Client taTwo = signedIn(base, "ta.two", NEW_PASSWORD);
        check(usernames(taTwo.get("api/runs/" + RUN).json().get("students")).equals(List.of(BETA)), "the new TA sees G2 only");

        Resp lastAdmin = admin.put("api/admin/users/root.admin", "{\"role\":\"professor\",\"allSections\":true}");
        check(lastAdmin.status() == 409 && lastAdmin.code().equals("conflict"), "the last active admin cannot be demoted");
        Resp self = admin.put("api/admin/users/root.admin", "{\"active\":false}");
        check(self.status() == 409, "an admin cannot deactivate themselves");
        check(admin.put("api/admin/users/nobody.here", "{\"active\":false}").status() == 404, "unknown users are a 404");
        check(admin.put("api/admin/users/ta.one", "{\"password\":\"" + NEW_PASSWORD + "\"}").status() == 400,
                "passwords are not changed through the profile update");

        Client taOne = signedIn(base, "ta.one", PASSWORD);
        check(usernames(taOne.get("api/runs/" + RUN).json().get("students")).equals(List.of(ALPHA, GAMMA)), "before the change");
        Resp moved = admin.put("api/admin/users/ta.one", "{\"sections\":[\"G2\"],\"displayName\":\"TA One (moved)\"}");
        check(moved.status() == 200 && list(obj(moved.json().get("user")).get("sections")).equals(List.of("G2")), "sections updated");
        check(usernames(taOne.get("api/runs/" + RUN).json().get("students")).equals(List.of(BETA)),
                "a section change applies to the user's next request");
        check(admin.put("api/admin/users/ta.one", "{\"role\":\"ta\",\"sections\":[]}").status() == 400, "a TA cannot lose every section");

        Resp deactivated = admin.put("api/admin/users/ta.one", "{\"active\":false}");
        check(deactivated.status() == 200 && Boolean.FALSE.equals(obj(deactivated.json().get("user")).get("active")), "deactivated");
        check(taOne.get("api/me").status() == 401, "deactivation signs the user out at once");
        check(new Client(base).post("api/login", login("ta.one", PASSWORD)).status() == 401, "a deactivated user cannot sign in");

        Client beta = signedIn(base, "stu.beta", PASSWORD);
        check(admin.post("api/admin/users/stu.beta/password", "{\"password\":\"short\"}").status() == 400, "short reset password");
        check(admin.post("api/admin/users/nobody.here/password", "{\"password\":\"" + NEW_PASSWORD + "\"}").status() == 404,
                "reset for an unknown user");
        Resp reset = admin.post("api/admin/users/stu.beta/password", "{\"password\":\"" + NEW_PASSWORD + "\"}");
        check(reset.status() == 200 && Boolean.TRUE.equals(reset.json().get("ok")), "password reset");
        check(beta.get("api/me").status() == 401, "a password reset signs the user out everywhere");
        check(new Client(base).post("api/login", login("stu.beta", PASSWORD)).status() == 401, "the old password stops working");
        signedIn(base, "stu.beta", NEW_PASSWORD);

        Resp audit = admin.get("api/admin/audit?limit=1000");
        check(audit.status() == 200, "admins read the audit log");
        String auditText = audit.body();
        for (String action : List.of("\"login\"", "\"logout\"", "\"access.denied\"", "\"export.marks\"", "\"user.create\"",
                "\"user.update\"", "\"user.password\"")) {
            check(auditText.contains("\"action\":" + action), "audit records " + action);
        }
        check(auditText.contains("\"outcome\":\"failed\"") && auditText.contains("\"outcome\":\"locked\""), "failed sign-ins are audited");
        check(!auditText.contains(PASSWORD) && !auditText.contains(NEW_PASSWORD) && !auditText.contains("Wrong-Password"),
                "passwords never reach the audit log");
        String auditFile = Files.readString(root.resolve("audit/access-log.csv"));
        check(!auditFile.contains(PASSWORD) && !auditFile.contains(NEW_PASSWORD) && !auditFile.contains("Wrong-Password"),
                "nor its file");
        List<Object> events = list(audit.json().get("events"));
        check(Instant.parse((String) obj(events.get(0)).get("at")).compareTo(
                Instant.parse((String) obj(events.get(events.size() - 1)).get("at"))) >= 0, "newest first");
        check(list(admin.get("api/admin/audit?limit=2").json().get("events")).size() == 2, "the limit is applied");
        check(admin.get("api/admin/audit?limit=0").status() == 400 && admin.get("api/admin/audit?limit=x").status() == 400,
                "bad limits are a 400");
    }

    private static void gradingJobs(URI base) throws Exception {
        Client prof = signedIn(base, "prof.all", PASSWORD);
        Client partial = signedIn(base, "prof.two", PASSWORD);
        check(partial.get("api/jobs").status() == 403 && partial.post("api/jobs", "{}").status() == 403,
                "a section-limited professor cannot list or start whole-class jobs");
        check(partial.get("api/runs/" + RUN + "/students/" + BETA).status() == 200
                && partial.get("api/runs/" + RUN + "/students/" + ALPHA).status() == 403,
                "restricting job access preserves the professor's existing result scope");
        check(list(prof.get("api/runs").json().get("runs")).size() == 1, "one run before grading (and now cached)");
        Map<String, Object> idle = prof.get("api/jobs").json();
        check(idle.get("current") == null && list(idle.get("jobs")).isEmpty(), "no jobs yet");
        check(prof.post("api/jobs", "{\"submissions\":\"C:/elsewhere\"}").status() == 400, "jobs accept no paths");

        Resp started = prof.post("api/jobs", "{}");
        check(started.status() == 202, "a job starts (was " + started.status() + " " + started.body() + ")");
        Map<String, Object> job = obj(started.json().get("job"));
        check(job.get("id").equals("job-1") && job.get("startedBy").equals("prof.all"), "job id and starter");
        Map<String, Object> done = await(prof, "job-1", "SUCCEEDED");
        check(done.get("runId").equals(SECOND_RUN) && done.get("finishedAt") instanceof String && done.get("error") == null,
                "a finished job names its run");
        Resp events = prof.get("api/jobs/job-1?after=0");
        Resp restrictedJob = partial.get("api/jobs/job-1");
        Resp restrictedEvents = partial.get("api/jobs/job-1/events?after=0");
        check(restrictedJob.status() == 403 && restrictedEvents.status() == 403
                && !restrictedEvents.body().contains("stu.new"),
                "knowing a completed job id cannot expose other sections' progress or marks");
        Client admin = signedIn(base, "root.admin", PASSWORD);
        check(admin.get("api/jobs").status() == 200 && admin.get("api/jobs/job-1/events").status() == 200,
                "administrators retain whole-class job visibility");
        List<Object> eventList = list(events.json().get("events"));
        check(!eventList.isEmpty() && obj(eventList.get(0)).get("seq").equals(1L), "events are numbered from 1");
        check(eventList.stream().map(e -> obj(e).get("type")).toList().containsAll(List.of("stage", "log", "progress")),
                "stage, log and progress events");
        check(!events.body().contains("</script>") && events.body().contains("\\u003c/script\\u003e"), "event text is escaped");
        long next = (Long) events.json().get("next");
        check(next == eventList.size(), "next is the last sequence number");
        Resp none = prof.get("api/jobs/job-1/events?after=" + next);
        check(list(none.json().get("events")).isEmpty() && none.json().get("next").equals(next), "nothing new after next");

        List<Object> runs = list(prof.get("api/runs").json().get("runs"));
        check(runs.size() == 2 && obj(runs.get(0)).get("runId").equals(SECOND_RUN), "the run list refreshes when a job finishes");
        check(prof.post("api/jobs/job-1/cancel", "{}").status() == 409, "a finished job cannot be cancelled");

        check(prof.post("api/jobs", "{}").status() == 202, "a second job starts");
        await(prof, "job-2", "RUNNING");
        Resp busy = prof.post("api/jobs", "{}");
        check(busy.status() == 409 && busy.code().equals("conflict"), "one job at a time");
        check(obj(prof.get("api/jobs").json().get("current")).get("id").equals("job-2"), "the running job is current");
        check(partial.post("api/jobs/job-2/cancel", "{}").status() == 403,
                "a section-limited professor cannot cancel a running whole-class job");
        check(obj(prof.get("api/jobs/job-2").json().get("job")).get("state").equals("RUNNING"),
                "denied cancellation does not change the coordinator's job");
        Resp cancel = prof.post("api/jobs/job-2/cancel", "{}");
        check(cancel.status() == 200, "a running job can be cancelled");
        await(prof, "job-2", "CANCELLED");

        check(prof.post("api/jobs", "{}").status() == 202, "a third job starts");
        Map<String, Object> failed = await(prof, "job-3", "FAILED");
        check(String.valueOf(failed.get("error")).contains("Synthetic failure"), "a failed job reports its error");
        List<Object> history = list(prof.get("api/jobs").json().get("jobs"));
        check(history.size() == 3 && obj(history.get(0)).get("id").equals("job-3"), "job history, newest first");

        check(prof.get("api/jobs/job-99").status() == 404 && prof.get("api/jobs/..%2F..").status() == 404
                && prof.get("api/jobs/job-1?after=x").status() == 400, "unknown jobs and bad queries");
        Client ta = signedIn(base, "ta.three", PASSWORD);
        check(ta.get("api/jobs/job-1").status() == 403 && ta.post("api/jobs/job-1/cancel", "{}").status() == 403,
                "TAs cannot follow or cancel jobs");
    }

    /** Saves a second run, waits for cancellation, or fails, depending on the call. */
    private static GradingJobs.Runner fakeRunner(Path results) {
        AtomicInteger calls = new AtomicInteger();
        return (listener, control) -> {
            int call = calls.incrementAndGet();
            listener.stage(PipelineStage.PREPARING);
            listener.log("synthetic log line </script>");
            listener.progress(1, 2, "2023-2024-stu.new");
            if (call == 2) {
                long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
                while (!control.isCancellationRequested() && System.nanoTime() < deadline) {
                    try {
                        Thread.sleep(10);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                throw new CancellationException("Grading was cancelled");
            }
            if (call == 3) {
                throw new IOException("Synthetic failure");
            }
            listener.stage(PipelineStage.SAVING);
            Path saved = new ResultStore(results).save(new GradingRun(SECOND_RUN, LocalDateTime.of(2026, 10, 14, 9, 0),
                    "synthetic source", List.of(student("2023-2024-stu.new", "G1", 3, 3, "", "", ""))));
            return saved.getFileName().toString();
        };
    }

    private static Map<String, Object> await(Client client, String id, String state) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        Map<String, Object> job = Map.of();
        while (System.nanoTime() < deadline) {
            Resp resp = client.get("api/jobs/" + id);
            check(resp.status() == 200, "job " + id + " can be followed");
            job = obj(resp.json().get("job"));
            if (job.get("state").equals(state)) {
                return job;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("job " + id + " did not reach " + state + " (last: " + job + ")");
    }

    // --------------------------------------------------------------- fixture

    private static Path fixture(Path root) throws IOException {
        Path config = Files.createDirectories(root.resolve("config"));
        Path web = Files.createDirectories(root.resolve("web"));
        Files.createDirectories(web.resolve("css"));
        Files.writeString(web.resolve("index.html"), "<!doctype html><title>Test app</title>");
        Files.writeString(web.resolve("app.js"), "export const ok = true;");
        Files.writeString(web.resolve("notes.md"), "# notes");
        Files.writeString(web.resolve("data.bin"), "binary");
        Files.writeString(web.resolve("css/app.css"), "body { margin: 0; }");
        Files.writeString(web.resolve(".hidden.json"), "{\"secret\": true}");
        Files.writeString(root.resolve("secret.txt"), "TOP-SECRET-FILE");

        Files.writeString(config.resolve("sections.csv"),
                "section,course,title\nG1,TEST101,G1 - Monday\nG2,TEST101,G2 - Tuesday\nG3,TEST101,G3 - Friday\n");
        String hash = PasswordHasher.hash(PASSWORD.toCharArray());
        StringBuilder users = new StringBuilder("# synthetic accounts for tests\nusername,name,role,sections,active,password_hash\n");
        users.append("root.admin,Test Admin,admin,*,yes,").append(hash).append('\n');
        users.append("prof.all,Prof All,professor,*,yes,").append(hash).append('\n');
        users.append("prof.two,Prof Two,professor,G2,yes,").append(hash).append('\n');
        users.append("ta.one,TA One,ta,G1,yes,").append(hash).append('\n');
        users.append("ta.three,TA Three,ta,G3,yes,").append(hash).append('\n');
        users.append("stu.alpha,Student Alpha,student,,yes,").append(hash).append('\n');
        users.append("stu.beta,Student Beta,student,,yes,").append(hash).append('\n');
        users.append("stu.gamma,Student Gamma,student,,yes,").append(hash).append('\n');
        users.append("stu.nopass,No Password,student,,yes,\n");
        users.append("stu.inactive,Inactive,student,,no,").append(hash).append('\n');
        Files.writeString(config.resolve("users.csv"), users);

        Path results = root.resolve("results");
        Path properties = config.resolve("app.properties");
        Files.writeString(properties, String.join("\n",
                "results.dir=" + slashes(results),
                "submissions.dir=" + slashes(root.resolve("submissions")),
                "rbac.users.file=" + slashes(config.resolve("users.csv")),
                "rbac.sections.file=" + slashes(config.resolve("sections.csv")),
                "rbac.audit.file=" + slashes(root.resolve("audit/access-log.csv")),
                "rbac.session.minutes=30",
                "web.host=127.0.0.1",
                "web.port=0",
                "web.static.dir=" + slashes(web),
                "web.demo.logins=true",
                "web.demo.password=" + PASSWORD,
                ""));

        GradingRun run = new GradingRun(RUN, LocalDateTime.of(2026, 10, 13, 12, 0), "synthetic source", List.of(
                student(ALPHA, "G1", 2, 6, "EXPECTED-ALPHA", "ACTUAL-ALPHA", "RAW-ALPHA-OUTPUT"),
                student(GAMMA, "G1", 4, 3, "x", "x", ""),
                student(BETA, "G2", 0, 0, "EXPECTED-BETA", "ACTUAL-BETA", "RAW-BETA"),
                student(DELTA, StudentResult.UNASSIGNED_SECTION, 1, 1, "", "", "")));
        Instant started = Instant.parse("2026-10-13T04:00:00Z");
        RunDiagnostics diagnostics = new RunDiagnostics("attempt-synthetic-1", RUN, RunDiagnostics.Outcome.COMPLETED,
                RunDiagnostics.Coverage.COMPLETE, started, started.plusSeconds(60), "synthetic source", List.of(
                        DiagnosticEntry.builder("TESTING", "RUNTIME_ERROR", DiagnosticEntry.Severity.ERROR).student(ALPHA)
                                .question("Q1").part("Q1a").tester("Q1aTester").detail("alpha failed")
                                .evidence("stdout", "ALPHA-EVIDENCE").build(),
                        DiagnosticEntry.builder("TESTING", "TIMEOUT", DiagnosticEntry.Severity.WARNING).student(BETA)
                                .question("Q2").part("Q2").tester("Q2Tester").detail("beta timed out")
                                .evidence("stderr", "BETA-EVIDENCE").build(),
                        DiagnosticEntry.message("PREPARING", "BATCH_NOTE", DiagnosticEntry.Severity.INFO, "batch-level note")));
        Path saved = new ResultStore(results).save(run, null, diagnostics);
        check(saved.getFileName().toString().equals(RUN), "fixture run saved under its id");
        return properties;
    }

    /** A student with Q1 (one part, Q1a out of 4) and Q2 (out of 6). */
    private static StudentResult student(String username, String section, double q1a, double q2, String expected,
            String actual, String raw) {
        PartResult partA = new PartResult("Q1a", "Q1", "Q1aTester", 4, q1a, status(q1a, 4),
                List.of(new TestCaseResult(1, "f(<x>)", expected, actual, q1a >= 4 ? TestOutcome.PASSED : TestOutcome.FAILED, "")),
                List.of(q1a >= 4 ? "1/1 tests passed" : "0/1 tests passed"), raw);
        PartResult partB = new PartResult("Q2", "Q2", "Q2Tester", 6, q2, status(q2, 6),
                List.of(new TestCaseResult(1, "g()", "6", String.valueOf(q2), q2 >= 6 ? TestOutcome.PASSED : TestOutcome.FAILED, "")),
                List.of(), "");
        return new StudentResult(username, section, List.of(new QuestionResult("Q1", 1, List.of(partA)),
                new QuestionResult("Q2", 1, List.of(partB))), 0, List.of(), q1a == 0 ? List.of("Q1: review") : List.of());
    }

    private static GradeStatus status(double awarded, double max) {
        return awarded <= 0 ? GradeStatus.ZERO : awarded >= max ? GradeStatus.FULL_MARKS : GradeStatus.PARTIAL;
    }

    private static String slashes(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/');
    }

    // ------------------------------------------------------------------ HTTP

    private record Resp(int status, String body, HttpHeaders headers) {
        Map<String, Object> json() {
            return Json.parseObject(body);
        }

        String code() {
            try {
                Object error = json().get("error");
                return error == null ? "" : String.valueOf(obj(error).get("code"));
            } catch (IllegalArgumentException e) {
                return "";
            }
        }

        String header(String name) {
            return headers.firstValue(name).orElse("");
        }
    }

    /** A browser stand-in: keeps the session cookie and CSRF token by hand. */
    private static final class Client {
        private final URI base;
        private String cookie;
        private String csrf;

        Client(URI base) {
            this.base = base;
        }

        Resp get(String path) throws Exception {
            return send("GET", path, null, true, Map.of());
        }

        Resp post(String path, String json) throws Exception {
            return send("POST", path, json, true, Map.of());
        }

        Resp put(String path, String json) throws Exception {
            return send("PUT", path, json, true, Map.of());
        }

        Resp send(String method, String path, String body, boolean withCsrf, Map<String, String> headers) throws Exception {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(30));
            if (cookie != null) {
                request.setHeader("Cookie", cookie);
            }
            if (withCsrf && csrf != null) {
                request.setHeader("X-CSRF-Token", csrf);
            }
            if (body != null) {
                request.setHeader("Content-Type", "application/json");
            }
            headers.forEach(request::setHeader);
            request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new Resp(response.statusCode(), response.body(), response.headers());
        }
    }

    private static Client signedIn(URI base, String username, String password) throws Exception {
        Client client = new Client(base);
        Resp resp = client.post("api/login", login(username, password));
        check(resp.status() == 200, username + " signs in (was " + resp.status() + " " + resp.body() + ")");
        String cookie = resp.headers().allValues("set-cookie").stream().filter(c -> c.startsWith("AG_SESSION="))
                .findFirst().orElseThrow(() -> new AssertionError("no session cookie"));
        client.cookie = cookie.substring(0, cookie.indexOf(';'));
        client.csrf = (String) resp.json().get("csrfToken");
        return client;
    }

    private static String login(String username, String password) {
        return "{\"username\":" + Json.quote(username) + ",\"password\":" + Json.quote(password) + "}";
    }

    private static String newUser(String username, String role, String sections, String password) {
        return "{\"username\":" + Json.quote(username) + ",\"displayName\":\"Synthetic\",\"role\":" + Json.quote(role)
                + ",\"sections\":" + sections + ",\"password\":" + Json.quote(password) + "}";
    }

    private static String errorMessage(Resp resp) {
        return String.valueOf(obj(resp.json().get("error")).get("message"));
    }

    private record RawResponse(int status, String text) {
    }

    /** Sends a request line exactly as written, so the client cannot normalise the path first. */
    private static RawResponse rawGet(int port, String path, String host) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(10_000);
            String request = "GET " + path + " HTTP/1.1\r\nHost: " + host + "\r\nConnection: close\r\n\r\n";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
            socket.getOutputStream().flush();
            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String statusLine = reader.readLine();
            StringBuilder text = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                text.append(line).append('\n');
            }
            String[] parts = statusLine == null ? new String[0] : statusLine.split(" ");
            return new RawResponse(parts.length > 1 ? Integer.parseInt(parts[1]) : -1, text.toString());
        }
    }

    private static boolean reachable(URI base) {
        try (Socket socket = new Socket(base.getHost(), base.getPort())) {
            return socket.isConnected();
        } catch (IOException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ JSON

    @SuppressWarnings("unchecked")
    private static Map<String, Object> obj(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object value) {
        return (List<Object>) value;
    }

    private static List<String> usernames(Object students) {
        return list(students).stream().map(s -> (String) obj(s).get("username")).toList();
    }

    /** A JSON number as a double (whole numbers arrive as Long, others as Double); NaN when absent. */
    private static double number(Object value) {
        return value instanceof Number n ? n.doubleValue() : Double.NaN;
    }

    private static List<String> names(Object items) {
        return list(items).stream().map(s -> (String) obj(s).get("name")).toList();
    }

    // ------------------------------------------------------------------ misc

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (var paths = Files.walk(root)) {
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

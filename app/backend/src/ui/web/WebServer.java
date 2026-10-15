package ui.web;

import java.io.IOException;
import java.io.PrintStream;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpServer;

import config.AppConfig;
import pipeline.GraderSettings;
import pipeline.GradingPipeline;
import rbac.AccessSettings;
import rbac.SectionDirectory;
import rbac.UserDirectory;
import ui.LaunchOptions;

/**
 * The local web dashboard: the browser app from {@code web.static.dir} plus the JSON API in
 * {@code app/web/API.md}, served by the JDK's built-in HTTP server. No Swing or AWT, so it runs
 * headless.
 *
 * <p>Startup reads the same config as the CLI and GUI (results folder, roster, users, sections),
 * fails fast when the users or sections file is missing, binds the port (keeping any
 * {@link BindException} in the cause chain), and prints the absolute paths it resolved, because
 * every configured path is relative to the working directory. It does not print its own address;
 * callers show {@link #address()}.
 *
 * <p>The HTTP dispatcher thread is not a daemon, so a started server keeps the JVM alive until
 * {@link #stop()} (also run by a shutdown hook on Ctrl+C).
 */
public final class WebServer {

    private static final int HTTP_THREADS = 4;

    private final HttpServer server;
    private final ExecutorService pool;
    private final GradingJobs jobs;
    private final URI address;
    private final Thread shutdownHook;
    private final AtomicBoolean stopped = new AtomicBoolean();

    private WebServer(HttpServer server, ExecutorService pool, GradingJobs jobs, URI address) {
        this.server = server;
        this.pool = pool;
        this.jobs = jobs;
        this.address = address;
        this.shutdownHook = new Thread(this::stop, "web-server-shutdown");
    }

    /**
     * Loads the config from {@code options}, binds {@code host:port} (overrides win over
     * {@code web.host}/{@code web.port}; port 0 picks a free port) and starts serving.
     *
     * @param hostOverride null to use {@code web.host}
     * @param portOverride null to use {@code web.port}
     * @throws IOException when the config, users or sections file cannot be read, the static
     *                     folder overlaps protected data, the host is unknown, or the port is busy
     *                     (a {@link BindException} is then in the cause chain)
     */
    public static WebServer start(LaunchOptions options, String hostOverride, Integer portOverride) throws IOException {
        Objects.requireNonNull(options, "options");
        AppConfig config = options.loadConfig();
        Path testers = options.testers();
        return start(config, hostOverride, portOverride, (listener, control) -> {
            GradingPipeline.Result result = new GradingPipeline(config, testers).run(listener, control);
            Path saved = result.savedTo().getFileName();
            return saved == null ? result.run().runId() : saved.toString();
        }, System.out);
    }

    /** Starts with an injected grading runner (tests use one that needs no submissions). */
    static WebServer start(AppConfig config, String hostOverride, Integer portOverride, GradingJobs.Runner runner,
            PrintStream out) throws IOException {
        GraderSettings grader = GraderSettings.from(config);
        AccessSettings access = AccessSettings.from(config);
        WebSettings web = WebSettings.from(config);
        String host = hostOverride == null || hostOverride.isBlank() ? web.host() : hostOverride.trim();
        int port = portOverride == null ? web.port() : portOverride;
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Web port must be from 0 to 65535, not " + port);
        }

        SectionDirectory sections = SectionDirectory.load(access.sectionsFile());
        UserDirectory users = UserDirectory.load(access.usersFile(), sections);
        Path staticRoot = staticRoot(web.staticDir(), List.of(grader.resultsDir(), access.usersFile(),
                access.sectionsFile(), access.auditFile()));

        InetSocketAddress bind = new InetSocketAddress(host, port);
        if (bind.isUnresolved()) {
            throw new UnknownHostException("Cannot resolve the web host '" + host + "'");
        }
        HttpServer server;
        try {
            server = HttpServer.create(bind, 0);
        } catch (BindException e) {
            BindException busy = new BindException("Cannot listen on " + host + ":" + port + " (" + e.getMessage()
                    + "); the port may already be in use");
            busy.initCause(e);
            throw busy;
        }
        ExecutorService pool = null;
        try {
            int actualPort = server.getAddress().getPort();
            boolean loopback = bind.getAddress().isLoopbackAddress();
            boolean demo = web.demoLogins() && loopback;
            WebContext ctx = new WebContext(config, grader, access, sections, users, runner,
                    new HostCheck(loopback, actualPort), demo, web.demoPassword(), Clock.systemUTC());

            server.createContext("/api/", new ApiRouter(ctx));
            server.createContext("/", new StaticFiles(staticRoot, ctx.hosts));
            pool = Executors.newFixedThreadPool(HTTP_THREADS, daemonThreads("web-http-"));
            server.setExecutor(pool);

            URI address = address(host, actualPort);
            WebServer webServer = new WebServer(server, pool, ctx.jobs, address);
            server.start();
            Runtime.getRuntime().addShutdownHook(webServer.shutdownHook);

            out.println("Results folder: " + absolute(grader.resultsDir())
                    + (Files.isDirectory(grader.resultsDir()) ? "" : " (does not exist yet: no saved runs)"));
            out.println("Users file:     " + absolute(access.usersFile()));
            out.println("Sections file:  " + absolute(access.sectionsFile()));
            out.println("Audit log:      " + absolute(access.auditFile()));
            out.println("Static files:   " + (staticRoot == null
                    ? absolute(web.staticDir()) + " (not found: the browser app will not load)" : staticRoot));
            if (web.demoLogins() && !demo) {
                out.println("Sample sign-ins are not listed: web.demo.logins only works on a loopback address.");
            } else if (demo) {
                out.println("Sample sign-ins are listed on the sign-in page (web.demo.logins=true). "
                        + "Turn this off before real use.");
            }
            return webServer;
        } catch (IOException | RuntimeException | Error e) {
            server.stop(0);
            if (pool != null) {
                pool.shutdownNow();
            }
            throw e;
        }
    }

    /** The base address, e.g. {@code http://127.0.0.1:8090/}, with the port actually bound. */
    public URI address() {
        return address;
    }

    /** Stops accepting requests, cancels a running grading job and releases the port. Safe to call twice. */
    public void stop() {
        if (!stopped.compareAndSet(false, true)) {
            return;
        }
        try {
            Runtime.getRuntime().removeShutdownHook(shutdownHook);
        } catch (IllegalStateException | IllegalArgumentException e) {
            // already shutting down (this may be the hook itself), or the hook was never added
        }
        jobs.shutdown();
        server.stop(0);
        pool.shutdownNow();
    }

    /**
     * The real path of the browser app folder, or null when it does not exist. Refuses a folder
     * that contains saved results, the user list, the section list or the audit log.
     */
    private static Path staticRoot(Path configured, List<Path> protectedPaths) throws IOException {
        Path folder = configured.toAbsolutePath().normalize();
        if (!Files.isDirectory(folder)) {
            return null;
        }
        Path real = folder.toRealPath();
        for (Path path : protectedPaths) {
            Path candidate = path.toAbsolutePath().normalize();
            if (Files.exists(candidate)) {
                candidate = candidate.toRealPath();
            }
            if (candidate.startsWith(real)) {
                throw new IOException("web.static.dir (" + real + ") must not contain " + candidate
                        + "; point it at the browser app folder (app/web)");
            }
        }
        return real;
    }

    private static URI address(String host, int port) throws IOException {
        String name = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
        try {
            return new URI("http", null, name, port, "/", null, null);
        } catch (URISyntaxException e) {
            throw new IOException("Cannot form a URL for host '" + host + "': " + e.getMessage(), e);
        }
    }

    private static Path absolute(Path path) {
        return path.toAbsolutePath().normalize();
    }

    private static ThreadFactory daemonThreads(String prefix) {
        AtomicInteger count = new AtomicInteger();
        return task -> {
            Thread thread = new Thread(task, prefix + count.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }
}

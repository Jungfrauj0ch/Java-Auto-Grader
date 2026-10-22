package ui.web;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

/**
 * Serves the browser app from {@code web.static.dir} on disk ({@code /} is {@code index.html}).
 *
 * <p>Requests are matched conservatively: every path segment must be a plain file or folder name
 * ({@code A-Z a-z 0-9 . _ -}, not starting with a dot), so percent-escapes, dot segments,
 * backslashes, drive letters and hidden files never reach the file system. The resolved file must
 * stay inside the folder (also after following links), must be a regular file, and must have one
 * of a few known extensions. There is no directory listing; everything else is a 404.
 */
final class StaticFiles implements HttpHandler {

    /** Largest file served; the app's assets are far smaller. */
    static final long MAX_FILE_BYTES = 8L * 1024 * 1024;

    private static final Pattern SAFE_PATH = Pattern.compile("(/[A-Za-z0-9_-][A-Za-z0-9._-]{0,127})*/?");

    private static final Map<String, String> TYPES = Map.of(
            "html", "text/html; charset=utf-8",
            "css", "text/css; charset=utf-8",
            "js", "text/javascript; charset=utf-8",
            "mjs", "text/javascript; charset=utf-8",
            "svg", "image/svg+xml",
            "png", "image/png",
            "ico", "image/x-icon",
            "json", "application/json; charset=utf-8",
            "md", "text/plain; charset=utf-8",
            "txt", "text/plain; charset=utf-8");

    private final Path root;
    private final HostCheck hosts;

    /**
     * @param root  real path of the app folder, or null when it does not exist (everything is a 404)
     * @param hosts Host header check shared with the API
     */
    StaticFiles(Path root, HostCheck hosts) {
        this.root = root;
        this.hosts = hosts;
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        try {
            Headers headers = exchange.getResponseHeaders();
            HttpIO.securityHeaders(headers);
            headers.set("Content-Security-Policy", HttpIO.APP_CSP);
            headers.set("Cache-Control", "no-cache");
            if (!hosts.hostAllowed(exchange)) {
                text(exchange, 400, "Unrecognised Host header.");
                return;
            }
            String method = exchange.getRequestMethod();
            if (!method.equals("GET") && !method.equals("HEAD")) {
                headers.set("Allow", "GET, HEAD");
                text(exchange, 405, "Method not allowed.");
                return;
            }
            Path file = resolve(exchange.getRequestURI().getRawPath());
            if (file == null) {
                text(exchange, 404, "Not found.");
                return;
            }
            byte[] body = Files.readAllBytes(file);
            HttpIO.send(exchange, 200, TYPES.get(extension(file)), body);
        } catch (IOException | RuntimeException e) {
            if (exchange.getResponseCode() == -1) {
                System.err.println("Static file request failed: " + HttpIO.printable(String.valueOf(e), 300));
                text(exchange, 500, "Server error.");
            }
        } finally {
            exchange.close();
        }
    }

    /** The file a raw request path names, or null when it is not a servable file inside the root. */
    Path resolve(String rawPath) throws IOException {
        if (root == null || rawPath == null || !rawPath.startsWith("/") || !SAFE_PATH.matcher(rawPath).matches()) {
            return null;
        }
        String relative = rawPath.equals("/") ? "index.html" : rawPath.substring(1);
        if (relative.endsWith("/")) {
            return null; // a folder: no listings
        }
        Path file = root;
        for (String segment : relative.split("/")) {
            file = file.resolve(segment);
        }
        file = file.normalize();
        if (!file.startsWith(root) || !TYPES.containsKey(extension(file)) || !Files.isRegularFile(file)) {
            return null;
        }
        Path real = file.toRealPath(); // follows links: the target must also be inside the root
        if (!real.startsWith(root) || !Files.isRegularFile(real) || Files.size(real) > MAX_FILE_BYTES) {
            return null;
        }
        return real;
    }

    private static String extension(Path file) {
        Path name = file.getFileName();
        if (name == null) {
            return "";
        }
        String text = name.toString();
        int dot = text.lastIndexOf('.');
        return dot < 0 ? "" : text.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static void text(HttpExchange exchange, int status, String message) throws IOException {
        HttpIO.send(exchange, status, "text/plain; charset=utf-8", message.getBytes(StandardCharsets.UTF_8));
    }
}

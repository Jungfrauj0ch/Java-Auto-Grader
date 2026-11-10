package ui.javelit;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * Local download links with configured expiry and capacity.
 * Saved files stream from disk; short generated text stays in memory.
 */
public final class ReportDownloads implements AutoCloseable {
    private final long lifetimeMillis;
    private final int maxLinks;
    private final Map<String, Download> downloads = new LinkedHashMap<>();
    private final Map<String, ReportAccess> reports = new LinkedHashMap<>();
    /* The grader page each report's back link returns to, learnt from the request that opened it. */
    private final Map<String, String> graderPages = new HashMap<>();
    /* App's Past gradings page; the report's "Back to grading results" link opens it. */
    private static final String GRADER_RESULTS_PATH = "/saved-results";
    private static final Pattern BACK_LINK = Pattern.compile("<span data-back-to-grader>(.*?)<a href=\"#\">(.*?)</a></span>");
    private HttpServer server;

    public ReportDownloads(ReportSettings settings) {
        Objects.requireNonNull(settings);
        lifetimeMillis = TimeUnit.SECONDS.toMillis(settings.downloadLifetimeSeconds());
        maxLinks = settings.maxDownloadLinks();
    }

    public synchronized String textLink(String text, String filename, String type) throws IOException {
        validateName(filename, type);
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        expire();
        for (var entry : downloads.entrySet()) {
            Download value = entry.getValue();
            if (value.file() == null && value.filename().equals(filename) && value.type().equals(type)
                    && Arrays.equals(bytes, value.bytes())) {
                return downloadAnchor(entry.getKey(), filename);
            }
        }
        return add(new Download(filename, type, bytes, null, false, 0, 0, expires()));
    }

    public synchronized String fileLink(ReportFiles.Report report) throws IOException {
        if (!report.available()) {
            throw new IOException(report.error());
        }
        return fileLink(report.file(), report.filename(), report.omitSections());
    }

    public synchronized String fileLink(Path file, String filename, boolean omitSections) throws IOException {
        validateName(filename, "text/csv");
        Path normalized = file.toAbsolutePath().normalize();
        ReportFiles.requireFile(normalized);
        long size = Files.size(normalized);
        long modified = Files.getLastModifiedTime(normalized).toMillis();
        expire();
        for (var entry : downloads.entrySet()) {
            Download value = entry.getValue();
            if (normalized.equals(value.file()) && value.filename().equals(filename)
                    && value.size() == size && value.modified() == modified
                    && value.omitSections() == omitSections) {
                return downloadAnchor(entry.getKey(), filename);
            }
        }
        return add(new Download(filename, "text/csv", null, normalized, omitSections, size, modified, expires()));
    }

    private String add(Download download) throws IOException {
        ensureServer();
        while (downloads.size() >= maxLinks) {
            downloads.remove(downloads.keySet().iterator().next());
        }
        String token = UUID.randomUUID().toString();
        downloads.put(token, download);
        return downloadAnchor(token, download.filename());
    }

    private void ensureServer() throws IOException {
        if (server != null) {
            return;
        }
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/download/", this::sendDownload);
        server.createContext("/plagiarism/", this::sendPlagiarism);
        server.start();
    }

    private void sendDownload(HttpExchange exchange) throws IOException {
        String token = exchange.getRequestURI().getPath().substring("/download/".length());
        Download value;
        synchronized (this) {
            value = downloads.get(token);
        }
        try {
            if (!exchange.getRequestMethod().equals("GET") || value == null || value.expires() <= System.currentTimeMillis()) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            if (value.file() != null) {
                // Old links must not silently point at an edited or replaced report.
                try {
                    ReportFiles.requireFile(value.file());
                    if (Files.size(value.file()) != value.size()
                            || Files.getLastModifiedTime(value.file()).toMillis() != value.modified()) {
                        exchange.sendResponseHeaders(404, -1);
                        return;
                    }
                } catch (IOException e) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
            }
            headers(exchange, value.type());
            exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + value.filename() + "\"");
            long length = value.file() == null ? value.bytes().length : value.omitSections() ? 0 : value.size();
            exchange.sendResponseHeaders(200, length == 0 ? 0 : length);
            try (OutputStream output = exchange.getResponseBody()) {
                if (value.file() == null) {
                    output.write(value.bytes());
                } else if (value.omitSections()) {
                    ReportFiles.copyScores(value.file(), output);
                } else {
                    Files.copy(value.file(), output);
                }
            }
        } finally {
            exchange.close();
        }
    }

    public synchronized String reportLink(Path folder) throws IOException {
        Path normalized = folder.toAbsolutePath().normalize();
        if (Files.isSymbolicLink(normalized)) {
            throw new IOException("Report folder is unavailable.");
        }
        ReportFiles.requireFile(normalized.resolve("index.html"));
        expire();
        for (var entry : reports.entrySet()) {
            if (entry.getValue().folder().equals(normalized)) {
                return reportAnchor(entry.getKey());
            }
        }
        ensureServer();
        while (reports.size() >= maxLinks) {
            reports.remove(reports.keySet().iterator().next());
        }
        String token = UUID.randomUUID().toString();
        reports.put(token, new ReportAccess(normalized, expires()));
        return reportAnchor(token);
    }

    private void sendPlagiarism(HttpExchange exchange) throws IOException {
        String[] pieces = exchange.getRequestURI().getPath().substring("/plagiarism/".length()).split("/", -1);
        ReportAccess report;
        synchronized (this) {
            report = pieces.length == 2 ? reports.get(pieces[0]) : null;
        }
        String filename = pieces.length == 2 ? pieces[1] : "";
        boolean supported = filename.equals("index.html") || filename.equals("pairs.csv") || filename.matches("pair-[0-9]+\\.html");
        try {
            if (!exchange.getRequestMethod().equals("GET") || report == null || !supported
                    || report.expires() <= System.currentTimeMillis()) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            Path file = report.folder().resolve(filename);
            try {
                ReportFiles.requireFile(file);
            } catch (IOException e) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            headers(exchange, filename.endsWith(".csv") ? "text/csv" : "text/html");
            // Only the report's own sorting/filtering script may run (allowed by its hash); see SCRIPT_SOURCE.
            exchange.getResponseHeaders().set("Content-Security-Policy",
                    "default-src 'none'; style-src 'unsafe-inline'; script-src " + plagiarism.HtmlReportWriter.SCRIPT_SOURCE
                            + "; base-uri 'none'; frame-ancestors 'none'");
            if (filename.endsWith(".html")) {
                rememberGraderPage(pieces[0], exchange);
                String graderPage;
                synchronized (this) { graderPage = graderPages.get(pieces[0]); }
                byte[] page = withBackLink(Files.readString(file, StandardCharsets.UTF_8), graderPage)
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, page.length);
                try (OutputStream output = exchange.getResponseBody()) { output.write(page); }
                return;
            }
            exchange.sendResponseHeaders(200, Files.size(file));
            try (OutputStream output = exchange.getResponseBody()) {
                Files.copy(file, output);
            }
        } finally {
            exchange.close();
        }
    }

    /*
     * Browsers send the grader's address (origin only, as it is another port) when the report link is
     * followed. Only a local grader on another port is accepted, so the link never leads to another site;
     * requests between report pages carry this server's own address and are ignored.
     */
    private synchronized void rememberGraderPage(String token, HttpExchange exchange) {
        String referer = exchange.getRequestHeaders().getFirst("Referer");
        if (referer == null || server == null) { return; }
        try {
            URI from = URI.create(referer);
            String host = from.getHost();
            boolean local = "localhost".equals(host) || "127.0.0.1".equals(host) || "[::1]".equals(host);
            boolean web = "http".equals(from.getScheme()) || "https".equals(from.getScheme());
            if (local && web && from.getPort() > 0 && from.getPort() != server.getAddress().getPort()) {
                graderPages.put(token, from.getScheme() + "://" + host + ":" + from.getPort() + GRADER_RESULTS_PATH);
            }
        } catch (IllegalArgumentException malformed) {
            // no usable address; the page is served without the back link
        }
    }

    /* Points the report's back link at graderPage, or removes the link when that is unknown. */
    static String withBackLink(String page, String graderPage) {
        Matcher link = BACK_LINK.matcher(page);
        if (graderPage == null) {
            return link.replaceAll("");
        }
        return link.replaceAll(Matcher.quoteReplacement("<span data-back-to-grader>") + "$1"
                + Matcher.quoteReplacement("<a href=\"" + graderPage + "\">") + "$2</a></span>");
    }

    private static void headers(HttpExchange exchange, String type) {
        exchange.getResponseHeaders().set("Content-Type", type + "; charset=UTF-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
    }

    private void expire() {
        long now = System.currentTimeMillis();
        downloads.values().removeIf(value -> value.expires() <= now);
        reports.values().removeIf(value -> value.expires() <= now);
        graderPages.keySet().retainAll(reports.keySet());
    }

    private long expires() {
        return System.currentTimeMillis() + lifetimeMillis;
    }

    private static void validateName(String filename, String type) throws IOException {
        if (!filename.matches("[A-Za-z0-9._-]+") || !List.of("text/plain", "text/csv").contains(type)) {
            throw new IOException("Unsupported download format.");
        }
    }

    /* Shared look for download and report links; inline because Jt.html content takes no page stylesheet. */
    private static final String BUTTON_STYLE = "display:inline-flex;align-items:center;gap:0.4rem;"
            + "margin:0.15rem 0;padding:0.4rem 0.85rem;border:1px solid #2563eb;border-radius:8px;"
            + "background:#2563eb;color:#ffffff;font-size:0.95rem;font-weight:500;line-height:1.4;"
            + "text-decoration:none;cursor:pointer";

    private String downloadAnchor(String token, String filename) {
        return "<a href='http://127.0.0.1:" + server.getAddress().getPort()
                + "/download/" + token + "' style='" + BUTTON_STYLE + "'>"
                + "<span aria-hidden='true'>&#x2193;</span>Download " + filename + "</a>";
    }

    private String reportAnchor(String token) {
        return "<a href='http://127.0.0.1:" + server.getAddress().getPort()
                + "/plagiarism/" + token + "/index.html' target='_blank' rel='noopener' style='" + BUTTON_STYLE + "'>"
                + "<span aria-hidden='true'>&#x2197;</span>Open the full code similarity report</a>";
    }

    @Override
    public synchronized void close() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        downloads.clear();
        reports.clear();
        graderPages.clear();
    }

    private record Download(String filename, String type, byte[] bytes, Path file, boolean omitSections,
            long size, long modified, long expires) {
    }

    private record ReportAccess(Path folder, long expires) {
    }
}

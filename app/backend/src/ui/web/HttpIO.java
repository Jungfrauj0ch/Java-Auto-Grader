package ui.web;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;

/** Request and response plumbing shared by the API router and the static file handler. */
final class HttpIO {

    /** Largest request body accepted (16 KiB). */
    static final int MAX_BODY = 16 * 1024;

    static final String JSON = "application/json; charset=utf-8";

    /** Name of the session cookie. */
    static final String SESSION_COOKIE = "AG_SESSION";

    /** Content-Security-Policy for the browser app, from {@code app/web/API.md}. */
    static final String APP_CSP = "default-src 'self'; img-src 'self' data:; object-src 'none'; base-uri 'none'; "
            + "frame-ancestors 'none'; form-action 'self'";

    /** API responses are data, never documents. */
    private static final String API_CSP = "default-src 'none'; frame-ancestors 'none'";

    private HttpIO() {
    }

    /** Headers every response carries. */
    static void securityHeaders(Headers headers) {
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Referrer-Policy", "no-referrer");
        headers.set("X-Frame-Options", "DENY");
        headers.set("Cross-Origin-Resource-Policy", "same-origin");
        headers.set("Cross-Origin-Opener-Policy", "same-origin");
    }

    /** Headers for API responses: no caching anywhere, and no rendering as a document. */
    static void apiHeaders(Headers headers) {
        securityHeaders(headers);
        headers.set("Cache-Control", "no-store");
        headers.set("Pragma", "no-cache");
        headers.set("Content-Security-Policy", API_CSP);
    }

    /** Sends a complete response. HEAD requests and empty bodies send no body. */
    static void send(HttpExchange exchange, int status, String contentType, byte[] body) throws IOException {
        Headers headers = exchange.getResponseHeaders();
        if (contentType != null) {
            headers.set("Content-Type", contentType);
        }
        boolean head = "HEAD".equals(exchange.getRequestMethod());
        if (head || body == null || body.length == 0) {
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    static void sendJson(HttpExchange exchange, int status, Object value) throws IOException {
        send(exchange, status, JSON, Json.write(value).getBytes(StandardCharsets.UTF_8));
    }

    /** The error envelope from the API contract. */
    static Json.Obj error(int status, String code, String message) {
        return Json.obj().put("error", Json.obj().put("status", status).put("code", code).put("message", message));
    }

    /**
     * Reads the request body as UTF-8, refusing more than {@link #MAX_BODY} bytes (413) and
     * malformed UTF-8 (400).
     */
    static String readBody(HttpExchange exchange) throws IOException {
        String length = exchange.getRequestHeaders().getFirst("Content-Length");
        if (length != null) {
            try {
                if (Long.parseLong(length.trim()) > MAX_BODY) {
                    throw ApiException.tooLarge();
                }
            } catch (NumberFormatException e) {
                throw ApiException.badRequest("Invalid Content-Length header.");
            }
        }
        byte[] bytes;
        try (InputStream in = exchange.getRequestBody()) {
            bytes = in.readNBytes(MAX_BODY + 1);
        }
        if (bytes.length > MAX_BODY) {
            throw ApiException.tooLarge();
        }
        try {
            return strictUtf8(bytes);
        } catch (CharacterCodingException e) {
            throw ApiException.badRequest("The request body is not valid UTF-8.");
        }
    }

    static String strictUtf8(byte[] bytes) throws CharacterCodingException {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        CharBuffer chars = decoder.decode(ByteBuffer.wrap(bytes));
        return chars.toString();
    }

    /** True when the request says its body is JSON ({@code application/json}, any parameters). */
    static boolean isJson(HttpExchange exchange) {
        String type = exchange.getRequestHeaders().getFirst("Content-Type");
        if (type == null) {
            return false;
        }
        int semicolon = type.indexOf(';');
        String media = (semicolon < 0 ? type : type.substring(0, semicolon)).trim();
        return media.equalsIgnoreCase("application/json");
    }

    /**
     * Splits a raw path after {@code prefix} into percent-decoded segments. Returns null when the
     * path is malformed or a segment decodes to something no identifier can contain (slashes,
     * backslashes, control characters, dot segments).
     */
    static List<String> segments(String rawPath, String prefix) {
        if (rawPath == null || !rawPath.startsWith(prefix)) {
            return null;
        }
        String rest = rawPath.substring(prefix.length());
        List<String> segments = new ArrayList<>();
        if (rest.isEmpty()) {
            return segments;
        }
        if (rest.endsWith("/")) {
            rest = rest.substring(0, rest.length() - 1);
        }
        for (String raw : rest.split("/", -1)) {
            String decoded = decode(raw, false);
            if (decoded == null || decoded.isEmpty() || decoded.equals(".") || decoded.equals("..")
                    || decoded.indexOf('/') >= 0 || decoded.indexOf('\\') >= 0 || hasControl(decoded)) {
                return null;
            }
            segments.add(decoded);
        }
        return segments;
    }

    /** Parses a raw query string; duplicate or malformed parameters are a 400. */
    static Map<String, String> query(String rawQuery) {
        Map<String, String> params = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return params;
        }
        if (rawQuery.length() > 2048) {
            throw ApiException.badRequest("Query string is too long.");
        }
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String name = decode(eq < 0 ? pair : pair.substring(0, eq), true);
            String value = decode(eq < 0 ? "" : pair.substring(eq + 1), true);
            if (name == null || value == null || hasControl(name) || hasControl(value)) {
                throw ApiException.badRequest("Malformed query string.");
            }
            if (params.putIfAbsent(name, value) != null) {
                throw ApiException.badRequest("Query parameter '" + name + "' was given more than once.");
            }
        }
        return params;
    }

    /** Strict percent-decoding to UTF-8; null when the escape sequences or the bytes are invalid. */
    static String decode(String raw, boolean plusIsSpace) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '%') {
                if (i + 2 >= raw.length()) {
                    return null;
                }
                int hi = Character.digit(raw.charAt(i + 1), 16);
                int lo = Character.digit(raw.charAt(i + 2), 16);
                if (hi < 0 || lo < 0) {
                    return null;
                }
                bytes.write(hi * 16 + lo);
                i += 2;
            } else if (c == '+' && plusIsSpace) {
                bytes.write(' ');
            } else if (c < 0x80) {
                bytes.write(c);
            } else {
                byte[] encoded = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                bytes.write(encoded, 0, encoded.length);
            }
        }
        try {
            return strictUtf8(bytes.toByteArray());
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    static boolean hasControl(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                return true;
            }
        }
        return false;
    }

    /** One line of at most {@code max} characters with control characters replaced, for logs and job events. */
    static String printable(String text, int max) {
        if (text == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(Math.min(text.length(), max));
        for (int i = 0; i < text.length() && out.length() < max; i++) {
            char c = text.charAt(i);
            out.append(c < 0x20 || c == 0x7f || c == 0x2028 || c == 0x2029 ? ' ' : c);
        }
        if (text.length() > max) {
            out.append("...");
        }
        return out.toString();
    }

    /** {@code Set-Cookie} value for a new session: script-proof, same-site only, whole app. */
    static String sessionCookie(String token) {
        return SESSION_COOKIE + "=" + token + "; HttpOnly; SameSite=Strict; Path=/";
    }

    /** {@code Set-Cookie} value that removes the session cookie. */
    static String clearedSessionCookie() {
        return SESSION_COOKIE + "=; Max-Age=0; HttpOnly; SameSite=Strict; Path=/";
    }

    /** Every value of the named cookie, in header order. */
    static List<String> cookies(HttpExchange exchange, String name) {
        List<String> values = new ArrayList<>();
        List<String> headers = exchange.getRequestHeaders().get("Cookie");
        if (headers == null) {
            return values;
        }
        for (String header : headers) {
            for (String part : header.split(";")) {
                int eq = part.indexOf('=');
                if (eq > 0 && part.substring(0, eq).trim().equals(name)) {
                    String value = part.substring(eq + 1).trim();
                    if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                        value = value.substring(1, value.length() - 1);
                    }
                    if (!value.isEmpty()) {
                        values.add(value);
                    }
                }
            }
        }
        return values;
    }
}

package ui.web;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.sun.net.httpserver.HttpExchange;

import auth.Session;
import rbac.User;

/**
 * One API request after routing: decoded path segments and parameters, the signed-in session
 * and user (looked up fresh for this request), the query string and the JSON body. The helpers
 * that read body fields answer 400 for missing, mistyped, oversized or unexpected fields.
 */
final class ApiRequest {

    private final HttpExchange exchange;
    private final List<String> segments;
    private final Map<String, String> params;
    private Map<String, String> query;
    private Map<String, Object> body = Map.of();
    private Session session;
    private User user;

    ApiRequest(HttpExchange exchange, List<String> segments, Map<String, String> params) {
        this.exchange = exchange;
        this.segments = List.copyOf(segments);
        this.params = Map.copyOf(params);
    }

    HttpExchange exchange() {
        return exchange;
    }

    String method() {
        return exchange.getRequestMethod();
    }

    /** The decoded path, for logs and the audit trail (control characters removed, length capped). */
    String path() {
        return HttpIO.printable("/api/" + String.join("/", segments), 200);
    }

    /** A named path parameter such as {@code runId}; never null for a matched route. */
    String param(String name) {
        String value = params.get(name);
        if (value == null) {
            throw new IllegalStateException("No path parameter " + name);
        }
        return value;
    }

    /** A query parameter, or null when absent; a malformed query string is a 400. */
    String query(String name) {
        if (query == null) {
            query = HttpIO.query(exchange.getRequestURI().getRawQuery());
        }
        return query.get(name);
    }

    void signedIn(Session session, User user) {
        this.session = session;
        this.user = user;
    }

    /** The session; null only on public routes. */
    Session session() {
        return session;
    }

    /** The signed-in user as of this request; null only on public routes. */
    User user() {
        return user;
    }

    /** Sets the parsed JSON body; members whose value is {@code null} count as absent. */
    void body(Map<String, Object> value) {
        Map<String, Object> copy = new LinkedHashMap<>();
        value.forEach((name, member) -> {
            if (member != null) {
                copy.put(name, member);
            }
        });
        this.body = Collections.unmodifiableMap(copy);
    }

    /** True when the body has the field with a non-null value. */
    boolean has(String name) {
        return body.containsKey(name);
    }

    /** Rejects fields other than the given ones, so a misspelt or unsupported field is never ignored. */
    void allowOnly(Set<String> names) {
        for (String field : body.keySet()) {
            if (!names.contains(field)) {
                throw ApiException.badRequest("Unexpected field '" + HttpIO.printable(field, 40) + "'.");
            }
        }
    }

    /** A string field; null when absent and not required. */
    String text(String name, boolean required, int maxLength) {
        Object value = body.get(name);
        if (value == null) {
            if (required) {
                throw ApiException.badRequest("Field '" + name + "' is required.");
            }
            return null;
        }
        if (!(value instanceof String text)) {
            throw ApiException.badRequest("Field '" + name + "' must be a string.");
        }
        if (text.length() > maxLength) {
            throw ApiException.badRequest("Field '" + name + "' is longer than " + maxLength + " characters.");
        }
        return text;
    }

    /** A boolean field, or null when absent. */
    Boolean bool(String name) {
        Object value = body.get(name);
        if (value == null) {
            return null;
        }
        if (!(value instanceof Boolean flag)) {
            throw ApiException.badRequest("Field '" + name + "' must be true or false.");
        }
        return flag;
    }

    /** An array-of-strings field, or null when absent. */
    List<String> texts(String name, int maxItems, int maxLength) {
        Object value = body.get(name);
        if (value == null) {
            return null;
        }
        if (!(value instanceof List<?> items) || items.size() > maxItems) {
            throw ApiException.badRequest("Field '" + name + "' must be a list of at most " + maxItems + " strings.");
        }
        List<String> texts = new ArrayList<>();
        for (Object item : items) {
            if (!(item instanceof String text) || text.length() > maxLength) {
                throw ApiException.badRequest("Field '" + name + "' must be a list of short strings.");
            }
            texts.add(text);
        }
        return texts;
    }
}

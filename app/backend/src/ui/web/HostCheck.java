package ui.web;

import java.util.Locale;
import java.util.regex.Pattern;

import com.sun.net.httpserver.HttpExchange;

/**
 * Checks the {@code Host} and {@code Origin} request headers.
 *
 * <p>When the server listens on a loopback address, a page on another site can still reach it by
 * pointing its own host name at 127.0.0.1 (DNS rebinding). Such requests carry the attacker's host
 * name in {@code Host}, so a loopback server accepts only loopback host names ({@code localhost},
 * {@code 127.x.x.x}, {@code [::1]}) on its own port. A server deliberately bound to another
 * address cannot know every name it is reached by, so it skips the {@code Host} check.
 *
 * <p>{@code Origin}, when a browser sends it, must be {@code http://} plus the request's own
 * {@code Host}: the page that sent the request was served by this server.
 */
final class HostCheck {

    private static final Pattern IPV4_LOOPBACK = Pattern.compile("127\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}");

    private final boolean loopbackOnly;
    private final int port;

    HostCheck(boolean loopbackOnly, int port) {
        this.loopbackOnly = loopbackOnly;
        this.port = port;
    }

    /** True when the {@code Host} header names this server. */
    boolean hostAllowed(HttpExchange exchange) {
        String host = exchange.getRequestHeaders().getFirst("Host");
        if (!loopbackOnly) {
            return true;
        }
        return host != null && loopbackHost(host.trim(), port);
    }

    /** True when there is no {@code Origin} header, or it is this server as addressed by the request. */
    boolean originAllowed(HttpExchange exchange) {
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        if (origin == null) {
            return true;
        }
        String host = exchange.getRequestHeaders().getFirst("Host");
        if (host == null || host.isBlank()) {
            return false;
        }
        return origin.trim().equalsIgnoreCase("http://" + host.trim());
    }

    /** True for {@code localhost}, {@code 127.x.x.x} or {@code [::1]} with the given port. */
    static boolean loopbackHost(String header, int port) {
        String name;
        String portText;
        if (header.startsWith("[")) {
            int close = header.indexOf(']');
            if (close < 0) {
                return false;
            }
            name = header.substring(1, close);
            String rest = header.substring(close + 1);
            if (!rest.isEmpty() && !rest.startsWith(":")) {
                return false;
            }
            portText = rest.isEmpty() ? null : rest.substring(1);
            if (!name.equals("::1") && !name.equals("0:0:0:0:0:0:0:1")) {
                return false;
            }
        } else {
            int colon = header.indexOf(':');
            name = colon < 0 ? header : header.substring(0, colon);
            portText = colon < 0 ? null : header.substring(colon + 1);
            String lower = name.toLowerCase(Locale.ROOT);
            if (!lower.equals("localhost") && !validLoopbackIpv4(lower)) {
                return false;
            }
        }
        if (portText == null) {
            return port == 80;
        }
        if (portText.isEmpty() || portText.length() > 5 || !portText.chars().allMatch(Character::isDigit)) {
            return false;
        }
        return Integer.parseInt(portText) == port;
    }

    private static boolean validLoopbackIpv4(String name) {
        if (!IPV4_LOOPBACK.matcher(name).matches()) {
            return false;
        }
        for (String octet : name.split("\\.")) {
            if (Integer.parseInt(octet) > 255) {
                return false;
            }
        }
        return true;
    }
}

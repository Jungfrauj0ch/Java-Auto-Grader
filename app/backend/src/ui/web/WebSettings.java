package ui.web;

import java.nio.file.Path;
import java.util.Locale;

import config.AppConfig;

/**
 * Web dashboard settings from the shared properties file. Every key has a default so older
 * config files keep working.
 *
 * <pre>
 * web.host=127.0.0.1           address to bind; keep it on loopback unless you mean to share it
 * web.port=8090                0 picks a free port
 * web.static.dir=app/web       the single-page app, served as static files
 * web.demo.logins=false        list the sample accounts on the sign-in page (loopback only)
 * web.demo.password=           the shared sample password shown with them
 * </pre>
 *
 * @param host         host name or address to bind
 * @param port         TCP port, 0..65535
 * @param staticDir    folder of the browser app
 * @param demoLogins   whether the sign-in page may list sample accounts
 * @param demoPassword the sample password published with them (empty when unset)
 */
public record WebSettings(String host, int port, Path staticDir, boolean demoLogins, String demoPassword) {

    public static final String DEFAULT_HOST = "127.0.0.1";
    public static final int DEFAULT_PORT = 8090;

    public WebSettings {
        host = host == null || host.isBlank() ? DEFAULT_HOST : host.trim();
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Web port must be from 0 to 65535, not " + port);
        }
        demoPassword = demoPassword == null ? "" : demoPassword;
    }

    public static WebSettings from(AppConfig config) {
        String portText = config.optional("web.port", String.valueOf(DEFAULT_PORT));
        int port;
        try {
            port = Integer.parseInt(portText);
        } catch (NumberFormatException e) {
            port = -1;
        }
        if (port < 0 || port > 65535) {
            throw new IllegalStateException("Config value web.port=" + portText + " must be a port number from 0 to 65535");
        }
        return new WebSettings(
                config.optional("web.host", DEFAULT_HOST),
                port,
                Path.of(config.optional("web.static.dir", "app/web")),
                bool(config.optional("web.demo.logins", "false")),
                config.optional("web.demo.password", ""));
    }

    private static boolean bool(String value) {
        String v = value.trim().toLowerCase(Locale.ROOT);
        return v.equals("true") || v.equals("yes") || v.equals("on");
    }

    /** Hides the sample password from logs and stack traces. */
    @Override
    public String toString() {
        return "WebSettings[host=" + host + ", port=" + port + ", staticDir=" + staticDir
                + ", demoLogins=" + demoLogins + "]";
    }
}

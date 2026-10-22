package rbac;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;

import config.AppConfig;

/**
 * Access-control settings from the shared properties file. Every key has a default so older
 * config files keep working.
 *
 * <pre>
 * rbac.users.file=app/backend/config/users.csv
 * rbac.sections.file=app/backend/config/sections.csv
 * rbac.audit.file=output/audit/access-log.csv   kept outside results.dir
 * rbac.session.minutes=60                       idle time before a session expires
 * rbac.gui.login=false                          true makes the Swing GUI ask for a sign-in
 * </pre>
 */
public record AccessSettings(Path usersFile, Path sectionsFile, Path auditFile, Duration sessionTimeout,
        boolean guiLogin) {

    public static AccessSettings from(AppConfig config) {
        String minutes = config.optional("rbac.session.minutes", "60");
        long parsed;
        try {
            parsed = Long.parseLong(minutes);
        } catch (NumberFormatException e) {
            parsed = -1;
        }
        if (parsed < 1 || parsed > 24 * 60) {
            throw new IllegalStateException("Config value rbac.session.minutes=" + minutes
                    + " must be a whole number of minutes from 1 to 1440");
        }
        return new AccessSettings(
                Path.of(config.optional("rbac.users.file", "app/backend/config/users.csv")),
                Path.of(config.optional("rbac.sections.file", "app/backend/config/sections.csv")),
                Path.of(config.optional("rbac.audit.file", "output/audit/access-log.csv")),
                Duration.ofMinutes(parsed),
                bool(config.optional("rbac.gui.login", "false")));
    }

    private static boolean bool(String value) {
        String v = value.trim().toLowerCase(Locale.ROOT);
        return v.equals("true") || v.equals("yes") || v.equals("on");
    }
}

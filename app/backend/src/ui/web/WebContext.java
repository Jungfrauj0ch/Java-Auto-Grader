package ui.web;

import java.io.IOException;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

import auth.AuthService;
import auth.SessionManager;
import config.AppConfig;
import grading.ResultStore;
import pipeline.GraderSettings;
import rbac.AccessPolicy;
import rbac.AccessSettings;
import rbac.AuditLog;
import rbac.SectionDirectory;
import rbac.UserDirectory;

/**
 * Everything the request handlers share: settings, the access policy, sign-in and sessions, the
 * user directory, the audit log, the run catalogue and grading jobs. Built once by
 * {@link WebServer}; every field is thread-safe.
 */
final class WebContext {

    static final String APP_NAME = "Java Auto-Grader";

    final AppConfig config;
    final GraderSettings grader;
    final AccessSettings access;
    final SectionDirectory sections;
    final AccessPolicy policy = AccessPolicy.standard();
    final SessionManager sessions;
    final AuthService auth;
    final AuditLog audit;
    final ResultStore store;
    final RunCatalog catalog;
    final GradingJobs jobs;
    final HostCheck hosts;
    final boolean demoLogins;
    final String demoPassword;
    final Clock clock;

    /** The current users; replaced as a whole after every admin change (UserDirectory is immutable). */
    private final AtomicReference<UserDirectory> users;
    private final Object usersLock = new Object();

    WebContext(AppConfig config, GraderSettings grader, AccessSettings access, SectionDirectory sections,
            UserDirectory users, GradingJobs.Runner runner, HostCheck hosts, boolean demoLogins, String demoPassword,
            Clock clock) {
        this.config = config;
        this.grader = grader;
        this.access = access;
        this.sections = sections;
        this.users = new AtomicReference<>(users);
        this.clock = clock;
        this.sessions = new SessionManager(access.sessionTimeout(), clock);
        this.auth = new AuthService(this.users::get, sessions, clock);
        this.audit = new AuditLog(access.auditFile(), clock);
        this.store = new ResultStore(grader.resultsDir());
        this.catalog = new RunCatalog(store, clock);
        this.jobs = new GradingJobs(runner, catalog, clock, job -> audit.record(job.startedBy(), "job.finish",
                job.id() + (job.runId() == null ? "" : " " + job.runId()), job.state().name()));
        this.hosts = hosts;
        this.demoLogins = demoLogins;
        this.demoPassword = demoPassword == null ? "" : demoPassword;
    }

    UserDirectory users() {
        return users.get();
    }

    /**
     * Applies one change to the user directory: the change runs on the current directory, the
     * result is written to {@code users.csv} atomically, and only then becomes current. Changes
     * are serialised so concurrent edits cannot overwrite each other.
     */
    UserDirectory updateUsers(UnaryOperator<UserDirectory> change) throws IOException {
        synchronized (usersLock) {
            UserDirectory updated = change.apply(users.get());
            updated.write(access.usersFile());
            users.set(updated);
            return updated;
        }
    }
}

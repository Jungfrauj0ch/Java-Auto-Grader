package ui.gui;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Frame;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.time.Clock;
import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingWorker;
import javax.swing.WindowConstants;

import auth.AuthService;
import auth.Session;
import auth.SessionManager;
import config.AppConfig;
import rbac.AccessPolicy;
import rbac.AccessSettings;
import rbac.AuditLog;
import rbac.SectionDirectory;
import rbac.User;
import rbac.UserDirectory;
import ui.LaunchOptions;

/**
 * Start-up gate for the grading window. Reads the launch config off the event thread; when
 * {@code rbac.gui.login} is off it opens the window straight away for the local operator,
 * otherwise it asks for a course account and checks it with {@link AuthService} (so the usual
 * lockout applies). Students are turned away. Quitting or closing the dialog ends the program.
 *
 * <p>The password is read into a {@code char[]}, handed to the sign-in check (which wipes it) and
 * never logged or kept.
 */
final class LoginDialog extends JDialog {

    private static final long serialVersionUID = 1L;

    /**
     * Shared for the whole process so failed attempts still count after a sign-out and a new
     * dialog; the users file is re-read each time the dialog loads. Event thread only.
     */
    private static final AtomicReference<UserDirectory> DIRECTORY = new AtomicReference<>();
    private static AuthService auth;

    private final transient LaunchOptions options;
    private final transient Consumer<GuiAccess> onSignedIn;
    private final transient AccessPolicy policy = AccessPolicy.standard();
    private transient AuditLog audit;

    private final JTextField username = new JTextField(22);
    private final JPasswordField password = new JPasswordField(22);
    private final JTextArea message = new JTextArea(3, 30);
    private final JButton signInButton = new JButton("Sign in");
    private final JButton retryButton = new JButton("Retry");
    private final JButton quitButton = new JButton("Quit");
    private boolean ready;
    private boolean working;
    private boolean finished;

    /**
     * Decides whether a sign-in is needed and continues with {@code onSignedIn} on the event
     * thread once someone may use the window. Call on the event thread.
     */
    static void start(LaunchOptions options, Consumer<GuiAccess> onSignedIn) {
        new LoginDialog(options, onSignedIn).load();
    }

    private LoginDialog(LaunchOptions options, Consumer<GuiAccess> onSignedIn) {
        super((Frame) null, "Java Auto-Grader - Sign in", ModalityType.APPLICATION_MODAL);
        this.options = options;
        this.onSignedIn = onSignedIn;
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent event) { quit(); }
        });

        JPanel content = new JPanel(new BorderLayout(8, 10));
        content.setBorder(BorderFactory.createEmptyBorder(14, 16, 12, 16));
        JLabel heading = new JLabel("Sign in to the grading engine");
        heading.setFont(Ui.bold(heading.getFont(), 15f));
        JPanel north = new JPanel(new BorderLayout(0, 2));
        north.add(heading, BorderLayout.NORTH);
        north.add(Ui.caption("Use your course account. Students use the web dashboard instead."), BorderLayout.SOUTH);
        content.add(north, BorderLayout.NORTH);

        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(3, 2, 3, 6);
        c.anchor = GridBagConstraints.LINE_END;
        JLabel userLabel = new JLabel("Username:");
        userLabel.setLabelFor(username);
        form.add(userLabel, c);
        c.gridy = 1;
        JLabel passwordLabel = new JLabel("Password:");
        passwordLabel.setLabelFor(password);
        form.add(passwordLabel, c);
        c.gridx = 1;
        c.gridy = 0;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.anchor = GridBagConstraints.LINE_START;
        form.add(username, c);
        c.gridy = 1;
        form.add(password, c);
        content.add(form, BorderLayout.CENTER);

        message.setEditable(false);
        message.setLineWrap(true);
        message.setWrapStyleWord(true);
        message.setOpaque(false);
        message.setFocusable(false);
        message.setBorder(BorderFactory.createEmptyBorder(4, 2, 4, 2));
        message.setFont(username.getFont());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.add(retryButton);
        buttons.add(quitButton);
        buttons.add(signInButton);
        JPanel south = new JPanel(new BorderLayout(0, 6));
        south.add(message, BorderLayout.CENTER);
        south.add(buttons, BorderLayout.SOUTH);
        content.add(south, BorderLayout.SOUTH);
        setContentPane(content);

        signInButton.addActionListener(e -> signIn());
        retryButton.addActionListener(e -> load());
        quitButton.addActionListener(e -> quit());
        getRootPane().setDefaultButton(signInButton);

        // Packing makes the dialog displayable, which keeps Swing running while the config loads.
        pack();
        setMinimumSize(new Dimension(Math.max(getWidth(), 440), getHeight()));
        setResizable(false);
        setLocationRelativeTo(null);
    }

    // ------------------------------------------------------------------ loading

    private record Startup(boolean loginRequired, AccessSettings settings, UserDirectory users) {
    }

    private void load() {
        ready = false;
        working = true;
        status(false, "Loading sign-in settings...");
        new SwingWorker<Startup, Void>() {
            @Override
            protected Startup doInBackground() throws Exception {
                AppConfig config = options.loadConfig();
                AccessSettings settings = AccessSettings.from(config);
                if (!settings.guiLogin()) {
                    return new Startup(false, settings, null);
                }
                SectionDirectory sections = SectionDirectory.load(settings.sectionsFile());
                return new Startup(true, settings, UserDirectory.load(settings.usersFile(), sections));
            }

            @Override
            protected void done() {
                working = false;
                try {
                    Startup startup = get();
                    if (!startup.loginRequired()) {
                        open(GuiAccess.localOperator());
                        return;
                    }
                    DIRECTORY.set(startup.users());
                    if (auth == null) {
                        auth = new AuthService(DIRECTORY::get,
                                new SessionManager(startup.settings().sessionTimeout(), Clock.systemUTC()),
                                Clock.systemUTC());
                    }
                    audit = new AuditLog(startup.settings().auditFile(), Clock.systemUTC());
                    ready = true;
                    status(false, " ");
                    username.requestFocusInWindow();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    status(true, "Loading the sign-in settings was interrupted.");
                } catch (ExecutionException e) {
                    status(true, "Cannot load the sign-in settings: " + reason(e.getCause())
                            + "\nCheck the config and the rbac.* files, then press Retry.");
                }
                if (!isVisible() && !finished) {
                    setVisible(true); // modal: returns once the dialog is closed
                }
            }
        }.execute();
    }

    // ------------------------------------------------------------------ sign-in

    private record Outcome(User user, Session session, String problem) {
    }

    private void signIn() {
        if (!ready || working) {
            return;
        }
        String name = username.getText().trim();
        char[] secret = password.getPassword();
        password.setText("");
        if (name.isEmpty() || secret.length == 0) {
            Arrays.fill(secret, '\0');
            if (name.isEmpty()) {
                status(true, "Enter your username and password.");
                username.requestFocusInWindow();
            } else {
                status(false, " ");
                password.requestFocusInWindow();
            }
            return;
        }
        working = true;
        status(false, "Checking...");
        AuthService service = auth;
        AuditLog log = audit;
        new SwingWorker<Outcome, Void>() {
            @Override
            protected Outcome doInBackground() {
                try {
                    AuthService.LoginResult result = service.login(name, secret);
                    if (!result.ok()) {
                        log.record(name, "gui.sign-in", "desktop", result.locked() ? "locked" : "failed");
                        return new Outcome(null, null, result.locked()
                                ? "Too many failed sign-ins for this account. Wait a few minutes and try again."
                                : "Incorrect username or password.");
                    }
                    Session session = result.session().get();
                    Optional<User> user = service.currentUser(session);
                    String refusal = GuiAccess.refusal(user.orElse(null));
                    if (refusal != null) {
                        service.logout(session.token());
                        log.record(name, "gui.sign-in", "desktop", "refused");
                        return new Outcome(null, null, user.isPresent() ? refusal : "Incorrect username or password.");
                    }
                    log.record(user.get().username(), "gui.sign-in", "desktop", "ok");
                    return new Outcome(user.get(), session, null);
                } finally {
                    Arrays.fill(secret, '\0');
                }
            }

            @Override
            protected void done() {
                working = false;
                try {
                    Outcome outcome = get();
                    if (outcome.problem() != null) {
                        status(true, outcome.problem());
                        password.requestFocusInWindow();
                        return;
                    }
                    String token = outcome.session().token();
                    String who = outcome.user().username();
                    open(GuiAccess.signedIn(outcome.user(), policy, () -> {
                        service.logout(token);
                        log.record(who, "gui.sign-out", "desktop", "ok");
                    }));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    status(true, "Signing in was interrupted.");
                } catch (ExecutionException e) {
                    status(true, "Cannot sign in: " + reason(e.getCause()));
                }
            }
        }.execute();
    }

    /** Opens the grading window, then closes this dialog (in that order, so Swing never idles out). */
    private void open(GuiAccess access) {
        try {
            onSignedIn.accept(access);
        } catch (RuntimeException e) {
            access.signOut();
            ready = false;
            status(true, "Cannot open the grading window: " + reason(e));
            if (!isVisible()) {
                setVisible(true);
            }
            return;
        }
        finished = true;
        dispose();
    }

    private void quit() {
        finished = true;
        dispose();
        System.exit(0);
    }

    // ---------------------------------------------------------------- helpers

    /** Updates the message line and which controls are usable for the current state. */
    private void status(boolean problem, String text) {
        message.setForeground(problem ? Ui.BAD : Ui.MUTED);
        message.setText(text);
        boolean usable = ready && !working;
        username.setEnabled(usable);
        password.setEnabled(usable);
        signInButton.setEnabled(usable);
        retryButton.setVisible(!ready && !working);
        retryButton.setEnabled(!working);
    }

    private static String reason(Throwable failure) {
        Throwable cause = failure == null ? new IllegalStateException("unknown error") : failure;
        return cause.getMessage() == null || cause.getMessage().isBlank() ? cause.toString() : cause.getMessage();
    }
}

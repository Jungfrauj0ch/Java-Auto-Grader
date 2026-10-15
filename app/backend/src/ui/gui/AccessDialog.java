package ui.gui;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Frame;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.SwingWorker;
import javax.swing.WindowConstants;

import rbac.AccessSettings;
import rbac.CourseSection;
import rbac.Permission;
import rbac.Role;
import rbac.SectionDirectory;
import rbac.User;
import rbac.UserDirectory;
import ui.LaunchOptions;

/**
 * Administrator-only, read-only view of the sign-in accounts: who has which role, which sections
 * each member of staff covers, and what each role may do. Password hashes are never shown.
 * Accounts are changed in the web dashboard's admin page or by editing {@code users.csv}.
 */
final class AccessDialog extends JDialog {

    private static final long serialVersionUID = 1L;

    private final JLabel source = Ui.caption("Loading accounts...");
    private final Ui.RowsModel usersModel = new Ui.RowsModel(
            List.of("Username", "Name", "Role", "Sections", "Active"),
            List.of(String.class, String.class, String.class, String.class, String.class));
    private final Ui.RowsModel sectionsModel = new Ui.RowsModel(
            List.of("Section", "Course", "Title", "Professors", "Teaching assistants"),
            List.of(String.class, String.class, String.class, String.class, String.class));
    private final Ui.RowsModel rolesModel = new Ui.RowsModel(
            List.of("Role", "Permission", "Meaning"),
            List.of(String.class, String.class, String.class));

    /** Opens the dialog for an administrator; does nothing for anyone else. */
    static void open(Frame owner, LaunchOptions options, GuiAccess access) {
        if (!access.canManageUsers()) {
            return;
        }
        AccessDialog dialog = new AccessDialog(owner);
        dialog.load(options);
        dialog.setVisible(true);
    }

    private AccessDialog(Frame owner) {
        super(owner, "Users and access", ModalityType.APPLICATION_MODAL);
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);

        JPanel content = new JPanel(new BorderLayout(8, 8));
        content.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
        plain(source);
        JPanel north = new JPanel(new BorderLayout());
        north.add(source, BorderLayout.CENTER);
        north.add(Ui.caption("Read-only. Change accounts in the web dashboard (grade serve) or by editing the users file."),
                BorderLayout.SOUTH);
        content.add(north, BorderLayout.NORTH);

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Users", new JScrollPane(table(usersModel)));
        tabs.addTab("Sections", new JScrollPane(table(sectionsModel)));
        tabs.addTab("Roles", new JScrollPane(table(rolesModel)));
        content.add(tabs, BorderLayout.CENTER);

        JButton close = new JButton("Close");
        close.addActionListener(e -> dispose());
        JPanel south = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        south.add(close);
        content.add(south, BorderLayout.SOUTH);
        setContentPane(content);
        getRootPane().setDefaultButton(close);

        rolesModel.setRows(roleRows());
        setMinimumSize(new Dimension(760, 460));
        setSize(900, 560);
        setLocationRelativeTo(owner);
    }

    private record Loaded(Path usersFile, List<User> users, List<CourseSection> sections) {
    }

    private void load(LaunchOptions options) {
        new SwingWorker<Loaded, Void>() {
            @Override
            protected Loaded doInBackground() throws Exception {
                AccessSettings settings = AccessSettings.from(options.loadConfig());
                SectionDirectory sections = SectionDirectory.load(settings.sectionsFile());
                UserDirectory users = UserDirectory.load(settings.usersFile(), sections);
                return new Loaded(settings.usersFile().toAbsolutePath(), users.users(), sections.all());
            }

            @Override
            protected void done() {
                try {
                    Loaded loaded = get();
                    usersModel.setRows(userRows(loaded.users()));
                    sectionsModel.setRows(sectionRows(loaded.sections(), loaded.users()));
                    source.setText(loaded.users().size() + " account(s) from " + loaded.usersFile());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    failed("Loading was interrupted.");
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause() == null ? e : e.getCause();
                    failed(cause.getMessage() == null ? cause.toString() : cause.getMessage());
                }
            }
        }.execute();
    }

    private void failed(String reason) {
        source.setForeground(Ui.BAD);
        source.setText("Cannot read the accounts: " + reason);
    }

    // ------------------------------------------------------------------ rows

    private static List<Object[]> userRows(List<User> users) {
        List<Object[]> rows = new ArrayList<>();
        for (User u : users) {
            rows.add(new Object[] {u.username(), u.displayName(), u.role().label(), coverage(u),
                u.active() ? "yes" : "no"});
        }
        return rows;
    }

    private static String coverage(User u) {
        if (u.role() == Role.STUDENT) {
            return "Own results";
        }
        return u.allSections() ? "All sections" : String.join(", ", new TreeSet<>(u.sections()));
    }

    private static List<Object[]> sectionRows(List<CourseSection> sections, List<User> users) {
        List<Object[]> rows = new ArrayList<>();
        for (CourseSection s : sections) {
            rows.add(new Object[] {s.id(), s.course(), s.title(), staff(users, Role.PROFESSOR, s.id()),
                staff(users, Role.TA, s.id())});
        }
        return rows;
    }

    /** Active staff of one role covering a section; course coordinators are marked "(all)". */
    private static String staff(List<User> users, Role role, String section) {
        return users.stream()
                .filter(u -> u.active() && u.role() == role)
                .filter(u -> u.allSections() || u.sections().stream().anyMatch(id -> id.equalsIgnoreCase(section)))
                .map(u -> u.displayName() + (u.allSections() ? " (all)" : ""))
                .collect(Collectors.joining("; "));
    }

    private static List<Object[]> roleRows() {
        List<Object[]> rows = new ArrayList<>();
        for (Role role : Role.values()) {
            for (Permission p : role.permissions()) {
                rows.add(new Object[] {role.label(), p.name().toLowerCase(Locale.ROOT).replace('_', ' '),
                    p.description()});
            }
        }
        return rows;
    }

    // ---------------------------------------------------------------- helpers

    private static JTable table(Ui.RowsModel model) {
        JTable table = new JTable(model);
        table.setAutoCreateRowSorter(true);
        table.setFillsViewportHeight(true);
        if (table.getDefaultRenderer(Object.class) instanceof JComponent renderer) {
            plain(renderer);
        }
        return table;
    }

    /** Shows text literally: Swing would otherwise render text starting with "<html>" as markup. */
    private static void plain(JComponent component) {
        component.putClientProperty("html.disable", Boolean.TRUE);
    }
}

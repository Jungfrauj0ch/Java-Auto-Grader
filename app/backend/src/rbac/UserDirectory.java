package rbac;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import csv.CsvCodec;

/**
 * Users who can sign in, read from {@code users.csv}:
 * <pre>
 * username,name,role,sections,active,password_hash
 * admin,Course Administrator,admin,*,yes,pbkdf2-sha256$...
 * ta.g1,Ravi (TA),ta,G1,yes,pbkdf2-sha256$...
 * </pre>
 * {@code sections} lists section ids separated by {@code ;}, or {@code *} for every section
 * (administrators always cover every section). Rows whose first cell starts with {@code #} are
 * comments. Validation is strict so a typo cannot silently widen or narrow anyone's access:
 * duplicate usernames, unknown roles, unknown section ids, {@code *} on a TA or student, and a
 * TA with no section are all rejected.
 *
 * <p>Instances are immutable; the {@code with...} methods return an updated copy that can be
 * {@link #write written} back atomically.
 */
public final class UserDirectory {

    private static final List<String> HEADER = List.of("username", "name", "role", "sections", "active", "password_hash");

    /** One user plus their stored password hash (empty when the account has no password yet). */
    private record Entry(User user, String passwordHash) {
    }

    private final Map<String, Entry> entries;
    private final SectionDirectory sections;

    private UserDirectory(Map<String, Entry> entries, SectionDirectory sections) {
        this.entries = Collections.unmodifiableMap(new LinkedHashMap<>(entries));
        this.sections = sections;
    }

    public static UserDirectory empty(SectionDirectory sections) {
        return new UserDirectory(Map.of(), sections);
    }

    public static UserDirectory load(Path file, SectionDirectory sections) throws IOException {
        if (file == null || !Files.isRegularFile(file)) {
            throw new IOException("Users file not found: " + (file == null ? "(not configured)" : file.toAbsolutePath()));
        }
        Map<String, Entry> entries = new LinkedHashMap<>();
        List<List<String>> rows = CsvCodec.read(file);
        for (int i = 0; i < rows.size(); i++) {
            List<String> row = rows.get(i);
            String first = row.isEmpty() ? "" : row.get(0).trim();
            if (first.isEmpty() || first.startsWith("#") || (entries.isEmpty() && first.equalsIgnoreCase("username"))) {
                continue; // blank line, comment, or the header row before any data
            }
            try {
                Entry entry = parse(row, sections);
                if (entries.putIfAbsent(entry.user().key(), entry) != null) {
                    throw new IllegalArgumentException("duplicate username '" + entry.user().username() + "'");
                }
            } catch (IllegalArgumentException e) {
                throw new IOException(file.getFileName() + " line " + (i + 1) + ": " + e.getMessage(), e);
            }
        }
        return new UserDirectory(entries, sections);
    }

    private static Entry parse(List<String> row, SectionDirectory sections) {
        Role role = Role.parse(cell(row, 2));
        String sectionCell = cell(row, 3).trim();
        boolean all = sectionCell.equals("*");
        Set<String> listed = all ? Set.of() : Arrays.stream(sectionCell.split(";"))
                .map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toSet());
        User user = new User(cell(row, 0), cell(row, 1), role, all, listed, parseActive(cell(row, 4)));
        String hash = cell(row, 5).trim();
        validate(user, all, sections);
        if (!hash.isEmpty() && !hash.startsWith("pbkdf2-sha256$")) {
            throw new IllegalArgumentException("password_hash for '" + user.username()
                    + "' is not a pbkdf2-sha256 hash (generate one with auth.PasswordHasher)");
        }
        return new Entry(user, hash);
    }

    /** Checks the scope rules for a user. Shared by loading and by admin edits. */
    static void validate(User user, boolean requestedAll, SectionDirectory sections) {
        if (requestedAll && (user.role() == Role.TA || user.role() == Role.STUDENT)) {
            throw new IllegalArgumentException(user.role().label() + " '" + user.username()
                    + "' cannot cover every section (*); list their sections instead");
        }
        if (user.role() == Role.TA && user.sections().isEmpty()) {
            throw new IllegalArgumentException("teaching assistant '" + user.username() + "' needs at least one section");
        }
        if (user.role() == Role.PROFESSOR && !user.allSections() && user.sections().isEmpty()) {
            throw new IllegalArgumentException("professor '" + user.username()
                    + "' needs at least one section, or * for every section");
        }
        for (String section : user.sections()) {
            if (!sections.contains(section)) {
                throw new IllegalArgumentException("unknown section '" + section + "' for '" + user.username()
                        + "' (add it to sections.csv first)");
            }
        }
    }

    public List<User> users() {
        return entries.values().stream().map(Entry::user).toList();
    }

    public Optional<User> find(String username) {
        if (username == null) {
            return Optional.empty();
        }
        Entry entry = entries.get(username.trim().toLowerCase(Locale.ROOT));
        return entry == null ? Optional.empty() : Optional.of(entry.user());
    }

    /** The stored hash, empty when the user is unknown or has no password set. */
    public Optional<String> passwordHash(String username) {
        if (username == null) {
            return Optional.empty();
        }
        Entry entry = entries.get(username.trim().toLowerCase(Locale.ROOT));
        return entry == null || entry.passwordHash().isEmpty() ? Optional.empty() : Optional.of(entry.passwordHash());
    }

    public SectionDirectory sections() {
        return sections;
    }

    /**
     * Adds a user or replaces an existing one (matched ignoring case).
     *
     * @param passwordHash new hash, or null to keep the existing one (a new user then has no password)
     */
    public UserDirectory withUser(User user, String passwordHash) {
        validate(user, user.allSections() && user.role() != Role.ADMIN, sections);
        Map<String, Entry> copy = new LinkedHashMap<>(entries);
        Entry old = copy.get(user.key());
        String hash = passwordHash != null ? passwordHash : old == null ? "" : old.passwordHash();
        copy.put(user.key(), new Entry(user, hash));
        return new UserDirectory(copy, sections);
    }

    public UserDirectory withoutUser(String username) {
        Map<String, Entry> copy = new LinkedHashMap<>(entries);
        copy.remove(username == null ? "" : username.trim().toLowerCase(Locale.ROOT));
        return new UserDirectory(copy, sections);
    }

    /** Active administrators; the directory must never be left without one. */
    public long activeAdmins() {
        return users().stream().filter(u -> u.active() && u.role() == Role.ADMIN).count();
    }

    /** Writes the directory to {@code file} through a temporary file and an atomic move. */
    public void write(Path file) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add("# Sign-in accounts for the web dashboard and GUI. Passwords are PBKDF2 hashes;");
        lines.add("# create one with: java -cp app/backend/classes auth.PasswordHasher");
        lines.add(CsvCodec.row(HEADER));
        for (Entry entry : entries.values()) {
            User u = entry.user();
            String sectionCell = u.allSections() ? "*" : String.join(";", new TreeSet<>(u.sections()));
            lines.add(CsvCodec.row(List.of(u.username(), u.displayName(), u.role().name().toLowerCase(Locale.ROOT),
                    sectionCell, u.active() ? "yes" : "no", entry.passwordHash())));
        }
        Path dir = file.toAbsolutePath().getParent();
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir, ".users-", ".tmp");
        try {
            Files.writeString(tmp, String.join("\r\n", lines) + "\r\n", StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static boolean parseActive(String text) {
        String value = text.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty() || value.equals("yes") || value.equals("true") || value.equals("y")) {
            return true;
        }
        if (value.equals("no") || value.equals("false") || value.equals("n")) {
            return false;
        }
        throw new IllegalArgumentException("active must be yes or no, not '" + text + "'");
    }

    private static String cell(List<String> row, int index) {
        return index < row.size() ? row.get(index) : "";
    }
}

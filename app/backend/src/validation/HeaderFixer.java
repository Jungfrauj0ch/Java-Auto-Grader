package validation;

import java.util.*;
import filesystem.FileTree;
import model.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.regex.*;

/** Reads student identity fields and labels missing headers in arranged source copies. */
public class HeaderFixer {

    /** Username given to a submission whose headers have no name or email to identify the student. */
    static final String UNKNOWN_USERNAME = "unknown";

    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+");
    private static final Pattern NAME_PART = Pattern.compile("[a-z]+");
    // "Email: amy.tan.2025@smu.edu.sg" or "Email ID: amy.tan.2025"; the capture stops before any '@'
    private static final Pattern EMAIL_LINE = Pattern.compile("email(?:[ \\t]*id)?[ \\t]*:[ \\t]*([\\w.+-]+)");

    private final Map<String, List<String>> expectedFiles;
    private final String emailDomain;
    private final int scanLines;

    public HeaderFixer(Map<String, List<String>> expectedFiles, String emailDomain, int scanLines) {
        this.expectedFiles = ExpectedFilesSnapshot.copyOf(expectedFiles);
        this.emailDomain = emailDomain;
        this.scanLines = Math.max(0, scanLines);
    }

    public void fix(Path arrangedDir, Submission submission) throws IOException {

        for (Map.Entry<String, List<String>> entry : expectedFiles.entrySet()) {
            for (String fileName : entry.getValue()) {
                Path file = arrangedDir.resolve(entry.getKey()).resolve(fileName);
                if (Files.isRegularFile(file)) {
                    checkFile(file, entry.getKey() + "/" + fileName, submission);
                }
            }
        }
    }

    /**
     * The part before '@' of the first email written in a Java file header under {@code dir},
     * checking the expected question files before any other Java file.
     */
    public Optional<String> findEmailUsername(Path dir) throws IOException {
        Set<String> expectedNames = new HashSet<>();
        for (List<String> files : expectedFiles.values()) {
            expectedNames.addAll(files);
        }
        List<Path> expectedJava = new ArrayList<>();
        List<Path> otherJava = new ArrayList<>();
        for (Path path : FileTree.walk(dir)) {
            String name = path.getFileName().toString();
            if (Files.isRegularFile(path) && name.endsWith(".java")) {
                (expectedNames.contains(name) ? expectedJava : otherJava).add(path);
            }
        }
        expectedJava.addAll(otherJava);
        for (Path file : expectedJava) {
            String head = firstLines(Files.readString(file, StandardCharsets.ISO_8859_1)).toLowerCase(Locale.ROOT);
            Matcher email = EMAIL.matcher(head);
            if (email.find()) {
                return Optional.of(email.group().substring(0, email.group().indexOf('@')));
            }
            Matcher emailLine = EMAIL_LINE.matcher(head);
            if (emailLine.find()) {
                return Optional.of(emailLine.group(1));
            }
        }
        return Optional.empty();
    }

    private void checkFile(Path file, String label, Submission submission) throws IOException {
        byte[] original = Files.readAllBytes(file);
        String originalHeader = firstLines(new String(original, StandardCharsets.UTF_8));
        readStudentDetails(originalHeader, submission);
        String head = originalHeader.toLowerCase(Locale.ROOT);
        String username = submission.getUsername().toLowerCase(Locale.ROOT);

        if (head.contains(username) || containsAllNameParts(head, username)) {
            return;
        }
        Matcher email = EMAIL.matcher(head);
        if (email.find()) {
            submission.addAnomaly(AnomalyType.HEADER_MISMATCH, label + " has '" + email.group() + "'", false);
            return;
        }
        byte[] header = buildHeader(submission.getUsername()).getBytes(StandardCharsets.ISO_8859_1);
        byte[] updated = Arrays.copyOf(header, header.length + original.length);
        System.arraycopy(original, 0, updated, header.length, original.length);
        Files.write(file, updated);
        submission.addAnomaly(AnomalyType.MISSING_HEADER, label, true);
    }

    /* Reads actual comment fields before a missing header is filled in. */
    private static void readStudentDetails(String header, Submission submission) {
        if (header.contains("[Header auto-inserted by Auto Grading System:")) {
            return;
        }
        boolean blockComment = false;
        for (String line : header.split("\\R")) {
            String text = line.trim();
            if (text.startsWith("/*")) {
                blockComment = true;
                text = text.substring(2).trim();
            } else if (text.startsWith("//")) {
                text = text.substring(2).trim();
            } else if (!blockComment) {
                continue;
            }
            int end = text.indexOf("*/");
            if (end >= 0) {
                blockComment = false;
                text = text.substring(0, end).trim();
            }
            if (text.startsWith("*")) {
                text = text.substring(1).trim();
            }
            int colon = text.indexOf(':');
            if (colon < 0) {
                continue;
            }
            String label = text.substring(0, colon).trim();
            String value = text.substring(colon + 1).trim();
            if (label.equalsIgnoreCase("Name") && submission.getStudentName().isBlank()) {
                submission.setStudentName(value);
            }
            if ((label.equalsIgnoreCase("Email") || label.equalsIgnoreCase("Email ID"))
                    && submission.getStudentEmail().isBlank()) {
                submission.setStudentEmail(value);
            }
        }
    }

    private String firstLines(String content) {
        String[] lines = content.split("\\r\\n|\\r|\\n", -1);
        int count = lines.length;
        if (lines[count - 1].isEmpty()) {
            count--;
        }
        StringJoiner head = new StringJoiner("\n");
        for (int i = 0; i < Math.min(scanLines, count); i++) {
            head.add(lines[i]);
        }
        return head.toString();
    }

    private static boolean containsAllNameParts(String head, String username) {
        Matcher parts = NAME_PART.matcher(username);
        boolean foundAny = false;
        while (parts.find()) {
            if (!head.contains(parts.group())) {
                return false;
            }
            foundAny = true;
        }
        return foundAny;
    }

    private String buildHeader(String username) {
        return "/*\n"
                + " * Name: " + username + "\n"
                + " * Email: " + (username.equals(UNKNOWN_USERNAME) ? username : username + "@" + emailDomain) + "\n"
                + " * [Header auto-inserted by Auto Grading System: original file had none]\n"
                + " */\n";
    }
}

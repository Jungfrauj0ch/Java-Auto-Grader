package validation;

import java.util.*;
import model.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.regex.*;

public class HeaderFixer {

    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+");
    private static final Pattern NAME_PART = Pattern.compile("[a-z]+");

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

    private void checkFile(Path file, String label, Submission submission) throws IOException {
        byte[] original = Files.readAllBytes(file);
        String head = firstLines(new String(original, StandardCharsets.ISO_8859_1)).toLowerCase(Locale.ROOT);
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

    private String firstLines(String content) {
        if (scanLines < 0) {
            throw new IllegalArgumentException("scanLines must not be negative");
        }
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
                + " * Email: " + username + "@" + emailDomain + "\n"
                + " * [Header auto-inserted by Auto Grading System: original file had none]\n"
                + " */\n";
    }
}

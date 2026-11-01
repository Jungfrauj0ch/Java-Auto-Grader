package ai;

import marking.GradingRun;
import marking.StudentResult;
import report.diagnostics.RunDiagnostics;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Reads complete Java files from one student's retained grading workspace. */
final class AiSource {
    private static final String ARRANGED_LOG = "Arranged submissions: ";
    private static final int MAX_ENTRIES = 256;
    private static final int MAX_FILE_BYTES = 64 * 1024;
    private static final Pattern BLOCK_COMMENTS = Pattern.compile("(?s)/\\*.*?\\*/");
    private static final Pattern IDENTITY_HEADER = Pattern.compile(
            "(?im)^[\\s/*]*(?:(?:name|student[ _-]*(?:name|id|number)|email(?:[ _-]*id)?|"
                    + "matric(?:ulation)?(?:[ _-]*(?:number|no|id))?)\\s*[:=]|@author\\b|author\\s*:)");
    private static final Pattern PROVIDED_CODE_MARKER = Pattern.compile(
            "(?i)\\s*//\\s*do\\s+not\\s+modify\\s+the\\s+following\\s+codes?\\s*[.:]?\\s*");

    record Source(String file, int startLine, int endLine, String code) {
        /** A source comment suggests a boundary; it does not verify who wrote the code. */
        int contextOnlyStartLine() {
            int markerLine = 0;
            int lineNumber = startLine;
            for (String line : code.split("\n", -1)) {
                if (PROVIDED_CODE_MARKER.matcher(line).matches()) {
                    // Multiple boundaries are ambiguous, so do not guess a review range.
                    if (markerLine != 0) { return 0; }
                    markerLine = lineNumber;
                }
                lineNumber++;
            }
            return markerLine;
        }
    }
    record Snapshot(List<Source> files, String note) {
        Snapshot { files = List.copyOf(files); }
        static Snapshot empty() { return new Snapshot(List.of(), "Student source is unavailable; feedback is limited to recorded grading evidence."); }
    }

    private AiSource() { }

    static Snapshot read(GradingRun run, RunDiagnostics diagnostics, String username,
                         Path arrangedRoot, Path savedRun, String testerSuffix) throws IOException {
        return read(run, diagnostics, username, arrangedRoot, savedRun, testerSuffix, "");
    }

    static Snapshot read(GradingRun run, RunDiagnostics diagnostics, String username,
                         Path arrangedRoot, Path savedRun, String testerSuffix, String selectedQuestion) throws IOException {
        StudentResult student = run.student(username == null ? "" : username.trim()).orElse(null);
        if (student == null || !simpleName(student.username())) { return Snapshot.empty(); }
        try {
            Set<Path> roots = new LinkedHashSet<>();
            for (var entry : diagnostics.entries()) {
                if (entry.code().equals("RUN_LOG") && entry.student().isBlank()
                        && entry.detail().startsWith(ARRANGED_LOG)) {
                    roots.add(Path.of(entry.detail().substring(ARRANGED_LOG.length())).toAbsolutePath().normalize());
                }
            }
            if (roots.size() != 1) { return Snapshot.empty(); }
            Path root = roots.iterator().next();
            Path configured = arrangedRoot.toAbsolutePath().normalize();
            Path uiRoot = savedRun.toAbsolutePath().normalize().getParent().getParent().resolve("arranged");
            // A run owns a direct child of its configured arranged directory. Never search for a newer run.
            if ((!configured.equals(root.getParent()) && !uiRoot.equals(root.getParent()))
                    || !root.getFileName().toString().startsWith("run-")) { return Snapshot.empty(); }
            Path folder = root.resolve(student.username());
            if (Files.notExists(folder, LinkOption.NOFOLLOW_LINKS)) { return Snapshot.empty(); }
            AiReportStore.regularDirectory(folder); // rejects links in this path and every parent
            List<Path> files = new ArrayList<>();
            int entries = 0;
            Set<String> testers = new LinkedHashSet<>();
            student.parts().forEach(part -> testers.add((part.testerName() + ".java").toLowerCase(Locale.ROOT)));
            for (var question : student.questions()) {
                // Choose the question before reading files: unrelated code must not affect this review.
                if (!selectedQuestion.isBlank() && !question.question().equals(selectedQuestion)) { continue; }
                if (!simpleName(question.question())) { continue; }
                Path questionFolder = folder.resolve(question.question());
                if (Files.notExists(questionFolder, LinkOption.NOFOLLOW_LINKS)) { continue; }
                AiReportStore.regularDirectory(questionFolder);
                // Execution also reads direct files in each question folder; nested unrelated files are excluded.
                try (var children = Files.newDirectoryStream(questionFolder)) {
                    for (Path file : children) {
                        if (++entries > MAX_ENTRIES) {
                            throw new IOException("Student source has more than 256 directory entries. Full code review could not be prepared; no code was sent.");
                        }
                        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
                        if (name.endsWith(".java") && !testers.contains(name)
                                && (testerSuffix.isBlank() || !name.endsWith(testerSuffix.toLowerCase(Locale.ROOT)))) {
                            var attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                            if (attributes.isRegularFile() && !attributes.isSymbolicLink() && !attributes.isOther()) {
                                files.add(file);
                            }
                        }
                    }
                }
            }
            files.sort(Comparator.naturalOrder());
            List<Source> sources = new ArrayList<>();
            // A read failure stops the preview rather than silently producing a partial code review.
            for (Path file : files) {
                Source source = readSource(folder, file);
                if (!source.code().isBlank()) { sources.add(source); }
            }
            String note = sources.isEmpty() ? "No student Java code was available; feedback is limited to recorded grading evidence."
                    : "Complete available Java files from "
                    + (selectedQuestion.isBlank() ? "the student's recorded question folders" : selectedQuestion + " only")
                    + " are included after identity redaction. "
                    + "Code is read from retained arranged files at preview time and may have changed since grading. "
                    + "Supplied starter/test code is included as context, not evidence of the student's own design.";
            return new Snapshot(sources, note);
        } catch (IllegalArgumentException unavailable) {
            return Snapshot.empty();
        } catch (SecurityException denied) {
            throw new IOException("Student source could not be read completely. Check access to the retained grading files.");
        }
    }

    private static Source readSource(Path studentFolder, Path file) throws IOException {
        AiReportStore.regularDirectory(file.getParent());
        byte[] bytes;
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            bytes = input.readNBytes(MAX_FILE_BYTES + 1);
        }
        if (bytes.length > MAX_FILE_BYTES) {
            throw new IOException("A student Java file exceeds the 64 KiB source-review limit. No code was sent.");
        }
        String code;
        try { code = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString(); }
        catch (CharacterCodingException olderEncoding) { code = new String(bytes, StandardCharsets.ISO_8859_1); }
        code = redactHeaders(code.replace("\r\n", "\n").replace('\r', '\n'));
        int startLine = 1;
        while (code.startsWith("\n") || code.startsWith("/* [identity header removed] */")) {
            int newline = code.indexOf('\n');
            if (newline < 0) { code = ""; break; }
            code = code.substring(newline + 1);
            startLine++;
        }
        int lines = Math.max(1, (int) code.lines().count());
        return new Source(studentFolder.relativize(file).toString().replace('\\', '/'), startLine,
                startLine + lines - 1, code);
    }

    /** Remove complete identifying comment blocks, including continuation lines, without moving source lines. */
    private static String redactHeaders(String code) {
        var comments = BLOCK_COMMENTS.matcher(code);
        StringBuilder cleaned = new StringBuilder();
        while (comments.find()) {
            String comment = comments.group();
            if (!IDENTITY_HEADER.matcher(comment).find()) { continue; }
            int newlines = (int) comment.chars().filter(character -> character == '\n').count();
            comments.appendReplacement(cleaned, java.util.regex.Matcher.quoteReplacement(
                    "/* [identity header removed] */" + "\n".repeat(newlines)));
        }
        comments.appendTail(cleaned);
        // Scan consecutive // lines with a loop: a large file must not overflow the regex stack.
        String[] lines = cleaned.toString().split("\n", -1);
        for (int start = 0; start < lines.length;) {
            if (!lines[start].stripLeading().startsWith("//")) { start++; continue; }
            int end = start;
            boolean identifying = false;
            while (end < lines.length && lines[end].stripLeading().startsWith("//")) {
                identifying |= IDENTITY_HEADER.matcher(lines[end]).find();
                end++;
            }
            if (identifying) {
                lines[start] = "/* [identity header removed] */";
                java.util.Arrays.fill(lines, start + 1, end, "");
            }
            start = end;
        }
        return String.join("\n", lines);
    }

    private static boolean simpleName(String value) {
        return value != null && !value.isBlank() && !value.equals(".") && !value.equals("..")
                && !value.contains("/") && !value.contains("\\") && !value.contains(":");
    }
}

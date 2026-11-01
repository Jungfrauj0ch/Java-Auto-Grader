package ai;

import filesystem.FileTree;
import marking.GradeStatus;
import marking.GradingRun;
import marking.PartResult;
import marking.QuestionResult;
import marking.StudentResult;
import report.diagnostics.DiagnosticEntry;
import report.diagnostics.RunDiagnostics;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** Local source fixtures only: no API calls or actual student uploads. */
public final class AiSourceTest {
    private static int checks;
    private static final String USER = "2023-2024-private.student.2025";

    public static void main(String[] args) throws Exception {
        selectedStudentAndHeaders();
        declaredCodeBoundaries();
        sourceAvailabilityAndChanges();
        sourceBounds();
        longCommentGroups();
        aggregateInputLimit();
        linksAreExcluded();
        System.out.println("AiSourceTest: " + checks + " checks passed.");
    }

    private static void selectedStudentAndHeaders() throws Exception {
        try (Fixture fixture = new Fixture()) {
            String source = "/*\n * Name: PRIVATE NAME\n * Continued identity\n * Email ID: private.student.2025\n */\n"
                    + "public class Q1a {\n // keep this useful explanation\n String owner = \"" + USER + "\";\n}\n";
            fixture.write("Q1/Q1a.java", source);
            fixture.write("Q2/Q2b.java", "// Email: private@example.edu\n// Continued private identity\nclass Q2b { int value = 1; }\n"
                    + "//Do not modify the following codes\n PROVIDED_MAIN_EXAMPLES\n");
            fixture.write("Q2/Helper.java", "class Helper {}\n");
            fixture.write("Q2/Q2bTester.java", "OFFICIAL_TESTER_PRIVATE");
            fixture.write("Q2/ExtraTester.java", "OTHER_TESTER_PRIVATE");
            fixture.write("Q2/Nested/Private.java", "UNRELATED_NESTED_SOURCE");
            fixture.write("Q9/Unrecorded.java", "UNRECORDED_QUESTION_PRIVATE");
            Path other = fixture.arranged.resolve("other.student/Q1");
            Files.createDirectories(other);
            Files.writeString(other.resolve("Q1a.java"), "OTHER_STUDENT_PRIVATE");
            AiSource.Snapshot snapshot = fixture.read();
            check(snapshot.files().size() == 3, "only selected student question source is collected");
            check(snapshot.files().stream().map(AiSource.Source::file).toList()
                            .equals(List.of("Q1/Q1a.java", "Q2/Helper.java", "Q2/Q2b.java")),
                    "complete files use stable filename order instead of selecting preferred excerpts");
            String code = snapshot.files().toString();
            for (String excluded : List.of("PRIVATE NAME", "Continued identity", "private@example.edu",
                    "Continued private identity", "OFFICIAL_TESTER_PRIVATE", "OTHER_TESTER_PRIVATE",
                    "OTHER_STUDENT_PRIVATE", "UNRELATED_NESTED_SOURCE", "UNRECORDED_QUESTION_PRIVATE")) {
                check(!code.contains(excluded), "source selection or redaction excludes " + excluded);
            }
            check(code.contains("keep this useful explanation"), "ordinary comments remain available for code review");
            AiSource.Source q1 = snapshot.files().stream().filter(file -> file.file().equals("Q1/Q1a.java")).findFirst().orElseThrow();
            long classLine = q1.startLine() + q1.code().substring(0, q1.code().indexOf("public class Q1a"))
                    .chars().filter(character -> character == '\n').count();
            check(classLine == 6 && q1.endLine() == source.lines().count(),
                    "header redaction preserves source line positions");
            check(code.contains("PROVIDED_MAIN_EXAMPLES"), "a supplied-code marker does not hide the remainder of a complete file");
            check(AiSource.read(fixture.run, fixture.diagnostics, " " + USER.toUpperCase() + " ",
                    fixture.base.resolve("arranged"), fixture.saved, "Tester.java").equals(snapshot),
                    "the saved canonical username resolves the source consistently");
            AiRequest request = fixture.preview(snapshot, 18000, "");
            check(!request.payload().contains(USER) && !request.payload().contains("private@example.edu"),
                    "final source preview redacts known usernames and emails");
            check(request.payload().contains("source_file") && request.payload().contains("preview time"),
                    "preview includes code with its provenance limitation");
            AiRequest classReview = AiEvidence.build(fixture.run, fixture.diagnostics, AiTask.CLASS_REVIEW,
                    "", "", 18000, false, snapshot);
            check(!classReview.payload().contains("source_file") && !classReview.payload().contains("source_review"),
                    "class review never receives student code");
        }
    }

    private static void declaredCodeBoundaries() throws Exception {
        try (Fixture fixture = new Fixture()) {
            String source = "/*\n * Name: PRIVATE NAME\n */\n"
                    + "class Q1a {\n int answer() { return 2; }\n"
                    + " // Do not modify the following codes\n"
                    + " public static void main(String[] args) {\n"
                    + "  Object inputs = new Object();\n  inputs = new Object();\n }\n}\n";
            fixture.write("Q1/Q1a.java", source);
            AiSource.Source file = fixture.read().files().get(0);
            check(file.startLine() == 4 && file.contextOnlyStartLine() == 6 && file.endLine() == 11,
                    "the declared starter-code boundary uses original lines after identity-header removal");
            AiRequest preview = fixture.preview(fixture.read(), 18000, "");
            Map<String, Object> record = sourceRecord(preview);
            check(record.get("code").equals(file.code()) && file.code().contains("inputs = new Object();"),
                    "supplied main code remains complete in the preview instead of being removed");
            check(number(record, "review_start_line") == 4 && number(record, "review_end_line") == 5
                            && number(record, "context_only_start_line") == 6 && number(record, "context_only_end_line") == 11,
                    "evidence separates the review area from the declared context-only area");
            check(record.get("authorship_note") instanceof String note && !note.isBlank(),
                    "source evidence explains the limitation of marker-based authorship");
            String observations = AiFacts.describe(record);
            check(observations.contains("4-5") && observations.contains("6-11"),
                    "Java observations show both declared ranges beside AI advice");

            fixture.write("Q1/Q1a.java", source.replace("Do not modify the following codes", "Supplied examples"));
            AiRequest unmarked = fixture.preview(fixture.read(), 18000, "");
            Map<String, Object> unknown = sourceRecord(unmarked);
            check(!unknown.containsKey("review_end_line") && !unknown.containsKey("context_only_start_line")
                            && unknown.get("authorship_note") instanceof String note && !note.isBlank(),
                    "an unmarked file has an authorship caveat rather than an invented review boundary");
            check(!preview.inputHash().equals(unmarked.inputHash()),
                    "changing the source boundary requires a new matching preview");

            fixture.write("Q1/Q1a.java", "// Do not modify the following code\nclass SuppliedExample {}\n");
            AiRequest contextOnly = fixture.preview(fixture.read(), 18000, "");
            check(AiFacts.sourceEvidenceIds(contextOnly).isEmpty(),
                    "a file declared entirely context-only cannot justify a numeric code rating");
            check(!AiFacts.describe(sourceRecord(contextOnly)).contains("1-0"),
                    "an empty review area does not display a reversed line range");
        }
        for (String marker : List.of("//Do not modify the following codes", "  // DO NOT MODIFY THE FOLLOWING CODE:",
                "\t// Do not modify the following codes.  ")) {
            var file = new AiSource.Source("Q1/Q1a.java", 8, 11, "class Q1a {\n" + marker + "\n void example() {}\n}\n");
            check(file.contextOnlyStartLine() == 9, "the supplied-code marker accepts ordinary spacing and punctuation");
        }
        for (String code : List.of("class Q1a {}\n",
                "String text = \"// Do not modify the following codes\";\n",
                "int value = 1; // Do not modify the following codes\n",
                "// Do not modify the following codes unless needed\n",
                "// Do not modify the following codes\n// Do not modify the following code\n")) {
            check(new AiSource.Source("Q1/Q1a.java", 1, 2, code).contextOnlyStartLine() == 0,
                    "missing, non-standalone or ambiguous markers do not assign authorship ranges");
        }
    }

    private static Map<String, Object> sourceRecord(AiRequest request) {
        return Json.array(Json.object(Json.read(request.evidenceJson())).get("records")).stream()
                .map(Json::object).filter(record -> "source_file".equals(record.get("kind"))).findFirst().orElseThrow();
    }

    private static int number(Map<String, Object> record, String key) {
        return ((Number) record.get(key)).intValue();
    }

    private static void sourceAvailabilityAndChanges() throws Exception {
        try (Fixture fixture = new Fixture()) {
            check(fixture.read().files().isEmpty(), "missing code is unavailable without inventing a source rating");
            fixture.write("Q1/Q1a.java", "class Q1a { int answer = 1; }\n");
            AiRequest before = fixture.preview(fixture.read(), 18000, "");
            fixture.write("Q1/Q1a.java", "class Q1a { int answer = 2; }\n");
            AiRequest after = fixture.preview(fixture.read(), 18000, "");
            check(!before.inputHash().equals(after.inputHash()), "source changes invalidate the preview hash");
            check(AiSource.read(fixture.run, fixture.diagnostics, "private.student.2025", fixture.base.resolve("arranged"),
                    fixture.saved, "Tester.java").files().isEmpty(), "historical usernames are matched exactly, not guessed");
            RunDiagnostics missing = RunDiagnostics.unavailable(fixture.run.runId(), fixture.run.source());
            check(AiSource.read(fixture.run, missing, USER, fixture.base.resolve("arranged"), fixture.saved,
                    "Tester.java").files().isEmpty(), "legacy diagnostics do not cause a search of unrelated workspaces");
            RunDiagnostics ambiguous = fixture.diagnostics(List.of(fixture.arranged, fixture.base.resolve("arranged/run-other")));
            check(AiSource.read(fixture.run, ambiguous, USER, fixture.base.resolve("arranged"), fixture.saved,
                    "Tester.java").files().isEmpty(), "multiple workspace pointers are rejected");
            RunDiagnostics outside = fixture.diagnostics(List.of(fixture.base.resolve("untrusted/run-other")));
            check(AiSource.read(fixture.run, outside, USER, fixture.base.resolve("arranged"), fixture.saved,
                    "Tester.java").files().isEmpty(), "workspace pointers outside known arranged roots are rejected");
            Files.delete(fixture.student.resolve("Q1/Q1a.java"));
            fixture.write("Q1/Q1a.java", "/* Name: ONLY_PRIVATE_HEADER */\n");
            AiRequest headerOnly = fixture.preview(fixture.read(), 18000, "");
            check(AiFacts.sourceEvidenceIds(headerOnly).isEmpty(), "an identity header alone cannot support a code rating");
        }
    }

    private static void sourceBounds() throws Exception {
        try (Fixture fixture = new Fixture()) {
            for (int i = 0; i < 12; i++) {
                fixture.write("Q2/Helper" + i + ".java", "class Helper" + i + " { int value = " + i + "; }\n");
            }
            String longFile = "class Helper0 {\n" + " // full file coverage\n".repeat(250)
                    + " // Do not modify the following codes\n int finalValue = 7123; // FULL_CODE_TAIL\n}\n";
            fixture.write("Q2/Helper0.java", longFile);
            AiSource.Snapshot source = fixture.read();
            check(source.files().size() == 12, "more than eight complete source files are retained");
            check(source.files().stream().filter(file -> file.file().equals("Q2/Helper0.java"))
                            .findFirst().orElseThrow().code().equals(longFile),
                    "code beyond four thousand characters and after a provided-code marker is not shortened");
            AiRequest request = fixture.preview(source, 48000, "");
            Map<String, Object> evidence = Json.object(Json.read(request.evidenceJson()));
            Map<String, Object> coverage = Json.object(evidence.get("source_review"));
            List<Map<String, Object>> files = Json.array(evidence.get("records")).stream().map(Json::object)
                    .filter(row -> "source_file".equals(row.get("kind"))).toList();
            check(files.size() == 12 && request.payload().contains("FULL_CODE_TAIL"),
                    "the serialized preview includes every complete file and its tail");
            check(files.stream().filter(file -> file.get("file").equals("Q2/Helper0.java"))
                            .findFirst().orElseThrow().get("code").equals(longFile),
                    "evidence assembly does not apply a second code truncation limit");
            check(request.payload().length() <= 48000 && coverage.get("status").equals("complete")
                            && ((Number) coverage.get("included_files")).intValue() == 12
                            && ((Number) coverage.get("omitted_files")).intValue() == 0,
                    "successful full-source coverage declares all files without omissions");
            rejects(() -> fixture.preview(source, 4000, ""), "a small input cap rejects full code instead of shortening it");
            fixture.write("Q2/Helper0.java", longFile.replace("FULL_CODE_TAIL", "CHANGED_CODE_TAIL"));
            check(!fixture.preview(fixture.read(), 48000, "").inputHash().equals(request.inputHash()),
                    "a change beyond the former excerpt limit invalidates the input hash");
            fixture.write("Q2/Helper0.java", "x".repeat(64 * 1024 + 1));
            rejects(fixture::read, "an oversized file blocks the review instead of returning a partial source set");
            fixture.write("Q2/Helper0.java", "class Helper0 {}\n");
            for (int i = 12; i < 260; i++) { fixture.write("Q2/Helper" + i + ".java", "class Helper {}\n"); }
            rejects(fixture::read, "the directory scan limit blocks partial source review");
        }
    }

    private static void longCommentGroups() throws Exception {
        try (Fixture fixture = new Fixture()) {
            String comments = "    // Useful explanation\n".repeat(2000);
            String complete = "class Q1a {\n" + comments + "    int answer = 7;\n}\n";
            fixture.write("Q1/Q1a.java", complete);
            AiSource.Source ordinary = fixture.read().files().get(0);
            check(ordinary.code().equals(complete), "thousands of ordinary line comments remain intact without regex stack overflow");

            String identifying = "class Q1a {\n" + comments
                    + "    // Name: PRIVATE_LATE_HEADER\n    // Private continuation\n    int answer = 7;\n}\n";
            fixture.write("Q1/Q1a.java", identifying);
            AiSource.Source redacted = fixture.read().files().get(0);
            check(!redacted.code().contains("PRIVATE_LATE_HEADER") && !redacted.code().contains("Private continuation")
                            && !redacted.code().contains("Useful explanation") && redacted.code().contains("int answer = 7"),
                    "a late identity field redacts its complete consecutive comment group while preserving code");
            long originalLine = 1 + identifying.substring(0, identifying.indexOf("int answer")).chars()
                    .filter(character -> character == '\n').count();
            long retainedLine = redacted.startLine() + redacted.code().substring(0, redacted.code().indexOf("int answer"))
                    .chars().filter(character -> character == '\n').count();
            check(originalLine == retainedLine && redacted.endLine() == identifying.lines().count(),
                    "redacting a large comment group preserves original source line positions");
        }
    }

    private static void aggregateInputLimit() throws Exception {
        try (Fixture fixture = new Fixture()) {
            for (int i = 0; i < 20; i++) {
                fixture.write("Q2/Helper" + i + ".java", "class Helper" + i + " {\n /* " + "x".repeat(55000)
                        + " */\n int value = " + i + ";\n}\n");
            }
            AiSource.Snapshot source = fixture.read();
            check(source.files().size() == 20 && source.files().stream().mapToInt(file -> file.code().length()).sum() > 1_000_000,
                    "aggregate fixture exceeds one million characters while individual files stay within the read limit");
            try {
                fixture.preview(source, 48000, "");
                throw new AssertionError("Oversized full-code preview was accepted");
            } catch (IllegalArgumentException expected) {
                check(expected.getMessage().contains("Full student code") && expected.getMessage().contains("No code was sent"),
                        "large aggregate code gets a clear input-size error before JSON parsing or provider use");
            }
        }
    }

    private static void linksAreExcluded() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.write("Q1/Q1a.java", "class Q1a {}\n");
            Path external = fixture.base.resolve("private.java");
            Files.writeString(external, "PRIVATE_OUTSIDE_SOURCE");
            try { Files.createSymbolicLink(fixture.student.resolve("Q1/Linked.java"), external); }
            catch (UnsupportedOperationException | java.io.IOException | SecurityException unavailable) {
                System.out.println("AiSourceTest: native symlink creation unavailable; link check skipped.");
                return;
            }
            check(fixture.read().files().size() == 1, "symbolic-link files are excluded from source review");
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) { throw new AssertionError(message); }
        checks++;
    }

    private static void rejects(Checked action, String message) throws Exception {
        try { action.run(); }
        catch (IllegalArgumentException | IOException expected) { checks++; return; }
        throw new AssertionError(message);
    }

    @FunctionalInterface private interface Checked { void run() throws Exception; }

    private static final class Fixture implements AutoCloseable {
        final Path base = Files.createTempDirectory("ai-source-test-");
        final Path arranged = base.resolve("arranged/run-selected");
        final Path student = arranged.resolve(USER);
        final Path saved = base.resolve("results/saved-run");
        final GradingRun run;
        final RunDiagnostics diagnostics;

        Fixture() throws Exception {
            Files.createDirectories(student);
            PartResult passed = new PartResult("Q1a", "Q1", "Q1aTester", 2, 2, GradeStatus.FULL_MARKS, List.of(), List.of(), "");
            PartResult failed = new PartResult("Q2b", "Q2", "Q2bTester", 2, 0, GradeStatus.ZERO, List.of(), List.of(), "");
            StudentResult result = new StudentResult(USER, "Unassigned", List.of(new QuestionResult("Q1", 1, List.of(passed)),
                    new QuestionResult("Q2", 1, List.of(failed))), 0, List.of(), List.of());
            run = new GradingRun("saved-run", LocalDateTime.of(2026, 10, 31, 12, 0), "local uploads", List.of(result));
            diagnostics = diagnostics(List.of(arranged));
        }
        RunDiagnostics diagnostics(List<Path> roots) {
            var entries = roots.stream().map(path -> DiagnosticEntry.message("PREPARING", "RUN_LOG",
                    DiagnosticEntry.Severity.INFO, "Arranged submissions: " + path)).toList();
            return new RunDiagnostics("attempt", "saved-run", RunDiagnostics.Outcome.COMPLETED, RunDiagnostics.Coverage.COMPLETE,
                    Instant.EPOCH, Instant.EPOCH.plusSeconds(1), "local uploads", entries);
        }
        void write(String name, String content) throws Exception {
            Path file = student.resolve(name);
            Files.createDirectories(file.getParent());
            Files.writeString(file, content);
        }
        AiSource.Snapshot read() throws IOException {
            return AiSource.read(run, diagnostics, USER, base.resolve("arranged"), saved, "Tester.java");
        }
        AiRequest preview(AiSource.Snapshot source, int maximum, String context) {
            return AiEvidence.build(run, diagnostics, AiTask.STUDENT_FEEDBACK, USER, context, maximum, false, source);
        }
        @Override public void close() throws Exception { FileTree.deleteRecursively(base); }
    }
}

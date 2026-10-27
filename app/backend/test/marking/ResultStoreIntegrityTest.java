package marking;

import java.util.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDateTime;

/** AI-assisted (OpenAI Codex): focused regressions for saved marks and invalid numeric inputs. */
public final class ResultStoreIntegrityTest {
    private static int checks;

    private ResultStoreIntegrityTest() {
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("result-store-integrity-");
        try {
            roundTrip(root.resolve("round-trip"));
            identityDetails(root.resolve("identity"));
            sectionFreeScores(root.resolve("no-section"));
            legacyScoresSchema(root.resolve("legacy-schema"));
            invalidSavedNumbers(root.resolve("invalid-saved"));
            mismatchedMarks(root.resolve("mismatches"));
            legacyPenalty(root.resolve("legacy"));
            invalidModelNumbers(root.resolve("invalid-model"));
            studentRows(root.resolve("student-rows"));
            System.out.println("ResultStoreIntegrityTest: " + checks + " checks passed.");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }
    }

    // AI-assisted (OpenAI Codex): these decimals expose rounding of weights, part marks and penalties independently.
    private static GradingRun preciseRun() {
        List<QuestionResult> questions = List.of(
                new QuestionResult("Q1", 0.333333, List.of(part("Q1a", "Q1", 3.123456, 2.456789))),
                new QuestionResult("Q2", 1, List.of(part("Q2a", "Q2", 0.004, 0.004),
                        part("Q2b", "Q2", 0.004, 0.004))));
        return run(new StudentResult("amy", "G1", questions, 0.0051, List.of("penalty"), List.of("review")));
    }

    private static PartResult part(String part, String question, double max, double awarded) {
        return new PartResult(part, question, part + "Tester", max, awarded, GradeStatus.PARTIAL,
                List.of(new TestCaseResult(1, "sample", "expected", "actual", TestOutcome.FAILED, "detail")),
                List.of("remarks"), "raw output");
    }

    private static GradingRun run(StudentResult student) {
        return new GradingRun("20261012-120000", LocalDateTime.of(2026, 10, 12, 12, 0), "test", List.of(student));
    }

    private static GradingRun simpleRun(double weight, double max, double awarded, double penalty) {
        return run(new StudentResult("amy", "G1",
                List.of(new QuestionResult("Q1", weight, List.of(part("Q1a", "Q1", max, awarded)))),
                penalty, List.of(), List.of()));
    }

    private static void roundTrip(Path root) throws IOException {
        ResultStore store = new ResultStore(root);
        GradingRun original = preciseRun();
        StudentResult before = original.students().get(0);
        Path saved = store.save(original);
        StudentResult after = store.load(saved).students().get(0);
        check(before.total() == 0.82 && before.maxTotal() == 1.05, "independently expected rounded totals");
        check(after.equals(before), "all model inputs and details survive exactly");
        check(after.total() == before.total() && after.maxTotal() == before.maxTotal(), "marks survive reopening");
        List<String> scoresHeader = Csv.read(saved.resolve("scores.csv")).get(0);
        check(scoresHeader.equals(List.of("OrgDefinedId", "Username", "Last Name", "First Name", "Email",
                "Calculated Final Grade Numerator", "Calculated Final Grade Denominator",
                "Q1a", "Q2a", "Q2b", "Q1 total", "Q2 total", "penalty", "status", "flags", "penalty_reasons")),
                "course scores schema includes identity fields and diagnostic columns");
        check(!Files.exists(saved.resolve("parts.csv")), "new saved runs do not generate parts.csv");
        check(!Files.exists(saved.resolve("tests.csv")), "new saved runs do not generate tests.csv");
    }

    private static void identityDetails(Path root) throws IOException {
        StudentResult original = preciseRun().students().get(0);
        StudentDetails details = StudentDetails.fromSubmission("2023-2024-amy.tan.2025", "Amy Tan",
                "amy.tan.2025", "computing.smu.edu.sg");
        StudentResult enriched = original.withDetails(details);
        check(enriched.section().equals(original.section()) && enriched.total() == original.total()
                && enriched.questions().equals(original.questions()) && enriched.flags().equals(original.flags()),
                "identity details preserve roster section and grading decisions");
        check(details.firstName().equals("Amy Tan") && details.email().equals("amy.tan.2025@computing.smu.edu.sg"),
                "source header details complete the configured email domain");
        check(details.orgDefinedId().equals(StudentDetails.fromSubmission("amy.tan.2025", "", "",
                "computing.smu.edu.sg").orgDefinedId()), "identity remains stable without upload term labels");
        ResultStore store = new ResultStore(root);
        Path saved = store.save(run(enriched));
        check(store.load(saved).students().get(0).equals(enriched), "course identity fields survive save and reload");
        List<List<String>> rows = Csv.read(saved.resolve("scores.csv"));
        check(rows.get(1).get(rows.get(0).indexOf("Username")).equals("#amy"),
                "course export prefixes usernames without changing the stored model identity");
    }

    private static void sectionFreeScores(Path root) throws IOException {
        ResultStore store = new ResultStore(root);
        StudentResult fixture = preciseRun().students().get(0);
        StudentResult unassigned = new StudentResult(fixture.username(), StudentResult.UNASSIGNED_SECTION,
                fixture.questions(), fixture.penalty(), fixture.penaltyReasons(), fixture.flags(), fixture.details());
        Path saved = store.save(run(unassigned));
        check(store.load(saved).students().get(0).equals(unassigned),
                "a run without supplied sections reloads without inventing assignments");
        check(!Files.readString(saved.resolve("run.properties")).contains("student.section."),
                "unassigned students need no section metadata");
        List<List<String>> rows = Csv.read(saved.resolve("scores.csv"));
        check(!rows.get(0).contains("section") && !rows.get(1).contains(StudentResult.UNASSIGNED_SECTION),
                "generated scores contain neither a section column nor an invented section value");

        // Simulate the previous course schema, with section data only in its CSV.
        Path legacy = store.save(preciseRun());
        addLegacySections(legacy, preciseRun());
        check(store.load(legacy).students().equals(preciseRun().students()),
                "previous course scores with a section column remain readable");
        Path exported = root.resolve("re-exported.csv");
        store.writeScores(store.load(legacy), exported);
        List<List<String>> exportedRows = Csv.read(exported);
        check(!exportedRows.get(0).contains("section") && !exportedRows.get(1).contains("G1"),
                "re-exporting a historical run omits its stored section");
        check(exportedRows.get(1).get(exportedRows.get(0).indexOf("Username")).equals("#amy")
                && exportedRows.get(1).get(exportedRows.get(0).indexOf("Calculated Final Grade Numerator"))
                        .equals(MarkMath.format(fixture.total())),
                "section-free re-export preserves student identity and grade");
    }

    private static void legacyScoresSchema(Path root) throws IOException {
        ResultStore store = new ResultStore(root);
        GradingRun original = preciseRun();
        Path saved = store.save(original);
        addLegacySections(saved, original);
        Path scores = saved.resolve("scores.csv");
        List<List<String>> rows = mutableRows(scores);
        List<String> header = rows.get(0);
        int username = header.indexOf("Username");
        header.set(username, "username");
        header.set(header.indexOf("Calculated Final Grade Numerator"), "total");
        header.set(header.indexOf("Calculated Final Grade Denominator"), "max");
        for (List<String> row : rows.subList(1, rows.size())) {
            row.set(username, row.get(username).substring(1));
        }
        for (String field : List.of("OrgDefinedId", "Last Name", "First Name", "Email")) {
            int column = header.indexOf(field);
            for (List<String> row : rows) { row.remove(column); }
        }
        writeRows(scores, rows);
        check(store.load(saved).students().equals(original.students()),
                "saved legacy username/total/max columns reload without identity metadata");
        replaceCell(scores, 1, "total", "19");
        rejects(() -> store.load(saved), "'total'", "reconstructs", "regrade");
    }

    private static void addLegacySections(Path saved, GradingRun run) throws IOException {
        Path scores = saved.resolve("scores.csv");
        List<List<String>> rows = mutableRows(scores);
        rows.get(0).add("section");
        for (int i = 0; i < run.students().size(); i++) {
            rows.get(i + 1).add(run.students().get(i).section());
        }
        writeRows(scores, rows);
        Path metadata = saved.resolve("run.properties");
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(metadata, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        properties.keySet().removeIf(key -> key.toString().startsWith("student.section."));
        try (var writer = Files.newBufferedWriter(metadata, StandardCharsets.UTF_8)) {
            properties.store(writer, "Legacy section fixture");
        }
    }

    private static void invalidSavedNumbers(Path root) throws IOException {
        ResultStore store = new ResultStore(root);
        for (String file : List.of("run.properties", "scores.csv")) {
            List<String> fields = file.equals("run.properties") ? List.of("weight", "max", "awarded")
                    : List.of("penalty", "total", "max");
            for (String field : fields) {
                for (String value : List.of("", "not-a-number", "NaN", "Infinity", "-Infinity")) {
                    Path saved = store.save(preciseRun());
                    if (file.equals("run.properties")) {
                        setMetadata(saved, "part.0." + field, value);
                    } else {
                        replaceCell(saved.resolve(file), 1, field, value);
                    }
                    rejects(() -> store.load(saved), file, "'" + field + "'", "amy");
                }
                if (!field.equals("penalty")) {
                    Path saved = store.save(preciseRun());
                    if (file.equals("run.properties")) {
                        setMetadata(saved, "part.0." + field, null);
                    } else {
                        removeColumn(saved.resolve(file), field);
                    }
                    rejects(() -> store.load(saved), file, "'" + field + "'", "<missing>");
                }
            }
        }
        Path saved = store.save(preciseRun());
        setMetadata(saved, "test.0.test", "NaN");
        rejects(() -> store.load(saved), "run.properties", "'test'", "amy");
        for (String kind : List.of("part", "test")) {
            for (String count : List.of("", "NaN", "-1", "1.5", "2147483648")) {
                Path invalidCount = store.save(preciseRun());
                setMetadata(invalidCount, kind + "s.count", count);
                try {
                    store.load(invalidCount);
                    throw new AssertionError("Invalid saved record count was accepted");
                } catch (IOException e) {
                    check(e.getMessage().contains("Invalid saved " + kind + " count")
                                    && e.getMessage().contains("run.properties"),
                            "invalid record counts identify their metadata file");
                }
            }
        }
    }

    private static void mismatchedMarks(Path root) throws IOException {
        ResultStore store = new ResultStore(root);
        Path oldPrecision = store.save(preciseRun());
        setMetadata(oldPrecision, "part.0.weight", "0.33");
        rejects(() -> store.load(oldPrecision), "reconstructs", "precision", "amy");

        for (String field : List.of("total", "max")) {
            Path saved = store.save(preciseRun());
            replaceCell(saved.resolve("scores.csv"), 1, field, "19");
            rejects(() -> store.load(saved), "'" + field + "'", "reconstructs", "regrade");
        }

        Path conflictingWeight = store.save(preciseRun());
        setMetadata(conflictingWeight, "part.2.weight", "2");
        rejects(() -> store.load(conflictingWeight), "Conflicting weight", "amy", "Q2");
    }

    private static void legacyPenalty(Path root) throws IOException {
        ResultStore store = new ResultStore(root);
        Path saved = store.save(simpleRun(1, 10, 7.5, 0));
        removeColumn(saved.resolve("scores.csv"), "penalty");
        StudentResult loaded = store.load(saved).students().get(0);
        check(loaded.penalty() == 0 && loaded.total() == 7.5, "absent legacy penalty defaults to zero");
    }

    private static void invalidModelNumbers(Path root) throws IOException {
        ResultStore store = new ResultStore(root);
        for (double value : new double[] {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -1}) {
            rejects(() -> store.save(simpleRun(value, 10, 5, 0)), "weight", "amy");
            rejects(() -> store.save(simpleRun(1, value, 5, 0)), "max", "amy");
            rejects(() -> store.save(simpleRun(1, 10, value, 0)), "awarded", "amy");
            rejects(() -> store.save(simpleRun(1, 10, 5, value)), "penalty", "amy");
        }
        rejects(() -> store.save(simpleRun(2, Double.MAX_VALUE, 5, 0)), "weighted max", "amy");
        rejects(() -> store.writeScores(simpleRun(1, 10, Double.NaN, 0), root.resolve("export.csv")),
                "awarded", "amy");
        check(!Files.exists(root), "invalid models rejected before output is created");
    }

    // AI-assisted with Codex: incomplete history must not look like ordinary unmatched roster students.
    private static void studentRows(Path root) throws IOException {
        ResultStore store = new ResultStore(root);
        StudentResult amy = simpleRun(1, 20, 10, 0).students().get(0);
        StudentResult ben = new StudentResult("ben", "G2", amy.questions(), 0, List.of(), List.of());
        GradingRun pair = new GradingRun("20261012-120000", LocalDateTime.of(2026, 10, 12, 12, 0),
                "student-row fixture", List.of(amy, ben));

        Path missingScore = store.save(pair);
        removeStudent(missingScore.resolve("scores.csv"), "ben");
        rejects(() -> store.load(missingScore), "ben", "run.properties", "scores.csv", "Regrade");

        Path duplicateScore = store.save(pair);
        List<List<String>> duplicate = mutableRows(duplicateScore.resolve("scores.csv"));
        duplicate.add(new ArrayList<>(duplicate.get(1)));
        writeRows(duplicateScore.resolve("scores.csv"), duplicate);
        rejects(() -> store.load(duplicateScore), "Duplicate student", "amy", "scores.csv", "Regrade");

        Path missingBoth = store.save(pair);
        removeStudent(missingBoth.resolve("scores.csv"), "ben");
        setMetadata(missingBoth, "parts.count", "1");
        rejects(() -> store.load(missingBoth), "student count", "is 2", "contains 1", "Regrade");

        for (String count : List.of("", "NaN", "-1", "1.5", "2147483648")) {
            Path invalidCount = store.save(pair);
            setMetadata(invalidCount, "students", count);
            rejects(() -> store.load(invalidCount), "Invalid saved student count", "run.properties", "Regrade");
        }
        Path wrongCount = store.save(pair);
        setMetadata(wrongCount, "students", "3");
        rejects(() -> store.load(wrongCount), "student count", "is 3", "contains 2", "Regrade");

        Path legacy = store.save(pair);
        setMetadata(legacy, "students", null);
        check(store.load(legacy).students().size() == 2, "legacy metadata without student count remains supported");
    }

    private static void removeStudent(Path file, String username) throws IOException {
        List<List<String>> rows = mutableRows(file);
        int column = column(rows.get(0), "username");
        rows.subList(1, rows.size()).removeIf(row -> row.get(column).equals(username)
                || row.get(column).equals("#" + username));
        writeRows(file, rows);
    }

    static void setMetadata(Path directory, String key, String value) throws IOException {
        Path file = directory.resolve("run.properties");
        Properties meta = new Properties();
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            meta.load(reader);
        }
        if (value == null) {
            meta.remove(key);
        } else {
            meta.setProperty(key, value);
        }
        try (var writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            meta.store(writer, "Student-count integrity fixture");
        }
    }

    // Older saved-run fixtures still exercise the original CSV reader.
    static void makeLegacyRun(Path directory) throws IOException {
        Path file = directory.resolve("run.properties");
        Properties metadata = new Properties();
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            metadata.load(reader);
        }
        List<String> fields = List.of("username", "question", "weight", "part", "tester", "max", "awarded", "status", "remarks");
        List<String> lines = new ArrayList<>();
        lines.add(Csv.row(fields));
        int count = Integer.parseInt(metadata.getProperty("parts.count"));
        for (int index = 0; index < count; index++) {
            List<String> values = new ArrayList<>();
            for (String field : fields) {
                values.add((String) metadata.remove("part." + index + "." + field));
            }
            lines.add(Csv.row(values));
        }
        Files.write(directory.resolve("parts.csv"), lines, StandardCharsets.UTF_8);
        metadata.remove("parts.count");
        List<String> testFields = List.of("username", "part", "test", "outcome", "description", "expected", "actual", "detail");
        List<String> testLines = new ArrayList<>();
        testLines.add(Csv.row(testFields));
        int testCount = Integer.parseInt(metadata.getProperty("tests.count"));
        for (int index = 0; index < testCount; index++) {
            List<String> values = new ArrayList<>();
            for (String field : testFields) {
                values.add((String) metadata.remove("test." + index + "." + field));
            }
            testLines.add(Csv.row(values));
        }
        Files.write(directory.resolve("tests.csv"), testLines, StandardCharsets.UTF_8);
        metadata.remove("tests.count");
        boolean hasDiagnostics = metadata.containsKey("diagnostics.schema");
        if (hasDiagnostics) {
            report.diagnostics.DiagnosticsIOTest.makeLegacyReport(directory);
            metadata.setProperty("diagnostics.schema", "1");
            metadata.setProperty("diagnostics.csv", report.diagnostics.DiagnosticsIO.CSV_FILE);
        }
        metadata.setProperty("storage.version", hasDiagnostics ? "3" : "2");
        try (var writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            metadata.store(writer, "Legacy saved-run fixture");
        }
    }

    private static void replaceCell(Path file, int rowNumber, String field, String value) throws IOException {
        List<List<String>> rows = mutableRows(file);
        int column = column(rows.get(0), field);
        rows.get(rowNumber).set(column, value);
        writeRows(file, rows);
    }

    private static void removeColumn(Path file, String field) throws IOException {
        List<List<String>> rows = mutableRows(file);
        int column = column(rows.get(0), field);
        for (List<String> row : rows) {
            row.remove(column);
        }
        writeRows(file, rows);
    }

    private static int column(List<String> header, String field) {
        int direct = header.indexOf(field);
        if (direct >= 0) { return direct; }
        return header.indexOf(switch (field) {
            case "username" -> "Username";
            case "total" -> "Calculated Final Grade Numerator";
            case "max" -> "Calculated Final Grade Denominator";
            default -> field;
        });
    }

    private static void writeRows(Path file, List<List<String>> rows) throws IOException {
        List<String> lines = new ArrayList<>();
        for (List<String> row : rows) {
            lines.add(Csv.row(row));
        }
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    private static List<List<String>> mutableRows(Path file) throws IOException {
        List<List<String>> rows = new ArrayList<>();
        for (List<String> row : Csv.read(file)) {
            rows.add(new ArrayList<>(row));
        }
        return rows;
    }

    private static void rejects(IoAction action, String... fragments) throws IOException {
        try {
            action.run();
        } catch (IOException e) {
            for (String fragment : fragments) {
                if (!e.getMessage().contains(fragment)) {
                    throw new AssertionError("Expected error containing '" + fragment + "', got: " + e.getMessage(), e);
                }
            }
            checks++;
            return;
        }
        throw new AssertionError("Expected IOException containing " + List.of(fragments));
    }

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError(label);
        }
        checks++;
    }

    @FunctionalInterface
    private interface IoAction {
        void run() throws IOException;
    }
}

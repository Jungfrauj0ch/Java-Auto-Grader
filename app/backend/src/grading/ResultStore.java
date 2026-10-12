package grading;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Saves graded runs to disk and loads them back, so results can be reviewed,
 * compared and exported without re-running every tester.
 *
 * <pre>
 * &lt;results.dir&gt;/&lt;runId&gt;/
 *     run.properties   run id, time, source
 *     scores.csv       one row per student: sub-question and question marks, total, flags (the marks sheet)
 *     parts.csv        one row per student per sub-question: status, marks, remarks
 *     tests.csv        one row per test case: outcome, expected, actual
 *     raw/&lt;user&gt;/&lt;part&gt;.txt   tester output kept for review
 * </pre>
 */
public final class ResultStore {

    private static final Pattern RUN_DIR = Pattern.compile("\\d{8}-\\d{6}(-\\d+)?");
    private static final Pattern UNSAFE = Pattern.compile("[^\\w.-]");

    private final Path root;

    public ResultStore(Path root) {
        this.root = root;
    }

    public Path root() {
        return root;
    }

    /** Writes the run into a new folder under the results root and returns that folder. */
    public Path save(GradingRun run) throws IOException {
        Path dir = root.resolve(run.runId());
        for (int n = 2; Files.exists(dir); n++) {
            dir = root.resolve(run.runId() + "-" + n);
        }
        Files.createDirectories(dir);

        Properties meta = new Properties();
        meta.setProperty("run.id", dir.getFileName().toString());
        meta.setProperty("created", run.createdAt().toString());
        meta.setProperty("source", run.source() == null ? "" : run.source());
        meta.setProperty("students", String.valueOf(run.students().size()));
        try (Writer out = Files.newBufferedWriter(dir.resolve("run.properties"), StandardCharsets.UTF_8)) {
            meta.store(out, "Grading run");
        }

        writeScores(run, dir.resolve("scores.csv"));
        writeParts(run, dir.resolve("parts.csv"));
        writeTests(run, dir.resolve("tests.csv"));

        for (StudentResult student : run.students()) {
            for (PartResult part : student.parts()) {
                if (!part.rawOutput().isEmpty()) {
                    Path file = dir.resolve("raw").resolve(safe(student.username())).resolve(safe(part.part()) + ".txt");
                    Files.createDirectories(file.getParent());
                    Files.writeString(file, part.rawOutput(), StandardCharsets.UTF_8);
                }
            }
        }
        return dir;
    }

    /**
     * Writes the marks sheet: one row per student with each part, each question,
     * penalty, total, maximum, percentage and review status.
     */
    public void writeScores(GradingRun run, Path file) throws IOException {
        List<String> parts = run.parts();
        List<String> questions = run.questions();

        List<String> header = new ArrayList<>(List.of("username", "section"));
        header.addAll(parts);
        questions.forEach(q -> header.add(q + " total"));
        header.addAll(List.of("penalty", "total", "max", "percent", "status", "flags", "penalty_reasons"));

        List<String> lines = new ArrayList<>();
        lines.add(Csv.row(header));
        for (StudentResult s : run.students()) {
            List<String> row = new ArrayList<>(List.of(s.username(), s.section()));
            parts.forEach(p -> row.add(s.part(p).map(r -> MarkMath.format(r.awarded())).orElse("")));
            questions.forEach(q -> row.add(s.question(q).map(r -> MarkMath.format(r.awarded())).orElse("")));
            row.add(MarkMath.format(s.penalty()));
            row.add(MarkMath.format(s.total()));
            row.add(MarkMath.format(s.maxTotal()));
            row.add(String.format("%.1f", s.percent()));
            row.add(s.needsReview() ? "REVIEW" : "OK");
            row.add(String.join("\n", s.flags()));
            row.add(String.join("\n", s.penaltyReasons()));
            lines.add(Csv.row(row));
        }
        write(file, lines);
    }

    private void writeParts(GradingRun run, Path file) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add(Csv.row("username", "question", "weight", "part", "tester", "max", "awarded", "status",
                "passed", "tests", "remarks"));
        for (StudentResult s : run.students()) {
            for (QuestionResult q : s.questions()) {
                for (PartResult p : q.parts()) {
                    lines.add(Csv.row(s.username(), q.question(), MarkMath.format(q.weight()), p.part(),
                            p.testerName(), MarkMath.format(p.maxMarks()), MarkMath.format(p.awarded()),
                            p.status().name(), p.passedTests(), p.totalTests(), String.join("\n", p.remarks())));
                }
            }
        }
        write(file, lines);
    }

    private void writeTests(GradingRun run, Path file) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add(Csv.row("username", "part", "test", "outcome", "description", "expected", "actual", "detail"));
        for (StudentResult s : run.students()) {
            for (PartResult p : s.parts()) {
                for (TestCaseResult t : p.testCases()) {
                    lines.add(Csv.row(s.username(), p.part(), t.number(), t.outcome().name(), t.description(),
                            t.expected(), t.actual(), t.detail()));
                }
            }
        }
        write(file, lines);
    }

    /** Loads a run folder written by {@link #save}. */
    public GradingRun load(Path dir) throws IOException {
        if (!Files.isRegularFile(dir.resolve("scores.csv")) || !Files.isRegularFile(dir.resolve("parts.csv"))) {
            throw new IOException("Not a saved grading run (scores.csv/parts.csv missing): " + dir.toAbsolutePath());
        }
        Properties meta = new Properties();
        Path metaFile = dir.resolve("run.properties");
        if (Files.isRegularFile(metaFile)) {
            try (Reader in = Files.newBufferedReader(metaFile, StandardCharsets.UTF_8)) {
                meta.load(in);
            }
        }

        Map<String, List<TestCaseResult>> testsByPart = new HashMap<>();
        Path testsFile = dir.resolve("tests.csv");
        if (Files.isRegularFile(testsFile)) {
            for (Map<String, String> r : records(testsFile)) {
                testsByPart.computeIfAbsent(r.get("username") + "\u0000" + r.get("part"), k -> new ArrayList<>())
                        .add(new TestCaseResult(parseInt(r.get("test")), r.get("description"), r.get("expected"),
                                r.get("actual"), TestOutcome.valueOf(r.get("outcome")), r.get("detail")));
            }
        }

        // username -> question -> parts, keeping file order
        Map<String, Map<String, List<PartResult>>> parts = new LinkedHashMap<>();
        Map<String, Double> weights = new HashMap<>(); // username + question -> weight
        for (Map<String, String> r : records(dir.resolve("parts.csv"))) {
            String user = r.get("username");
            String part = r.get("part");
            String raw = readRaw(dir, user, part);
            List<String> remarks = splitLines(r.get("remarks"));
            PartResult result = new PartResult(part, r.get("question"), r.get("tester"),
                    parseDouble(r.get("max")), parseDouble(r.get("awarded")), GradeStatus.valueOf(r.get("status")),
                    testsByPart.getOrDefault(user + "\u0000" + part, List.of()), remarks, raw);
            parts.computeIfAbsent(user, u -> new LinkedHashMap<>())
                    .computeIfAbsent(r.get("question"), q -> new ArrayList<>()).add(result);
            weights.put(user + " " + r.get("question"), parseDouble(r.get("weight")));
        }

        List<StudentResult> students = new ArrayList<>();
        for (Map<String, String> r : records(dir.resolve("scores.csv"))) {
            String user = r.get("username");
            List<QuestionResult> questions = parts.getOrDefault(user, Map.of()).entrySet().stream()
                    .map(e -> new QuestionResult(e.getKey(),
                            weights.getOrDefault(user + " " + e.getKey(), 1.0), e.getValue()))
                    .collect(Collectors.toList());
            students.add(new StudentResult(user, r.getOrDefault("section", Roster.UNASSIGNED), questions,
                    parseDouble(r.getOrDefault("penalty", "0")), splitLines(r.get("penalty_reasons")),
                    splitLines(r.get("flags"))));
        }

        String runId = meta.getProperty("run.id", dir.getFileName().toString());
        LocalDateTime created = meta.containsKey("created")
                ? LocalDateTime.parse(meta.getProperty("created"))
                : LocalDateTime.now().withNano(0);
        return new GradingRun(runId, created, meta.getProperty("source", dir.toString()), students);
    }

    /** Saved run folders, newest first. */
    public List<Path> listRuns() throws IOException {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> dirs = Files.list(root)) {
            return dirs.filter(Files::isDirectory)
                    .filter(d -> RUN_DIR.matcher(d.getFileName().toString()).matches())
                    .filter(d -> Files.isRegularFile(d.resolve("scores.csv")))
                    .sorted(Comparator.comparing((Path d) -> d.getFileName().toString()).reversed())
                    .collect(Collectors.toList());
        }
    }

    public Optional<Path> latestRun() throws IOException {
        return listRuns().stream().findFirst();
    }

    /** Resolves a run id (or a path to a run folder) to its folder. */
    public Path resolveRun(String idOrPath) throws IOException {
        Path asPath = Path.of(idOrPath);
        if (Files.isRegularFile(asPath.resolve("scores.csv"))) {
            return asPath;
        }
        Path inRoot = root.resolve(idOrPath);
        if (Files.isRegularFile(inRoot.resolve("scores.csv"))) {
            return inRoot;
        }
        throw new IOException("No saved run '" + idOrPath + "' in " + root.toAbsolutePath());
    }

    private static List<Map<String, String>> records(Path file) throws IOException {
        List<List<String>> rows = Csv.read(file);
        if (rows.isEmpty()) {
            return List.of();
        }
        List<String> header = rows.get(0);
        List<Map<String, String>> records = new ArrayList<>();
        for (List<String> row : rows.subList(1, rows.size())) {
            Map<String, String> record = new HashMap<>();
            for (int i = 0; i < header.size(); i++) {
                record.put(header.get(i), i < row.size() ? row.get(i) : "");
            }
            records.add(record);
        }
        return records;
    }

    private static String readRaw(Path dir, String user, String part) throws IOException {
        Path file = dir.resolve("raw").resolve(safe(user)).resolve(safe(part) + ".txt");
        return Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
    }

    private static List<String> splitLines(String text) {
        return text == null || text.isEmpty() ? List.of() : Arrays.asList(text.split("\n"));
    }

    private static double parseDouble(String value) {
        try {
            return value == null || value.isBlank() ? 0 : Double.parseDouble(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static int parseInt(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static String safe(String name) {
        return UNSAFE.matcher(name).replaceAll("_");
    }

    private static void write(Path file, List<String> lines) throws IOException {
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        Files.write(file, lines, StandardCharsets.UTF_8);
    }
}

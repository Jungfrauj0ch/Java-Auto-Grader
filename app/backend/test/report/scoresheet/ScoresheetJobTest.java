package report.scoresheet;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

import csv.CsvCodec;
import marking.GradeStatus;
import marking.GradingRun;
import marking.PartResult;
import marking.QuestionResult;
import marking.ResultStore;
import marking.StudentResult;

/* The frontend's course scoresheet job, run against synthetic saved runs and roster identities. */
public final class ScoresheetJobTest {
    private static int checks;

    private ScoresheetJobTest() {
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("scoresheet-job-");
        Path results = root.resolve("results");
        Path template = root.resolve("template.csv");
        writeTemplate(template, "");
        byte[] templateBefore = Files.readAllBytes(template);
        Path config = Files.writeString(root.resolve("app.properties"),
                "results.dir=" + results.toString().replace('\\', '/') + "\n", StandardCharsets.UTF_8);
        Path older = saveRun(results, "20261012-100001", 5);
        Path latest = saveRun(results, "20261012-100002", 15);
        byte[] latestScores = Files.readAllBytes(latest.resolve("scores.csv"));

        previewAndWrite(root, config, template, older, latest);
        blockedExports(root, config, template, latest);
        invalidInputs(root, config, template);

        check(Arrays.equals(templateBefore, Files.readAllBytes(template)), "the source template remains unchanged");
        check(Arrays.equals(latestScores, Files.readAllBytes(latest.resolve("scores.csv"))),
                "the selected saved scores remain unchanged");
        System.out.println("ScoresheetJobTest: " + checks + " checks passed.");
    }

    private static void previewAndWrite(Path root, Path config, Path template, Path older, Path latest)
            throws IOException {
        Path output = root.resolve("course.csv");
        Result written = run(config.toString(), latest.toString(), template.toString(), output.toString());
        check(written.code() == 0 && written.err().isEmpty(), "a clean export succeeds without errors");
        check(written.out().contains(latest.getFileName().toString()) && written.out().contains("Row 2")
                && written.out().contains("-> \"15\"") && written.out().contains("Warning:"),
                "the preview names the run, each row change and the unmatched-roster warning");
        check(written.out().contains(output.toAbsolutePath().toString()), "success names the destination");
        check(numerator(output, 1).equals("15") && numerator(output, 2).equals("10"),
                "every student in the run is filled, whatever their section");
        check(numerator(output, 3).equals("19"), "an unmatched roster mark is preserved");

        Path selected = root.resolve("selected.csv");
        check(run(config.toString(), older.getFileName().toString(), template.toString(), selected.toString())
                .code() == 0 && numerator(selected, 1).equals("5"), "a run id is resolved inside the results folder");
    }

    private static void blockedExports(Path root, Path config, Path template, Path latest) throws IOException {
        Path conflicting = root.resolve("conflicting.csv");
        writeTemplate(conflicting, "1");
        Path conflictOutput = root.resolve("conflict-output.csv");
        Result conflict = run(config.toString(), latest.toString(), conflicting.toString(), conflictOutput.toString());
        check(conflict.code() == 1 && conflict.err().contains("Conflict:") && !Files.exists(conflictOutput),
                "conflicts are reported on stderr and block writing");

        Path existing = root.resolve("existing.csv");
        Files.writeString(existing, "keep-existing", StandardCharsets.UTF_8);
        check(run(config.toString(), latest.toString(), template.toString(), existing.toString()).code() == 1
                && Files.readString(existing).equals("keep-existing"), "an existing destination is never replaced");
        check(run(config.toString(), latest.toString(), template.toString(), template.toString()).code() == 1,
                "the source template cannot be the destination");

        Path insideResults = latest.getParent().resolve("protected.csv");
        check(run(config.toString(), latest.toString(), template.toString(), insideResults.toString()).code() == 1
                && !Files.exists(insideResults), "the results folder is protected");
        Path externalRun = saveRun(root.resolve("outside-results"), "20261012-100003", 12);
        Path insideRun = externalRun.resolve("protected.csv");
        check(run(config.toString(), externalRun.toString(), template.toString(), insideRun.toString()).code() == 1
                && !Files.exists(insideRun), "a selected run outside the results folder is protected too");
    }

    private static void invalidInputs(Path root, Path config, Path template) throws IOException {
        Result missingRun = run(config.toString(), "missing-run", template.toString(), root.resolve("a.csv").toString());
        check(missingRun.code() == 1 && missingRun.err().contains("No saved run"), "an unknown run is reported");
        Path malformed = root.resolve("malformed.csv");
        Files.writeString(malformed, "wrong,header\n", StandardCharsets.UTF_8);
        check(run(config.toString(), "20261012-100002", malformed.toString(), root.resolve("b.csv").toString())
                .code() == 1, "a malformed template fails before anything is written");
        check(run(root.resolve("missing.properties").toString(), "20261012-100002", template.toString(),
                root.resolve("c.csv").toString()).err().contains("Config file not found"), "a missing config is reported");
        check(run(config.toString(), "20261012-100002", template.toString()).code() == 2,
                "a missing destination argument is a usage error");
        check(!Files.exists(root.resolve("a.csv")) && !Files.exists(root.resolve("b.csv"))
                && !Files.exists(root.resolve("c.csv")), "failed exports create no files");
    }

    private static Path saveRun(Path folder, String id, double amyMarks) throws IOException {
        GradingRun run = new GradingRun(id, LocalDateTime.of(2026, 10, 12, 10, 0), "synthetic fixture",
                List.of(student("2023-2024-amy.tan.2025", "G1", amyMarks), student("ben.lim.2025", "G2", 10)));
        return new ResultStore(folder).save(run);
    }

    private static StudentResult student(String username, String section, double mark) {
        PartResult part = new PartResult("Q1a", "Q1", "Q1aTester", 20, mark, GradeStatus.PARTIAL,
                List.of(), List.of(), "");
        return new StudentResult(username, section, List.of(new QuestionResult("Q1", 1, List.of(part))),
                0, List.of(), List.of());
    }

    private static void writeTemplate(Path file, String amyMark) throws IOException {
        List<List<String>> rows = List.of(ScoresheetTemplate.HEADER,
                List.of("#001", "#amy.tan.2025", "Example", "Amy", "amy@example.invalid", amyMark, "20", "#"),
                List.of("#002", "#ben.lim.2025", "Example", "Ben", "ben@example.invalid", "", "20", "#"),
                List.of("#003", "#charlie.ng.2025", "Example", "Charlie", "charlie@example.invalid", "19", "20", "#"));
        StringBuilder contents = new StringBuilder();
        for (List<String> row : rows) {
            contents.append(CsvCodec.row(row)).append("\r\n");
        }
        Files.writeString(file, contents, StandardCharsets.UTF_8);
    }

    private static String numerator(Path file, int row) throws IOException {
        return CsvCodec.read(file).get(row).get(ScoresheetTemplate.NUMERATOR);
    }

    private static Result run(String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        try (PrintStream out = new PrintStream(stdout, true, StandardCharsets.UTF_8);
                PrintStream err = new PrintStream(stderr, true, StandardCharsets.UTF_8)) {
            int code = ScoresheetJob.execute(args, out, err);
            return new Result(code, stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8));
        }
    }

    private static void check(boolean passed, String message) {
        if (!passed) {
            throw new AssertionError(message);
        }
        checks++;
    }

    private record Result(int code, String out, String err) {
    }
}

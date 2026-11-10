package e2e;

import static testsupport.Check.*;

import csv.CsvCodec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.*;
import testsupport.Check;

/**
 * End-to-end test of the whole workflow on the IS442 sample exam, through the same
 * entry points the Javelit app starts as separate JVMs:
 *
 *   1. grader.UploadedGradingJob   six real student zips + the official Tester-Files -> scores.csv
 *   2. scores.csv                   every student's part marks and total match groundtruth.txt
 *   3. report.scoresheet.ScoresheetJob  fills IS442-ScoreSheet.csv with the totals out of 20
 */
public final class SampleBatchE2ETest {
    private static final List<String> PARTS = List.of("Q1a", "Q1b", "Q2a", "Q2b", "Q3");
    private static final Pattern GROUND_TRUTH = Pattern.compile(
            "^(\\S+):\\s+Q1A:([\\d.]+)\\s+Q1B:([\\d.]+)\\s+Q2A:([\\d.]+)\\s+Q2B:([\\d.]+)\\s+Q3:([\\d.]+)\\s+Total:\\s*([\\d.]+)");

    record Expected(double[] parts, double total) {
        boolean consistent() {
            return Math.abs(Arrays.stream(parts).sum() - total) < 1e-6;
        }
    }

    public static void main(String[] args) throws Exception {
        Path project = Check.projectRoot();
        Path resources = project.resolve("app/backend/test/resources");
        Map<String, Expected> expected = readGroundTruth(resources.resolve("groundtruth.txt"));
        equal(6, expected.size(), "ground truth lists six students");

        Path work = Check.tempDir("e2e-sample-");
        Path submissions = Files.createDirectories(work.resolve("submissions"));
        // Only the six graded submissions from the sample pack (data/ also holds an extra T2.zip).
        for (String username : expected.keySet()) {
            Files.copy(project.resolve("data/student-submission/2023-2024-" + username + ".zip"),
                    submissions.resolve("2023-2024-" + username + ".zip"));
        }
        Path results = work.resolve("run/results");

        section("grade the batch with UploadedGradingJob");
        Proc grading = java("grader.UploadedGradingJob", project.resolve("app/backend/config/app.properties").toString(),
                submissions.toString(), project.resolve("data/Tester-Files").toString(), results.toString());
        equal(0, grading.exit, "grading job exits 0; output:\n" + grading.output);
        contains(grading.output, "Marking scheme: 5 tester(s), 20 marks in total", "scheme is the 20-mark paper");
        contains(grading.output, "Students: 6", "six students graded");

        Path runDir;
        try (var runs = Files.list(results)) {
            runDir = runs.filter(Files::isDirectory).findFirst().orElseThrow();
        }
        Path scores = runDir.resolve("scores.csv");
        that(Files.isRegularFile(scores), "scores.csv saved");
        that(Files.isRegularFile(runDir.resolve("issues-report.csv")), "issues-report.csv saved");
        that(Files.isRegularFile(runDir.resolve("diagnostics.properties")), "diagnostics saved");

        section("scores.csv matches groundtruth.txt");
        Map<String, Map<String, String>> rows = readScores(scores);
        equal(expected.keySet(), rows.keySet(), "same students as the ground truth");
        for (Map.Entry<String, Expected> e : expected.entrySet()) {
            Map<String, String> row = rows.get(e.getKey());
            if (row == null) {
                continue;
            }
            near(e.getValue().total(), Double.parseDouble(row.get("Calculated Final Grade Numerator")),
                    e.getKey() + " total");
            equal("20", row.get("Calculated Final Grade Denominator"), e.getKey() + " out of 20");
            if (!e.getValue().consistent()) {
                // groundtruth.txt row whose part marks do not add up to its total; only the total is checked.
                System.out.println("  note: ground-truth parts for " + e.getKey() + " do not sum to its total; "
                        + "checked the total only");
                continue;
            }
            for (int i = 0; i < PARTS.size(); i++) {
                near(e.getValue().parts()[i], Double.parseDouble(row.get(PARTS.get(i))), e.getKey() + " " + PARTS.get(i));
            }
        }

        section("rule 7: students with compile errors are flagged for review");
        contains(rows.get("jing.lim.2021").get("flags"), "Compile error", "jing.lim compile errors flagged");
        equal("REVIEW", rows.get("jing.lim.2021").get("status"), "jing.lim needs review");
        equal("OK", rows.get("ping.lee.2023").get("status"), "full-marks student is OK");
        contains(rows.get("xing.yan.2023").get("flags"), "Timed out", "xing.yan's hanging Q2a is a timeout");

        section("export to the course scoresheet with ScoresheetJob");
        Path config = Check.write(work.resolve("app.properties"),
                Files.readString(project.resolve("app/backend/config/app.properties"))
                        + "\nresults.dir=" + results.toAbsolutePath().toString().replace('\\', '/') + "\n");
        Path filled = work.resolve("IS442-ScoreSheet-filled.csv");
        Proc export = java("report.scoresheet.ScoresheetJob", config.toString(), runDir.toString(),
                resources.resolve("IS442-ScoreSheet.csv").toString(), filled.toString());
        equal(0, export.exit, "scoresheet job exits 0; output:\n" + export.output);
        contains(export.output, "matched: 6", "all six template rows matched");

        List<List<String>> sheet = CsvCodec.read(filled);
        equal(List.of("OrgDefinedId", "Username", "Last Name", "First Name", "Email",
                "Calculated Final Grade Numerator", "Calculated Final Grade Denominator", "End-of-Line Indicator"),
                sheet.get(0), "header kept exactly");
        for (List<String> row : sheet.subList(1, sheet.size())) {
            String username = row.get(1).replaceFirst("^#", "");
            Expected e = expected.get(username);
            that(e != null, username + " is in the ground truth");
            if (e != null) {
                near(e.total(), Double.parseDouble(row.get(5)), username + " exported numerator");
            }
            equal("20", row.get(6), username + " denominator unchanged");
            equal("#", row.get(7), username + " end-of-line indicator kept");
        }
        done("SampleBatchE2ETest");
    }

    static Map<String, Expected> readGroundTruth(Path file) throws IOException {
        Map<String, Expected> result = new LinkedHashMap<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            Matcher m = GROUND_TRUTH.matcher(line.trim());
            if (m.find()) {
                double[] parts = new double[5];
                for (int i = 0; i < 5; i++) {
                    parts[i] = Double.parseDouble(m.group(i + 2));
                }
                result.put(m.group(1), new Expected(parts, Double.parseDouble(m.group(7))));
            }
        }
        return result;
    }

    static Map<String, Map<String, String>> readScores(Path scores) throws IOException {
        List<List<String>> records = CsvCodec.read(scores);
        List<String> header = records.get(0);
        Map<String, Map<String, String>> rows = new TreeMap<>();
        for (List<String> record : records.subList(1, records.size())) {
            Map<String, String> row = new HashMap<>();
            for (int i = 0; i < header.size() && i < record.size(); i++) {
                row.put(header.get(i), record.get(i));
            }
            rows.put(row.get("Username").replaceFirst("^#", ""), row);
        }
        return rows;
    }

    record Proc(int exit, String output) {
    }

    /** Runs a backend main class in its own JVM, like the frontend does. */
    static Proc java(String mainClass, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), mainClass));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).directory(Check.projectRoot().toFile())
                .redirectErrorStream(true).start();
        byte[] out = process.getInputStream().readAllBytes();
        if (!process.waitFor(10, TimeUnit.MINUTES)) {
            process.destroyForcibly();
            return new Proc(-1, "timed out");
        }
        return new Proc(process.exitValue(), new String(out, StandardCharsets.UTF_8));
    }
}

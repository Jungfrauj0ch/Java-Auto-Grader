import csv.CsvCodec;
import marking.*;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.TimeUnit;
import report.scoresheet.ScoresheetTemplate;
import ui.javelit.*;

/** AI-assisted with Codex: exercises the frontend bridge against the real saved-run exporter. */
public final class FrontendScoresheetTest {
    private static final Path ROOT = Path.of("").toAbsolutePath();
    private static final CourseScoresheetExporter EXPORTER = new CourseScoresheetExporter(
            new BackendRunner(ROOT, ROOT.resolve("app/backend/classes"), ROOT.resolve("app/backend/config/app.properties")),
            ROOT.resolve("output/ui-scoresheets"), 30);
    private static int checks;

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("--wait-for-stop")) {
            System.out.println("ready");
            Thread.sleep(60_000);
            return;
        }
        Path root = Files.createTempDirectory("frontend course scoresheet-");
        try (ReportDownloads downloads = new ReportDownloads()) {
            interruptionCleanup(root);
            Path first = saveRun(root.resolve("first results"), 12.34, 0.67);
            Path second = saveRun(root.resolve("second results"), 20, 0);
            Map<Path, byte[]> before = snapshot(first);
            List<List<String>> roster = List.of(
                    row("#002", "#bob.example.2025", "", "20"),
                    row("#001", " #AMY.EXAMPLE.2025 ", "", "20.000"));
            byte[] template = csv(roster);
            byte[] original = template.clone();
            CourseScoresheetExporter.CourseScoresheet result = EXPORTER.exportCourseScoresheet(first, "IS442-ScoreSheet.csv", template);
            List<List<String>> rows = readCsv(root, result.csv());
            check(rows.size() == 3 && rows.get(0).equals(ScoresheetTemplate.HEADER),
                    "download uses the exact course schema, not the detailed internal report");
            for (int i = 0; i < roster.size(); i++) {
                List<String> expected = new ArrayList<>(roster.get(i));
                expected.set(5, i == 0 ? "0" : "11.67");
                check(rows.get(i + 1).equals(expected),
                        "identity/order/quoted cells preserved and final engine total filled for row " + (i + 2));
            }
            check(result.log().contains("Warning:") && result.log().contains("Missing source"),
                    "grading review warnings reach the frontend with the completed export");
            check(Arrays.equals(template, original), "upload bytes are not edited");
            check(unchanged(first, before), "export leaves every saved-run file unchanged");

            CourseScoresheetExporter.CourseScoresheet other = EXPORTER.exportCourseScoresheet(second, "IS442-ScoreSheet.csv", template);
            check(readCsv(root, other.csv()).get(2).get(5).equals("20"),
                    "explicit saved-run selection controls marks even when run IDs and template filenames repeat");
            check(readCsv(root, result.csv()).get(2).get(5).equals("11.67"),
                    "a later export does not replace an earlier download's content");

            List<List<String>> withAbsent = new ArrayList<>(roster);
            withAbsent.add(row("#003", "#absent.example.2025", "", "20"));
            CourseScoresheetExporter.CourseScoresheet warning = EXPORTER.exportCourseScoresheet(first, "roster.csv", csv(withAbsent));
            check(readCsv(root, warning.csv()).get(3).get(5).isEmpty()
                            && warning.log().contains("no grading result"),
                    "ungraded roster students remain blank with a visible warning, never invented zero");

            List<List<String>> prefilled = List.of(roster.get(0), row("#001", "#amy.example.2025", "11.670", "20"));
            check(readCsv(root, EXPORTER.exportCourseScoresheet(first, "prefilled.csv", csv(prefilled)).csv())
                            .get(2).get(5).equals("11.670"),
                    "existing equivalent mark text is preserved");
            blocked(first, "conflict.csv", csv(List.of(roster.get(0),
                    row("#001", "#amy.example.2025", "19", "20"))), "conflicts with computed mark");
            blocked(first, "maximum.csv", csv(List.of(roster.get(0),
                    row("#001", "#amy.example.2025", "", "100"))), "differs from grading maximum");
            blocked(first, "missing-student.csv", csv(List.of(roster.get(0))), "no template student");
            blocked(first, "duplicate.csv", csv(List.of(roster.get(0), roster.get(0))), "Duplicate");
            blocked(first, "wrong-header.csv", "username,total\namy,20\n".getBytes(StandardCharsets.UTF_8), "header");
            blocked(first, "empty.csv", new byte[0], null);
            blocked(first, "not-csv.txt", template, null);
            blocked(first, "oversized.csv", new byte[2 * 1024 * 1024 + 1], "2 MiB");
            blocked(root.resolve("missing run"), "roster.csv", template, null);
            check(unchanged(first, before), "failed exports also leave completed grading results unchanged");
            check(readCsv(root, EXPORTER.exportCourseScoresheet(first, "corrected.csv", template).csv())
                            .get(2).get(5).equals("11.67"),
                    "correcting the template after a blocked attempt succeeds without grading again");

            String selection = CourseScoresheetExporter.scoresheetSelectionKey(first, "roster.csv", template);
            check(!selection.equals(CourseScoresheetExporter.scoresheetSelectionKey(second, "roster.csv", template)),
                    "same run ID in different folders cannot share a selected download");
            check(!selection.equals(CourseScoresheetExporter.scoresheetSelectionKey(first, "renamed.csv", template)),
                    "replacing a template filename invalidates prior export state");
            check(!selection.equals(CourseScoresheetExporter.scoresheetSelectionKey(first, "roster.csv", csv(withAbsent))),
                    "changing bytes under the same filename invalidates prior export state");
            check(selection.equals(CourseScoresheetExporter.scoresheetSelectionKey(first.resolve("."), "roster.csv", template.clone())),
                    "unchanged upload survives widget reruns using content identity");

            Path templatePath = root.resolve("template with spaces.csv");
            Path destination = root.resolve("output with spaces.csv");
            List<String> arguments = CourseScoresheetExporter.scoresheetArguments(first, templatePath, destination);
            check(arguments.get(0).equals("export-scoresheet") && arguments.contains(destination.toString())
                            && arguments.contains("--run") && arguments.contains(first.toString())
                            && arguments.contains("--template") && arguments.contains(templatePath.toString())
                            && !arguments.contains("--overwrite"),
                    "structured CLI arguments bind the selected run, snapshot and separate destination");

            String link = downloads.textLink(result.csv(), "course-scoresheet.csv", "text/csv");
            URI uri = URI.create(link.substring(link.indexOf("href='") + 6, link.indexOf("'>Download")));
            var response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(uri).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            check(response.statusCode() == 200 && Arrays.equals(response.body(), result.csv().getBytes(StandardCharsets.UTF_8)),
                    "download endpoint serves the exact filled course CSV bytes");
            check(response.headers().firstValue("Content-Disposition").orElse("").contains("course-scoresheet.csv"),
                    "download is delivered as a CSV attachment");
            System.out.println("FrontendScoresheetTest: " + checks + " checks passed.");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private static void interruptionCleanup(Path root) throws Exception {
        Path occupied = Files.createDirectories(root.resolve("occupied"));
        Files.writeString(occupied.resolve("child.txt"), "keep");
        Path removable = Files.writeString(root.resolve("remove-after-first-failure.txt"), "temporary");
        InterruptedException original = new InterruptedException("original interruption");
        CourseScoresheetExporter.cleanupScoresheetFiles(original, occupied, removable);
        check(!Files.exists(removable) && original.getSuppressed().length == 1,
                "cleanup attempts later paths and attaches failures without masking interruption");
        boolean cleanupFailed = false;
        try {
            CourseScoresheetExporter.cleanupScoresheetFiles(null, occupied);
        } catch (IOException expected) {
            cleanupFailed = true;
        }
        check(cleanupFailed, "cleanup failure is reported when there is no primary operation failure");

        String executable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process child = new ProcessBuilder(executable, "-cp", System.getProperty("java.class.path"),
                FrontendScoresheetTest.class.getName(), "--wait-for-stop").redirectErrorStream(true).start();
        try {
            String ready = child.inputReader().readLine();
            check("ready".equals(ready), "interruption fixture starts a real child JVM");
            InterruptedException interruption = new InterruptedException("stop backend");
            BackendRunner.stopAfterInterruption(child, interruption);
            check(!child.isAlive() && interruption.getSuppressed().length == 0,
                    "interrupted backend is terminated before scratch files are released");
        } finally {
            child.destroyForcibly();
            child.waitFor(5, TimeUnit.SECONDS);
        }
    }

    private static Path saveRun(Path storage, double awarded, double penalty) throws IOException {
        PartResult amy = new PartResult("Q1a", "Q1", "Q1aTester", 20, awarded,
                GradeStatus.PARTIAL, List.of(), List.of(), "");
        PartResult bob = new PartResult("Q1a", "Q1", "Q1aTester", 20, 0,
                GradeStatus.MISSING, List.of(), List.of("Missing source"), "");
        return new ResultStore(storage).save(new GradingRun("20261021-120000",
                LocalDateTime.of(2026, 10, 21, 12, 0), "frontend synthetic fixture", List.of(
                        new StudentResult("2023-2024-amy.example.2025", "G1",
                                List.of(new QuestionResult("Q1", 1, List.of(amy))), penalty, List.of(), List.of()),
                        new StudentResult("bob.example.2025", "G2",
                                List.of(new QuestionResult("Q1", 1, List.of(bob))), 0, List.of(), List.of("Missing source")))))
                .toAbsolutePath().normalize();
    }

    private static List<String> row(String id, String username, String mark, String max) {
        return List.of(id, username, "O'Example, Jr.", "Name \"quoted\"\n\u5b66\u751f", "student@example.invalid", mark, max, "#");
    }

    private static byte[] csv(List<List<String>> rows) {
        StringBuilder text = new StringBuilder(CsvCodec.row(ScoresheetTemplate.HEADER)).append("\r\n");
        rows.forEach(row -> text.append(CsvCodec.row(row)).append("\r\n"));
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static List<List<String>> readCsv(Path root, String csv) throws IOException {
        Path file = root.resolve("download.csv");
        Files.writeString(file, csv, StandardCharsets.UTF_8);
        return CsvCodec.read(file);
    }

    private static Map<Path, byte[]> snapshot(Path run) throws IOException {
        Map<Path, byte[]> result = new LinkedHashMap<>();
        try (var files = Files.walk(run)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                result.put(run.relativize(file), Files.readAllBytes(file));
            }
        }
        return result;
    }

    private static boolean unchanged(Path run, Map<Path, byte[]> before) throws IOException {
        Map<Path, byte[]> after = snapshot(run);
        return before.keySet().equals(after.keySet())
                && before.entrySet().stream().allMatch(entry -> Arrays.equals(entry.getValue(), after.get(entry.getKey())));
    }

    private static void blocked(Path run, String name, byte[] template, String detail) throws Exception {
        try {
            EXPORTER.exportCourseScoresheet(run, name, template);
            throw new AssertionError("Expected blocked export: " + name);
        } catch (IOException expected) {
            check(detail == null || expected.getMessage().toLowerCase().contains(detail.toLowerCase()),
                    "blocked export displays its cause for " + name + ": " + expected.getMessage());
        }
    }

    private static void check(boolean value, String description) {
        if (!value) { throw new AssertionError(description); }
        checks++;
    }
}

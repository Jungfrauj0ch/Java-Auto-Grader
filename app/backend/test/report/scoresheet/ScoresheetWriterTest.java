package report.scoresheet;

import filesystem.FileTree;

import java.util.*;
import csv.CsvCodec;
import grading.*;
import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDateTime;

/** AI-assisted with Codex: verify exact cell changes and destination protection without real student data. */
public final class ScoresheetWriterTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("scoresheet-writer-");
        try {
            Path template = root.resolve("template.csv");
            List<List<String>> rows = List.of(ScoresheetTemplateTest.row("#001", "#amy", ""),
                    ScoresheetTemplateTest.row("#002", "#absent", "12.00"));
            rows.get(0).set(2, "'=retain,\"text\"");
            ScoresheetTemplateTest.write(template, rows);
            byte[] original = Files.readAllBytes(template);
            GradingRun run = new GradingRun("20261012-120000", LocalDateTime.of(2026, 10, 12, 12, 0), "test",
                    List.of(new StudentResult("amy", "G1", List.of(new QuestionResult("Q1", 1,
                            List.of(new PartResult("Q1a", "Q1", "Q1aTester", 20, 12.5, GradeStatus.PARTIAL,
                                    List.of(), List.of(), "")))), 0.25, List.of("penalty"), List.of())));
            ScoresheetExporter exporter = new ScoresheetExporter();
            ExportPreview preview = exporter.preview(run, ScoresheetTemplate.load(template));
            Path savedRuns = root.resolve("saved-runs");
            Path output = root.resolve("exports/course.csv");
            ScoresheetWriter.write(preview, output, List.of(savedRuns), false);
            List<List<String>> actual = CsvCodec.read(output);
            List<List<String>> expected = new ArrayList<>(); expected.add(ScoresheetTemplate.HEADER);
            List<String> amended = new ArrayList<>(rows.get(0)); amended.set(5, "12.25");
            expected.add(amended); expected.add(rows.get(1));
            check(actual.equals(expected), "only matched numerator changes, missing student's mark preserved");
            check(java.util.Arrays.equals(original, Files.readAllBytes(template)), "source bytes untouched");
            String bytes = Files.readString(output);
            check(bytes.endsWith("\r\n") && !bytes.replace("\r\n", "").contains("\n"), "CRLF records");
            Path repeat = root.resolve("repeat.csv");
            ScoresheetWriter.write(preview, repeat, List.of(savedRuns), false);
            check(java.util.Arrays.equals(Files.readAllBytes(output), Files.readAllBytes(repeat)), "deterministic output");
            rejects(() -> ScoresheetWriter.write(preview, template, List.of(savedRuns), true), "template");
            rejects(() -> ScoresheetWriter.write(preview, output, List.of(savedRuns), false), "already exists");
            check(Files.readString(output).equals(bytes), "existing destination unchanged after rejection");
            rejects(() -> ScoresheetWriter.write(preview, savedRuns.resolve("run/scores.csv"), List.of(savedRuns), true),
                    "saved-run storage");
            check(!Files.exists(savedRuns), "blocked destination parents not created");
            Path directory = Files.createDirectory(root.resolve("directory.csv"));
            rejects(() -> ScoresheetWriter.write(preview, directory, List.of(), true), "regular CSV");
            Path notDirectory = root.resolve("parent-file"); Files.writeString(notDirectory, "unchanged");
            rejects(() -> ScoresheetWriter.write(preview, notDirectory.resolve("marks.csv"), List.of(), false), null);
            check(Files.readString(notDirectory).equals("unchanged"), "failed parent creation leaves file untouched");
            List<String> conflict = ScoresheetTemplateTest.row("#001", "#amy", "19");
            ScoresheetTemplateTest.write(template, List.of(conflict));
            ExportPreview blocked = exporter.preview(run, ScoresheetTemplate.load(template));
            rejects(() -> ScoresheetWriter.write(blocked, output, List.of(), true), "blocking conflicts");
            check(Files.readString(output).equals(bytes), "conflict never truncates destination");
            // A preview is an immutable snapshot even if the template changes later.
            ScoresheetWriter.write(preview, output, List.of(), true);
            check(Files.readString(output).equals(bytes), "confirmed replacement publishes original preview");
            {
                var paths = FileTree.walk(root);
                boolean noTemporaryFiles = true;
                for (Path path : paths) {
                    if (path.getFileName().toString().endsWith(".tmp")) {
                        noTemporaryFiles = false;
                        break;
                    }
                }
                check(noTemporaryFiles, "no staging files left");
            }
            System.out.println("ScoresheetWriterTest: " + checks + " checks passed.");
        } finally {
            {
                var paths = FileTree.walk(root);
                paths.sort(Comparator.reverseOrder());
                for (Path p : paths) { Files.delete(p); }
            }
        }
    }

    private interface Operation { void run() throws IOException; }
    private static void rejects(Operation action, String fragment) throws IOException {
        try { action.run(); throw new AssertionError("Expected write rejection: " + fragment); }
        catch (IOException e) { check(fragment == null || e.getMessage().contains(fragment), "write rejected: " + e); }
    }
    private static void check(boolean condition, String message) {
        if (!condition) { throw new AssertionError(message); } checks++;
    }
}

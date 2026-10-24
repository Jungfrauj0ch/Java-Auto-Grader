package ui.cli;

import java.util.*;
import csv.CsvCodec;
import grading.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDateTime;
import report.scoresheet.ScoresheetTemplate;

/**
 * AI-assisted with Codex: CLI integration checks use synthetic saved runs and
 * roster identities.
 */
public final class ScoresheetCliTest {
        private static int checks;

        private ScoresheetCliTest() {
        }

        // AI-assisted with Codex: check preview, writes, command errors and existing
        // export compatibility.
        public static void main(String[] args) throws Exception {
                Path root = Files.createTempDirectory("scoresheet-cli-");
                Path results = root.resolve("results");
                Path template = root.resolve("template.csv");
                writeTemplate(template, "");
                byte[] templateBefore = Files.readAllBytes(template);
                Path config = config(root.resolve("app.properties"), results, "");
                Path older = saveRun(results, "20261012-100001", 5);
                Path latest = saveRun(results, "20261012-100002", 15);
                byte[] latestScores = Files.readAllBytes(latest.resolve("scores.csv"));

                previewAndWrite(root, config, template, older, latest);
                configurationAndErrors(root, config, template, results);
                destinations(root, config, template, latest);
                menu(root, config, template);

                check(Arrays.equals(templateBefore, Files.readAllBytes(template)), "source template remains unchanged");
                check(Arrays.equals(latestScores, Files.readAllBytes(latest.resolve("scores.csv"))),
                                "selected saved scores remain unchanged");
                System.out.println("ScoresheetCliTest: " + checks + " checks passed.");
        }

        private static void previewAndWrite(Path root, Path config, Path template, Path older, Path latest)
                        throws IOException {
                Path checkDestination = root.resolve("not-created").resolve("preview.csv");
                Result checked = invoke(config, "export-scoresheet", checkDestination.toString(),
                                "--template", template.toString(), "--check");
                check(checked.code() == 0 && checked.err().isEmpty(), "check succeeds without stderr");
                check(checked.out().contains(latest.getFileName().toString()) && checked.out().contains("Row 2")
                                && checked.out().contains("-> \"15\"") && checked.out().contains("Warning:"),
                                "preview names latest run, row changes and unmatched-roster warning");
                check(!Files.exists(checkDestination.getParent()), "check creates neither output nor parent directory");

                Path selected = root.resolve("selected.csv");
                Result selectedResult = invoke(config, "export-scoresheet", selected.toString(), "--template",
                                template.toString(), "--run", older.getFileName().toString());
                check(selectedResult.code() == 0 && numerator(selected, 1).equals("5"), "explicit run id is exported");

                Path wholeRun = root.resolve("all-sections.csv");
                Result whole = invoke(config, "export-scoresheet", wholeRun.toString(), "--template",
                                template.toString(),
                                "--section", "G1");
                check(whole.code() == 0 && numerator(wholeRun, 1).equals("15") && numerator(wholeRun, 2).equals("10"),
                                "section option does not filter the course export");
                check(whole.out().contains("entire selected run (all sections)")
                                && whole.out().contains("--section only affects analytics"),
                                "whole-run scope is explicit");
                check(numerator(wholeRun, 3).equals("19"), "unmatched roster mark is preserved");
                check(whole.out().contains(wholeRun.toAbsolutePath().toString()), "success includes the destination");
        }

        private static void configurationAndErrors(Path root, Path config, Path template, Path results)
                        throws IOException {
                Path configured = config(root.resolve("configured.properties"), results, template.toString());
                Path fallbackOutput = root.resolve("fallback.csv");
                check(invoke(configured, "export-scoresheet", fallbackOutput.toString()).code() == 0,
                                "scoresheet.template supplies the default template");

                Path invalidDefault = config(root.resolve("invalid-default.properties"), results,
                                root.resolve("missing-template.csv").toString());
                check(invoke(invalidDefault, "export-scoresheet", root.resolve("override.csv").toString(),
                                "--template", template.toString()).code() == 0,
                                "explicit template overrides an invalid default");
                Path detailed = root.resolve("detailed.csv");
                Result detail = invoke(invalidDefault, "export", detailed.toString());
                List<String> header = CsvCodec.read(detailed).get(0);
                check(detail.code() == 0 && header.containsAll(List.of("username", "section", "Q1a", "total", "max")),
                                "detailed export ignores the course setting and keeps its columns");

                Result missingTemplate = invoke(config, "export-scoresheet", root.resolve("missing.csv").toString());
                check(missingTemplate.code() == 2 && missingTemplate.err().contains("--template"),
                                "missing template is a readable usage error");
                check(invoke(config, "export-scoresheet").code() == 2, "missing output is a usage error");
                check(invoke(config, "export-scoresheet", "a.csv", "b.csv", "--template", template.toString())
                                .code() == 2,
                                "extra output argument is a usage error");
                check(invoke(config, "export-scoresheet", "a.csv", "--template").code() == 2,
                                "missing option value is a usage error");
                for (String option : List.of("--check", "--overwrite")) {
                        check(invoke(config, "report", option).code() == 2,
                                        option + " is rejected outside course export");
                }
                check(invoke(config, "export", root.resolve("wrong-flags.csv").toString(),
                                "--template", template.toString()).code() == 2,
                                "template flag is rejected on detailed export");

                Result noRun = invoke(config, "export-scoresheet", "unused.csv", "--template", template.toString(),
                                "--run", "missing-run", "--check");
                check(noRun.code() == 1 && noRun.err().contains("No saved run"),
                                "missing selected run is an operational error");
                Path malformed = root.resolve("malformed.csv");
                Files.writeString(malformed, "wrong,header\n", StandardCharsets.UTF_8);
                check(invoke(config, "export-scoresheet", "unused.csv", "--template", malformed.toString(), "--check")
                                .code() == 1, "malformed template fails without invoking a writer");

                Path conflicting = root.resolve("conflicting.csv");
                writeTemplate(conflicting, "1");
                Path conflictOutput = root.resolve("conflict-output.csv");
                Result conflict = invoke(config, "export-scoresheet", conflictOutput.toString(), "--template",
                                conflicting.toString());
                check(conflict.code() == 1 && conflict.err().contains("Conflict:") && !Files.exists(conflictOutput),
                                "conflicts are reported on stderr and block writing");
                check(invoke(config, "export-scoresheet", conflictOutput.toString(), "--template",
                                conflicting.toString(),
                                "--check").code() == 1, "check also fails when reconciliation has conflicts");
        }

        private static void destinations(Path root, Path config, Path template, Path latest) throws IOException {
                Path existing = root.resolve("existing.csv");
                Files.writeString(existing, "keep-existing", StandardCharsets.UTF_8);
                Result refused = invoke(config, "export-scoresheet", existing.toString(), "--template",
                                template.toString());
                check(refused.code() == 1 && Files.readString(existing).equals("keep-existing"),
                                "existing output requires explicit overwrite");
                check(invoke(config, "export-scoresheet", existing.toString(), "--template", template.toString(),
                                "--check")
                                .code() == 0 && Files.readString(existing).equals("keep-existing"),
                                "check never modifies an existing file");
                check(invoke(config, "export-scoresheet", existing.toString(), "--template", template.toString(),
                                "--overwrite")
                                .code() == 0 && numerator(existing, 1).equals("15"),
                                "explicit overwrite replaces a normal destination");

                Path protectedOutput = latest.getParent().resolve("protected.csv");
                check(invoke(config, "export-scoresheet", protectedOutput.toString(), "--template", template.toString(),
                                "--overwrite").code() == 1 && !Files.exists(protectedOutput),
                                "configured results root is protected");
                Path externalRun = saveRun(root.resolve("outside-results"), "20261012-100003", 12);
                Path externalOutput = externalRun.resolve("protected.csv");
                check(invoke(config, "export-scoresheet", externalOutput.toString(), "--template", template.toString(),
                                "--run", externalRun.toString(), "--overwrite").code() == 1
                                && !Files.exists(externalOutput),
                                "selected run directory outside configured results is protected");
                check(invoke(config, "export-scoresheet", template.toString(), "--template", template.toString(),
                                "--overwrite").code() == 1, "source template cannot be overwritten");
        }

        private static void menu(Path root, Path config, Path template) throws IOException {
                Path output = root.resolve("menu-cancelled.csv");
                InputStream original = System.in;
                try {
                        System.setIn(new ByteArrayInputStream(("10\n" + template + "\n" + output + "\nno\n\n0\n")
                                        .getBytes(StandardCharsets.UTF_8)));
                        Result result = invoke(config, "menu");
                        check(result.code() == 0 && result.out().contains("Course scoresheet preview for run")
                                        && result.out().contains("export cancelled") && !Files.exists(output),
                                        "separate menu export previews and supports cancellation");
                } finally {
                        System.setIn(original);
                }
        }

        private static Path config(Path file, Path results, String template) throws IOException {
                Files.writeString(file, "results.dir=" + propertyPath(results.toString())
                                + "\nscoresheet.template=" + propertyPath(template)
                                + "\nsubmissions.dir=" + propertyPath(results.toString())
                                + "\ntester.search.dir=" + propertyPath(results.toString())
                                + "\ntester.folder=Tester-Files\n",
                                StandardCharsets.UTF_8);
                return file;
        }

        private static String propertyPath(String value) {
                return value.replace('\\', '/');
        }

        private static Path saveRun(Path root, String id, double amyMarks) throws IOException {
                GradingRun run = new GradingRun(id, LocalDateTime.of(2026, 10, 12, 10, 0), "synthetic CLI fixture",
                                List.of(student("2023-2024-amy.tan.2025", "G1", amyMarks),
                                                student("ben.lim.2025", "G2", 10)));
                return new ResultStore(root).save(run);
        }

        private static StudentResult student(String username, String section, double mark) {
                PartResult part = new PartResult("Q1a", "Q1", "Q1aTester", 20, mark, GradeStatus.PARTIAL,
                                List.of(), List.of(), "");
                return new StudentResult(username, section, List.of(new QuestionResult("Q1", 1, List.of(part))),
                                0, List.of(), List.of());
        }

        private static void writeTemplate(Path file, String amyMark) throws IOException {
                List<List<String>> rows = List.of(ScoresheetTemplate.HEADER,
                                List.of("#001", "#amy.tan.2025", "Example", "Amy", "amy@example.invalid", amyMark, "20",
                                                "#"),
                                List.of("#002", "#ben.lim.2025", "Example", "Ben", "ben@example.invalid", "", "20",
                                                "#"),
                                List.of("#003", "#charlie.ng.2025", "Example", "Charlie", "charlie@example.invalid",
                                                "19", "20", "#"));
                StringBuilder contents = new StringBuilder();
                rows.forEach(row -> contents.append(CsvCodec.row(row)).append("\r\n"));
                Files.writeString(file, contents, StandardCharsets.UTF_8);
        }

        private static String numerator(Path file, int row) throws IOException {
                return CsvCodec.read(file).get(row).get(ScoresheetTemplate.NUMERATOR);
        }

        private static Result invoke(Path config, String... arguments) {
                List<String> args = new ArrayList<>(List.of("--config", config.toString()));
                args.addAll(List.of(arguments));
                ByteArrayOutputStream stdout = new ByteArrayOutputStream();
                ByteArrayOutputStream stderr = new ByteArrayOutputStream();

                try (PrintStream out = new PrintStream(stdout, true, StandardCharsets.UTF_8);
                                PrintStream err = new PrintStream(stderr, true, StandardCharsets.UTF_8)) {
                        int code = new GraderCli(out, err).execute(args.toArray(String[]::new));
                        return new Result(code, stdout.toString(StandardCharsets.UTF_8),
                                        stderr.toString(StandardCharsets.UTF_8));
                }
        }

        private record Result(int code, String out, String err) {
        }

        private static void check(boolean passed, String message) {
                if (!passed) {
                        throw new AssertionError(message);
                }
                checks++;
        }
}

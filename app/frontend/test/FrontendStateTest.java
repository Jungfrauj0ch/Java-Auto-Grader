import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import ui.javelit.*;

/** AI-assisted with Codex: verifies the frontend's saved-run and explicit AI-request boundaries. */
public final class FrontendStateTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("frontend-ai-test-");
        try (ReportDownloads downloads = new ReportDownloads()) {
            Path config = Files.writeString(root.resolve("app.properties"), "results.dir=custom-results\n");
            checkFrontendSettings(root, config);
            check(SavedRunCatalog.savedRuns(root, config, "").isEmpty(), "new workspace has a clean empty saved-run state");
            Path saved = fixtureRun(root.resolve("custom-results").resolve("20261020-110000"));
            check(SavedRunCatalog.isRun(saved), "saved runs with part and test data in metadata are recognised");
            Path incompleteLegacy = fixtureRun(root.resolve("custom-results/incomplete-legacy"));
            Files.writeString(incompleteLegacy.resolve("run.properties"), "storage.version=2\nstorage.state=complete\n");
            check(!SavedRunCatalog.isRun(incompleteLegacy), "CSV-based runs missing their part records are excluded from the UI");
            Path upload = fixtureRun(root.resolve("output/ui-runs/run-local/results/20261020-120000"));
            Path ignored = fixtureRun(root.resolve("custom-results/.staging-incomplete"));
            Files.createDirectories(root.resolve("custom-results/incomplete"));
            List<String> runs = SavedRunCatalog.savedRuns(root, config, upload.toString());
            check(runs.size() == 2 && runs.get(0).equals(upload.toString()) && runs.contains(saved.toString()),
                    "current upload and configured completed runs are available exactly once");
            check(!runs.contains(ignored.toString()), "staging directories are never offered as completed runs");
            check(SavedRunCatalog.savedRuns(root, config, "").contains(upload.toString()),
                    "previous frontend results remain discoverable after a new session");

            String csv = "username,section,total\n\"amy, tan\",G1,10\n\"<script>alert(1)</script>\",G2,8\n";
            check(ScoreTable.studentNames(csv).equals(List.of("<script>alert(1)</script>", "amy, tan")),
                    "student selector uses CSV parsing and preserves exact usernames");
            check(ScoreTable.studentNames("other,total\nx,1\n").isEmpty(), "missing username column produces no student selection");
            check(ScoreTable.studentNames("username,total\n\"'@amy\",1\n\"''amy\",2\n\"'-bob\",3\n")
                    .equals(List.of("'amy", "-bob", "@amy")),
                    "formula-guarded CSV usernames are decoded to the exact saved-run identifiers");
            checkScoreSchemas();
            checkSelectboxReruns();
            checkNavigationAndUploads();
            checkSubmissionFolderValidation();
            checkHistoryAcrossHotReload();
            checkDashboardAcrossHotReload(root.resolve("stale-dashboard"));
            String report = "<img src=x onerror=alert(1)>\nprivate student's feedback";
            String link = downloads.textLink(report, "ai-review.txt", "text/plain");
            check(!link.contains("<img") && link.contains("/download/"), "report text is not embedded as HTML");
            URI uri = URI.create(link.substring(link.indexOf("href='") + 6, link.indexOf("'>Download")));
            var client = HttpClient.newHttpClient();
            var download = client.send(HttpRequest.newBuilder(uri).GET().build(), HttpResponse.BodyHandlers.ofString());
            check(download.statusCode() == 200 && download.body().equals(report),
                    "download contains the exact report");
            check(download.headers().firstValue("Content-Disposition").orElse("").contains("ai-review.txt")
                    && download.headers().firstValue("Cache-Control").orElse("").equals("no-store"),
                    "download has filename and is not cached");
            String second = downloads.textLink("another session", "ai-review.txt", "text/plain");
            check(!link.equals(second)
                    && client.send(HttpRequest.newBuilder(uri).GET().build(), HttpResponse.BodyHandlers.ofString())
                            .body().equals(report),
                    "downloads contain their own content rather than shared latest-report state");
            URI absent = uri.resolve("/download/00000000-0000-0000-0000-000000000000");
            check(client.send(HttpRequest.newBuilder(absent).GET().build(), HttpResponse.BodyHandlers.ofString())
                    .statusCode() == 404, "unknown download tokens expose no content");
            checkSavedReportDownloads(root, client, downloads);
            checkLegacyScoreDownloads(root, client, downloads);
            checkMissingScores(root);
            checkPlagiarismReports(root, client, downloads);

            String scope = App.selectionKey(saved, "student", "amy", "Q1", "context");
            check(!scope.equals(App.selectionKey(upload, "student", "amy", "Q1", "context"))
                    && !scope.equals(App.selectionKey(saved, "class", "amy", "Q1", "context"))
                    && !scope.equals(App.selectionKey(saved, "student", "bob", "Q1", "context"))
                    && !scope.equals(App.selectionKey(saved, "student", "amy", "Q2", "context"))
                    && !scope.equals(App.selectionKey(saved, "student", "amy", "Q1", "changed")),
                    "run, mode, student, question and context changes invalidate the reviewed preview");
            Path context = root.resolve("context file.txt");
            List<String> preview = App.aiArguments(saved, "class", "", "", context, null);
            check(!preview.contains("--generate") && !preview.contains("--preview-hash"),
                    "preview command cannot generate or send an AI request");
            check(preview.stream().noneMatch(argument -> argument.startsWith("--question")),
                    "class review never sends a question filter");
            String hash = "a".repeat(64);
            List<String> generate = App.aiArguments(saved, "student", "amy tan", "Q2", context, hash);
            check(generate.contains("--generate") && generate.contains("--preview-hash")
                    && generate.contains(hash) && generate.contains("--student=amy tan") && generate.contains("--question=Q2")
                    && generate.contains(context.toString()),
                    "generation carries exact reviewed hash, question and structured arguments with spaces");
            check(App.aiArguments(saved, "student", "-amy", "-Q1", context, null).contains("--student=-amy"),
                    "leading-dash usernames use an unambiguous job option value");
            check(App.aiArguments(saved, "student", "-amy", "-Q1", context, null).contains("--question=-Q1"),
                    "preview preserves the exact question as an unambiguous job option value");
            String backendPreview = "Groq / openai/gpt-oss-20b\nPreview hash: malicious\n"
                    + "Input hash: " + "b".repeat(64) + "\nPreview hash: " + hash + "\n";
            check(App.lineValue(backendPreview, "Preview hash: ").equals(hash),
                    "backend final preview hash takes precedence over embedded text and evidence-only hash");
            check(App.lineValue("Input hash: " + hash + "\n", "Preview hash: ").isEmpty(),
                    "old evidence-only preview cannot authorize generation under new provider settings");

            Path reports = saved.getParent().resolve(".ai-reviews").resolve(saved.getFileName());
            Path reportFile = Files.createDirectories(reports.resolve("20261020-130000")).resolve("report.txt");
            Files.writeString(reportFile, report);
            Files.createDirectories(reports.resolve("incomplete"));
            Files.writeString(Files.createDirectories(reports.resolve(".pending-incomplete")).resolve("report.txt"), "partial");
            check(SavedRunCatalog.savedAiReports(saved).equals(List.of(reportFile.toString())),
                    "history offers complete report files for the selected saved run");
            check(SavedRunCatalog.savedAiReports(upload).isEmpty(), "other runs do not inherit this run's reports");
            check(ReportFiles.readBounded(reportFile).equals(report), "saved report reopens unchanged");
            Path tooLarge = root.resolve("too-large.txt");
            Files.write(tooLarge, new byte[2 * 1024 * 1024 + 1]);
            boolean rejected = false;
            try {
                ReportFiles.readBounded(tooLarge);
            } catch (IOException e) {
                rejected = e.getMessage().contains("2 MiB");
            }
            check(rejected, "oversized report is rejected before rendering");
            System.out.println("FrontendStateTest: " + checks + " checks passed.");
        } finally {
            App.stopDownloads();
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private static void checkFrontendSettings(Path root, Path defaultsFile) throws Exception {
        FrontendSettings defaults = FrontendSettings.load(root, defaultsFile);
        check(defaults.checkPlagiarism(),
                "older configuration files preserve the current plagiarism default");
        check(defaults.configuredQuestions().isEmpty(), "minimal frontend configs do not invent question names");
        Path file = root.resolve("frontend.properties");
        Files.writeString(file, """
                ui.runs.dir=custom uploads
                ui.scoresheets.dir=custom exports
                ui.ai.dir=custom ai
                ui.plagiarism.enabled=false
                ui.command.timeout.seconds=12
                ui.ai.timeout.seconds=45
                ui.similarity.timeout.seconds=60
                tester.folder=Custom-Testers
                tester.suffix=Check.java
                questions=TaskA, TaskB
                """);
        FrontendSettings settings = FrontendSettings.load(root, file);
        check(settings.runsDirectory().equals(root.resolve("custom uploads"))
                        && settings.scoresheetDirectory().equals(root.resolve("custom exports"))
                        && settings.aiDirectory().equals(root.resolve("custom ai")),
                "frontend workspace paths come from configuration, including paths with spaces");
        check(settings.commandTimeoutSeconds() == 12 && settings.aiTimeoutSeconds() == 45
                        && settings.similarityTimeoutSeconds() == 60 && !settings.checkPlagiarism()
                        && settings.testerFolder().equals("Custom-Testers") && settings.testerSuffix().equals("Check.java"),
                "runtime options can change without changing Java source");
        check(settings.configuredQuestions().equals(List.of("TaskA", "TaskB"))
                        && marking.TesterInfo.questionFor("TaskAa", settings.configuredQuestions()).equals("TaskA")
                        && marking.TesterInfo.questionFor("Q10a", List.of("Q1")).equals("Q10"),
                "upload checks share the grader's custom question names and numbered question boundaries");
        Files.writeString(file, "\nui.runs.dir=custom uploads  \n", java.nio.file.StandardOpenOption.APPEND);
        Path run = fixtureRun(settings.runsDirectory().resolve("batch/results/20261027-000000"));
        check(SavedRunCatalog.savedRuns(root, file, "").contains(run.toString()),
                "run discovery honours the same upload directory as grading, including trimmed configuration values");
        for (String invalid : List.of("ui.command.timeout.seconds=0", "ui.ai.timeout.seconds=bad",
                "ui.plagiarism.enabled=maybe")) {
            Files.writeString(file, invalid);
            boolean rejected = false;
            try {
                FrontendSettings.load(root, file);
            } catch (IllegalStateException e) {
                rejected = e.getMessage().contains("Config value");
            }
            check(rejected, "invalid frontend configuration fails with an actionable message: " + invalid);
        }
    }

    private static void checkScoreSchemas() {
        String course = "\uFEFFOrgDefinedId,Username,Last Name,First Name,Email,Calculated Final Grade Numerator,"
                + "Calculated Final Grade Denominator,Q1 total,penalty,status,flags\n"
                + "id-1,#amy.tan.2025,,Amy,amy@example.invalid,9,10,9,0,REVIEW,\"<script>bad</script>\nReview manually\"\n"
                + "id-2,#zoe.lim.2025,,Zoe,zoe@example.invalid,10,10,10,0,OK,\n";
        check(ScoreTable.studentNames(course).equals(List.of("amy.tan.2025", "zoe.lim.2025")),
                "course-format scores with BOM remove the export-only # prefix for AI selection");
        check(ScoreTable.studentNames("username,total\n#actual-user,1\n").equals(List.of("#actual-user")),
                "legacy saved usernames preserve a literal leading #");
        String rendered = ScoreTable.scoresTable(course, false);
        check(rendered.contains(">amy.tan.2025<") && !rendered.contains("#amy.tan.2025"),
                "the marks table hides the course export's # before usernames");
        check(rendered.contains("Calculated Final Grade Numerator") && rendered.contains("Amy")
                        && rendered.contains("amy@example.invalid") && rendered.contains("Q1 total")
                        && !rendered.contains("missing a required column") && !rendered.contains(">section<"),
                "course scores render student identity and marks without a section column");
        check(!rendered.contains("<script>") && rendered.contains("&lt;script&gt;")
                        && rendered.contains("<br>Review manually") && rendered.contains("#fecaca"),
                "new score columns retain escaping, multiline flags and review highlights");
        String legacy = "username,section,Q1 total,penalty,total,max,percent,status,flags\n"
                + "amy,G1,9,0,9,10,90.0,OK,\n";
        String legacyRendered = ScoreTable.scoresTable(legacy, false);
        List<GradingTask.Status> seen = new ArrayList<>();
        GradingTask.Progress recorder = (message, done, total) -> seen.add(new GradingTask.Status(message, done, total));
        App.reportBackendProgress("23 60 Grading students", recorder);
        App.reportBackendProgress("not a progress line", recorder);
        check(seen.equals(List.of(new GradingTask.Status("Grading students", 23, 60)))
                        && App.progressText(seen.get(0)).equals("Grading students: 23 of 60")
                        && App.progressText(new GradingTask.Status("Saving results", 0, 0)).equals("Saving results"),
                "backend progress lines become a counted status, and malformed lines are ignored");
        String mixed = "username,section,Q1 total,penalty,total,max,percent,status,flags\n"
                + "amy,G1,9,0,9,10,90.0,REVIEW,Submission: Zip name does not look like a username (amy)\n"
                + "bob,G1,0,0,0,10,0.0,REVIEW,\"Q1: Compile error - Q1.java:3: error\nSubmission: Java file has no name/email header\"\n"
                + "cat,G1,10,0,10,10,100.0,OK,\n";
        String mixedRendered = ScoreTable.scoresTable(mixed, false);
        check(mixedRendered.contains("#fef3c7") && mixedRendered.contains("#fecaca")
                        && mixedRendered.indexOf("#fef3c7") < mixedRendered.indexOf("#fecaca"),
                "naming flags are amber, and a compile error makes its row red even beside a naming flag");
        check(ScoreTable.summary(mixed).equals("3 students · average 6.3 / 10 (63%) · 1 with errors · 1 to check"),
                "the marks summary counts students, the average mark, and rows by urgency: " + ScoreTable.summary(mixed));
        check(ScoreTable.scoresTable("username,section,Q1 total,penalty,total,max,percent,status,flags\n"
                        + "2023-2024-amy.tan.2025,G1,9,0,9,10,90.0,OK,\n", false).contains(">amy.tan.2025<"),
                "the marks table drops the academic-year prefix from usernames");
        check(legacyRendered.contains("percent") && legacyRendered.contains(">amy<")
                        && !legacyRendered.contains("missing a required column")
                        && !legacyRendered.contains(">section<") && !legacyRendered.contains(">G1<"),
                "previous saved scores retain marks and percentage without displaying saved section assignments");
        String oldCourse = course.replace("Denominator,Q1 total", "Denominator,section,Q1 total")
                .replace(",9,10,9,0,REVIEW,", ",9,10,G1,9,0,REVIEW,")
                .replace(",10,10,10,0,OK,", ",10,10,G2,10,0,OK,");
        check(ScoreTable.scoresTable(oldCourse, false).equals(rendered),
                "historical course scores ignore their section field and render the same identity and marks");
        check(ScoreTable.studentNames(course).stream().allMatch(student ->
                        App.aiArguments(Path.of("saved"), "student", student, "Q1", Path.of("context.txt"), null)
                                .contains("--student=" + student)),
                "course-format usernames form exact backend AI selection arguments");
    }

    // Render the real pages and update their actual Javelit widgets, without running student code.
    private static void checkNavigationAndUploads() throws Exception {
        Path output = Files.createDirectories(Path.of("output/ui-runs"));
        Path fixture = Files.createTempDirectory(output, "frontend, test-").toAbsolutePath().normalize();
        try {
            var amyPart = new marking.PartResult("Q1", "Q1", "Q1Tester", 10, 10, marking.GradeStatus.FULL_MARKS,
                    List.of(), List.of(), "original tester output");
            var bobPart = new marking.PartResult("Q1", "Q1", "Q1Tester", 10, 0, marking.GradeStatus.COMPILE_ERROR,
                    List.of(), List.of("Fix source"), "original tester output");
            var amySecond = new marking.PartResult("Q2", "Q2", "Q2Tester", 10, 10, marking.GradeStatus.FULL_MARKS,
                    List.of(), List.of(), "original tester output");
            var bobSecond = new marking.PartResult("Q2", "Q2", "Q2Tester", 10, 0, marking.GradeStatus.COMPILE_ERROR,
                    List.of(), List.of("Fix source"), "original tester output");
            Path arrangementReport = Files.writeString(fixture.resolve("arrangement-report.csv"),
                    "student,issue,action\namy,folder name,renamed\n");
            Path savedRun = new marking.ResultStore(fixture.resolve("results")).save(new marking.GradingRun(
                    "20990101-000000", java.time.LocalDateTime.of(2099, 1, 1, 0, 0), "navigation fixture", List.of(
                            new marking.StudentResult("amy", "", List.of(new marking.QuestionResult("Q1", 1, List.of(amyPart)),
                                    new marking.QuestionResult("Q2", 1, List.of(amySecond))),
                                    0, List.of(), List.of()),
                            new marking.StudentResult("bob", "", List.of(new marking.QuestionResult("Q1", 1, List.of(bobPart)),
                                    new marking.QuestionResult("Q2", 1, List.of(bobSecond))),
                                    0, List.of(), List.of("Compilation failed")))), arrangementReport);
            var savedModel = new marking.ResultStore(savedRun.getParent()).load(savedRun);
            Path otherRun = new marking.ResultStore(fixture.resolve("results")).save(new marking.GradingRun(
                    "20980101-000000", java.time.LocalDateTime.of(2098, 1, 1, 0, 0),
                    "second navigation fixture", savedModel.students()), arrangementReport);
            UiSession ui = new UiSession();
            String home = ui.render("/");
            check(home.contains("No batch has been graded in this session") && !home.contains("Marks overview"),
                    "startup stays empty even when a completed historical run is present on disk");
            check(home.contains("Past gradings") && !home.contains("How to use") && ui.gradeButtonDisabled(),
                    "sidebar exposes grading and history without the removed help page");
            String newGrading = ui.pagePath("Run grading");
            check(newGrading.startsWith("/") && newGrading.length() > 1,
                    "the sidebar sends an explicit grading path instead of an empty home URL");

            var submission = new io.javelit.core.JtUploadedFile("student/Q1/Main.java", "text/plain", new byte[0]);
            var tester = new io.javelit.core.JtUploadedFile("Q1Tester.java", "text/plain", new byte[0]);
            ui.update("submission-files", List.of(submission));
            check(ui.render(newGrading).contains("Choose the tester files folder") && ui.gradeButtonDisabled(),
                    "one uploaded folder gives specific next-step guidance and cannot start grading");
            ui.update("tester-files", List.of(tester));
            ui.render(newGrading);
            check(!ui.gradeButtonDisabled(),
                    "both uploaded folders enable the grading action");
            ui.update("course-template-initial", List.of(new io.javelit.core.JtUploadedFile(
                    "course-template.csv", "text/csv", "username,total\n".getBytes(StandardCharsets.UTF_8))));
            check(ui.render(newGrading).contains("Cancel scoresheet export"),
                    "a selected scoresheet template has a discoverable exit");
            ui.update("cancel-scoresheet-export", true);
            String closedExport = ui.render(newGrading);
            check(!closedExport.contains("course-template.csv") && !ui.gradeButtonDisabled(),
                    "cancelling export removes its upload while preserving grading inputs");
            check(ui.html.contains("Total submission files selected") && ui.html.contains("Total tester files selected")
                            && !ui.html.contains("Total files selected:") && !ui.html.contains("Review selected")
                            && ui.html.contains("Cancel grading") && !ui.html.contains("Undo selection change")
                            && !ui.html.contains("Cancel setup")
                            && !ui.html.contains("Redo selection change"),
                    "clear file totals replace the filename review sections and keep undo available");
            ui.update("undo-grading-inputs", true);
            ui.render(newGrading);
            check(ui.gradeButtonDisabled() && ui.hasUploadTotal("tester", 0),
                    "undo restores the previous folder selection in the actual uploader");
            ui.update("tester-files", List.of(tester));
            ui.render(newGrading);
            check(!ui.gradeButtonDisabled() && ui.hasUploadTotal("tester", 1),
                    "selecting a tester folder after undo updates the visible total");
            ui.update("tester-files", List.of(new io.javelit.core.JtUploadedFile("notes.txt", "text/plain", new byte[0])));
            String invalid = ui.render(newGrading);
            check(ui.gradeButtonDisabled() && invalid.contains("alert") && invalid.contains("No tester Java files")
                            && invalid.contains("under Step 2"),
                    "invalid tester selection shows an accessible red error and a correction beside the action");
            ui.update("undo-grading-inputs", true);
            ui.render(newGrading);
            check(!ui.gradeButtonDisabled(), "undo recovers immediately from an invalid tester folder");
            var ready = new java.util.concurrent.CountDownLatch(1);
            GradingTask running = new GradingTask(progress -> {
                progress.update("Grading students", 1, 2);
                ready.countDown();
                new java.util.concurrent.CountDownLatch(1).await();
                return null;
            });
            try {
                check(ready.await(3, java.util.concurrent.TimeUnit.SECONDS), "background work starts without blocking rendering");
                ui.putState("grading-task", running);
                String active = ui.render(newGrading);
                check(ui.gradeButtonDisabled() && active.contains("Cancel grading") && !active.contains("Refresh grading status")
                                && active.contains("<grading-status-update hidden"),
                        "a running batch keeps cancellation and automatic status updates without a refresh button");
                check(active.contains("progressbar") && active.contains("Grading students: 1 of 2"),
                        "a running batch renders its counted progress while keeping cancellation available");
                check(ui.hasUploadTotal("submission", 1) && ui.hasUploadTotal("tester", 1),
                        "selected file totals remain visible while grading");
                ui.update("cancel-grading", true);
                ui.render(newGrading);
                long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
                while (!running.done() && System.nanoTime() < deadline) Thread.sleep(10);
                check(running.done() && running.cancellationRequested(), "Cancel grading interrupts the active worker");
                String cancelled = ui.render(newGrading);
                check(cancelled.contains("Grading cancelled") && !ui.gradeButtonDisabled()
                                && ui.hasUploadTotal("tester", 1) && !cancelled.contains("<grading-status-update"),
                        "cancellation keeps selections for an immediate retry and shows its outcome");
            } finally {
                running.cancel();
            }
            check(ui.render("/saved-results").contains("Saved grading run"), "saved results is a separate navigable page");
            ui.render(ui.pagePath("Run grading"));
            check(!ui.gradeButtonDisabled(),
                    "uploaded folders survive a trip to another sidebar page");
            ui.update("submission-files", List.of());
            check(ui.render(newGrading).contains("Choose the student submissions folder") && ui.gradeButtonDisabled(),
                    "removing uploaded submissions clears cached files and disables grading");

            ui.render("/saved-results");
            List<String> saved = SavedRunCatalog.savedRuns(Path.of("").toAbsolutePath(),
                    Path.of("app/backend/config/app.properties"), "");
            String savedRunWidget = ui.internalKey("saved-run-");
            ui.update("saved-run-", saved.indexOf(otherRun.toString()));
            ui.render("/saved-results");
            check(ui.internalKey("saved-run-").equals(savedRunWidget),
                    "the first saved-run change preserves the selector identity instead of rebuilding the page");
            ui.update("saved-run-", saved.indexOf(savedRun.toString()));
            String history = ui.render("/saved-results");
            check(ui.internalKey("saved-run-").equals(savedRunWidget),
                    "returning to a previous saved run keeps the same selector identity");
            check(history.contains("These marks were saved earlier") && history.contains("<jt-tabs")
                            && history.contains("Performance dashboard") && history.contains("Score Report")
                            && history.contains("slot=\"tab_0\"") && history.contains("slot=\"tab_3\""),
                    "history labels saved marks and provides native result tabs");
            check(ui.resultTabPathsAreSelectorSafe(),
                    "tab content uses CSS selector paths without Windows backslashes or raw run-folder names");
            check(ui.tabHtml(0).contains("Class average") && ui.tabHtml(0).contains("Score distribution")
                            && !ui.tabHtml(0).contains("BATCH SNAPSHOT") && !ui.tabHtml(0).contains("How is the class doing?")
                            && !ui.tabHtml(0).contains("See the overall pattern") && !ui.tabHtml(0).contains("configured pass threshold")
                            && !ui.tabHtml(0).contains("Marks overview"),
                    "the performance dashboard is the first results tab");
            check(!ui.tabHtml(0).contains("Explore a student") && !ui.tabHtml(0).contains("Search students")
                            && !ui.tabHtml(0).contains("Compare students") && !ui.tabHtml(0).contains("Original tester output"),
                    "student exploration and its controls are removed from the class dashboard");
            check(ui.tabHtml(0).contains("Students who scored full marks") && !ui.tabHtml(0).contains("Full mark rate by question")
                            && ui.tabHtml(0).contains("Question averages")
                            && !ui.tabHtml(0).contains("Benchmark attainment")
                            && !ui.tabHtml(0).contains("Student results by question") && !ui.tabHtml(0).contains("Grading issues")
                            && !ui.tabHtml(0).contains("Test outcomes by question"),
                    "the dashboard contains class-level graphs without benchmark attainment or grading issues charts");
            check(ui.tabHtml(0).contains("Minimum score") && ui.tabHtml(0).contains("Maximum score")
                            && ui.tabHtml(0).contains("1 out of 2")
                            && !ui.tabHtml(0).contains("Students graded") && !ui.tabHtml(0).contains("Need review")
                            && !ui.tabHtml(0).contains("Each dot represents one band"),
                    "the dashboard uses the shortened score labels and clear benchmark counts without the removed cards or description");
            check(ui.tabHtml(0).contains("<jt-echarts") && ui.tabHtml(0).contains("Average percentage of each question")
                            && !ui.tabHtml(0).contains("No individual test cases were recorded"),
                    "question averages use saved marks even when individual test cases are absent");
            ui.render("/saved-results");
            check(ui.tabHtml(0).contains("<jt-echarts"), "class charts survive an unrelated page rerun");
            check(ui.tabHtml(1).contains("Marks overview") && !ui.tabHtml(1).contains("AI Review Assistant"),
                    "marks and downloads stay inside the second tab");
            check(ui.tabHtml(1).contains("Expand table") && ui.tabHtml(1).contains("max-height:320px"),
                    "the marks table starts compact with an expand control");
            ui.update("marks-table-size-", true);
            ui.render("/saved-results");
            check(ui.tabHtml(1).contains("Collapse table") && ui.tabHtml(1).contains("max-height:80vh"),
                    "expanding the marks table shows a larger view and a collapse control");
            ui.update("marks-table-size-", true);
            ui.render("/saved-results");
            check(ui.tabHtml(1).contains("Expand table") && ui.tabHtml(1).contains("max-height:320px"),
                    "collapsing restores the compact marks table");
            check(ui.tabHtml(2).contains("No code similarity report is available")
                            && !ui.tabHtml(2).contains("Marks overview"),
                    "the similarity tab has its own missing-report state");
            check(ui.tabHtml(3).contains("AI Review Assistant") && !ui.tabHtml(3).contains("Marks overview"),
                    "AI tools stay inside their own tab");
            checkAiReviewFlow(ui, savedRun, fixture);
            ui.render("/saved-results");
            check(ui.tabHtml(1).contains("Marks overview") && ui.tabHtml(3).contains("AI Review Assistant"),
                    "tab contents remain in their containers after reruns");
            String returned = ui.render(ui.pagePath("Run grading"));
            check(returned.contains("Step 1: Student submissions") && !returned.contains("Marks overview"),
                    "viewing history does not turn old marks into a newly graded session result");
            String backendLog = String.join("\r\n",
                    "Run workspace: " + fixture.resolve("work"),
                    "Arranged submissions: " + fixture.resolve("arranged"),
                    "Arrangement report: " + fixture.resolve("arrangement-report.csv"),
                    "Results saved to " + savedRun,
                    "Diagnostics saved to " + savedRun,
                    "Completed fixture.", "Warning: review Q1 feedback.");
            GradingTask completed = new GradingTask(progress -> new GradingTask.Result(savedRun, backendLog, ""));
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
            while (!completed.done() && System.nanoTime() < deadline) Thread.sleep(10);
            check(completed.done(), "completed job makes its result available to the UI");
            ui.putState("grading-task", completed);
            String completedPage = ui.render(newGrading);
            check(completedPage.contains("Completed batch") && completedPage.contains("Marks overview")
                            && !completedPage.contains("Grading cancelled"),
                    "completed background results are collected into the session and clear obsolete cancellation feedback");
            check(completedPage.contains("Grading complete: 2 students · ")
                            && completedPage.indexOf("Grading complete: ") < completedPage.indexOf("Marks overview"),
                    "a finished batch puts its summary above the results, next to the Run button");
            String displayedBackend = ui.tabHtml(1);
            check(!displayedBackend.contains("Arrangement report:") && displayedBackend.contains("Completed fixture.")
                            && displayedBackend.contains("Warning: review Q1 feedback.")
                            && !displayedBackend.contains("Run workspace:") && !displayedBackend.contains("Arranged submissions:")
                            && !displayedBackend.contains("Results saved to ") && !displayedBackend.contains("Diagnostics saved to "),
                    "backend preview hides report paths and keeps grading messages");
            check(displayedBackend.contains("Download scores.csv") && displayedBackend.contains("Download arrangement-report.csv"),
                    "saved scores and arrangement reports are both available to download");
            check(ui.getState("backend-log").equals(backendLog)
                            && App.backendOutputPreview("Warning: Results saved to an unexpected folder.")
                                    .equals("Warning: Results saved to an unexpected folder."),
                    "preview filtering preserves the original log and does not suppress warnings mentioning a location");
            Files.writeString(savedRun.resolve("scores.csv"),
                    "username,total,max,status,flags\namy,9,10,OK,\nbob,0,10,REVIEW,Compilation failed\n");
            String inconsistent = ui.render(newGrading);
            check(inconsistent.contains("The performance dashboard could not be loaded")
                            && inconsistent.contains("Marks overview") && inconsistent.contains("Download scores.csv"),
                    "inconsistent saved grades show a dashboard error while existing marks and downloads stay available");
        } finally {
            try (var paths = Files.walk(fixture)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private static void checkAiReviewFlow(UiSession ui, Path savedRun, Path fixture) throws Exception {
        check(ui.tabHtml(3).contains("Class review") && ui.tabHtml(3).contains("Student feedback")
                        && !ui.tabHtml(3).contains("Test ideas") && !ui.tabHtml(3).contains("Question to review"),
                "AI review offers only class review and student feedback");
        String modeWidget = ui.internalKey("ai-task");
        String runWidget = ui.internalKey("saved-run-");
        String aiTab = ui.tabPath(3);
        for (int selection : List.of(1, 0, 1, 0)) {
            // A browser keeps addressing the same mounted selectbox during successive interactions.
            ui.updateInternal(modeWidget, selection);
            ui.render("/saved-results");
            check(ui.internalKey("ai-task").equals(modeWidget)
                            && ui.internalKey("saved-run-").equals(runWidget) && ui.tabPath(3).equals(aiTab),
                    "review-type changes retain widget and tab identities on the first and subsequent switches");
            check(ui.widgetHtml("ai-task").contains("index=\"" + selection + "\"")
                            && ui.tabHtml(3).contains("Question to review") == (selection == 1),
                    "rendered review selection agrees immediately with student-question control visibility: "
                            + selection + "; question shown=" + ui.tabHtml(3).contains("Question to review")
                            + "; selector=" + ui.widgetHtml("ai-task"));
            ui.render("/saved-results");
            check(ui.internalKey("ai-task").equals(modeWidget)
                            && ui.widgetHtml("ai-task").contains("index=\"" + selection + "\""),
                    "an unrelated rerender preserves the selected review type and mounted widget");
        }
        checkAiReviewNavigation(ui, savedRun);
        check(ui.buttonDisabled("ai-generate-button"), "AI generation starts disabled without a reviewed preview");
        ui.putState("ai-preview", "Preview fixture for clearing");
        ui.render("/saved-results");
        check(ui.buttonDisabled("ai-generate-button"), "preview text alone cannot authorize generation");
        ui.putState("ai-hash", "a".repeat(64));
        check(ui.render("/saved-results").contains("Clear review") && !ui.buttonDisabled("ai-generate-button"),
                "a valid preview offers generation and a clearly named local reset");
        ui.update("cancel-ai-review", true);
        String cleared = ui.render("/saved-results");
        check(!cleared.contains("Preview fixture for clearing") && ui.buttonDisabled("ai-generate-button")
                        && ui.getState("ai-preview") == null && ui.getState("ai-hash") == null,
                "Clear review removes both the preview and generation authorization");

        // Build a genuine saved artifact from a synthetic response; no provider is called.
        Path report = saveSyntheticAiReport(savedRun, fixture, "First synthetic check");
        String original = Files.readString(report);
        var generatedState = new io.javelit.datastructure.TypedMap(new HashMap<>());
        App.openGeneratedAiReport(savedRun, "Saved AI report: " + report, generatedState);
        check(report.toString().equals(generatedState.getString("ai-active-report"))
                        && !generatedState.containsKey("ai-error"),
                "a generated report opens from the backend's saved path without another provider request");
        try {
            App.openGeneratedAiReport(savedRun, "No saved-path control line", generatedState);
            throw new AssertionError("A missing saved report path was accepted");
        } catch (IOException expected) {
            check(!App.aiErrorTitle(expected.getMessage()).contains("was saved"),
                    "missing backend save confirmation does not claim the report was saved");
        }
        ui.render("/saved-results");
        String initial = ui.tabHtml(3);
        check(initial.contains("Saved AI reports") && initial.contains("synthetic-ui-model")
                        && initial.contains("Class review") && !initial.contains("First synthetic check")
                        && !initial.contains("Download ai-review.txt"),
                "history has readable metadata but does not open or download a report automatically");
        ui.update("ai-open-report", true);
        ui.render("/saved-results");
        String opened = ui.tabHtml(3);
        check(opened.contains("First synthetic check") && opened.contains("Recorded observations (Java)")
                        && opened.contains("Suggested check (AI)") && !opened.contains("Saved AI report:")
                        && !opened.contains("This historical report contains AI-written interpretations")
                        && opened.contains("Clear review"),
                "opening a current report offers Clear review and Java facts without labelling them historical AI interpretations");
        check(opened.split("Download ai-review.txt", -1).length - 1 == 1
                        && report.toString().equals(ui.getState("ai-active-report")),
                "the active report has exactly one download and stores only its path in session state");

        Path second = saveSyntheticAiReport(savedRun, fixture, "Second synthetic check");
        ui.render("/saved-results");
        List<String> reports = SavedRunCatalog.savedAiReports(savedRun);
        ui.update("ai-history-" + savedRun, reports.indexOf(second.toString()));
        ui.render("/saved-results");
        check(ui.tabHtml(3).contains("First synthetic check") && !ui.tabHtml(3).contains("Second synthetic check"),
                "changing the history selection waits for Open before replacing the report");
        ui.update("ai-open-report", true);
        ui.render("/saved-results");
        check(ui.tabHtml(3).contains("Second synthetic check") && !ui.tabHtml(3).contains("First synthetic check")
                        && ui.tabHtml(3).split("Download ai-review.txt", -1).length - 1 == 1,
                "Open replaces the single report viewer and download");

        for (String change : List.of("task", "student", "question", "context")) {
            ui.putState("ai-preview", "Selection-specific preview");
            ui.putState("ai-hash", "b".repeat(64));
            ui.putState("ai-active-report", report.toString());
            ui.putState("ai-error", "Old failure");
            switch (change) {
                case "task" -> ui.update("ai-task", 1);
                case "student" -> ui.update("ai-student-", 1);
                case "question" -> ui.update("ai-question-", 1);
                case "context" -> ui.update("ai-context", "Revised question requirements");
            }
            ui.render("/saved-results");
            if (change.equals("task")) {
                check(ui.tabHtml(3).contains("complete available Java files")
                                && ui.tabHtml(3).contains("Descriptive feedback covers that question only")
                                && ui.tabHtml(3).contains("does not score the student")
                                && ui.tabHtml(3).contains("Question to review") && ui.tabHtml(3).contains("Q2"),
                        "student feedback explains its descriptive, question-specific scope");
            }
            check(ui.getState("ai-preview") == null && ui.getState("ai-hash") == null
                            && ui.getState("ai-active-report") == null && ui.getState("ai-error") == null
                            && ui.buttonDisabled("ai-generate-button"),
                    "changing " + change + " invalidates the preview, active report and stale error");
        }
        ui.update("ai-task", 0);
        ui.render("/saved-results");
        check(!ui.tabHtml(3).contains("Question to review"), "class review hides student question controls");
        ui.putState("ai-error", "Backend failed: Error: AI request too large (HTTP 413).");
        ui.render("/saved-results");
        check(ui.tabHtml(3).contains("Groq rejected this request because it is too large")
                        && ui.tabHtml(3).contains("HTTP 413") && ui.tabHtml(1).contains("Marks overview"),
                "request-size failures show useful guidance and technical details without losing saved marks");
        ui.putState("ai-error", "Backend failed (exit 1): AI provider returned HTTP 400 "
                + "(type: invalid_request_error; code: json_validate_failed). No automatic retry was made.");
        ui.render("/saved-results");
        check(ui.tabHtml(3).contains("Groq could not generate the required report format")
                        && ui.tabHtml(3).contains("Generate AI report once")
                        && ui.tabHtml(3).contains("uses Groq quota")
                        && !ui.tabHtml(3).contains("check the AI connection")
                        && ui.tabHtml(1).contains("Marks overview"),
                "response-format failures identify a manual retry instead of blaming connection or selected inputs");
        check(App.aiErrorTitle("Backend timed out").equals("The AI review could not be completed.")
                        && App.aiErrorGuidance("Backend timed out").contains("Preview AI input"),
                "other AI failures keep the existing general recovery guidance");
        ui.putState("ai-error", "");

        Path outside = Files.createDirectories(fixture.resolve("unrelated-report")).resolve("report.txt");
        Files.writeString(outside, "Unrelated report must never appear");
        ui.putState("ai-active-report", outside.toString());
        ui.render("/saved-results");
        check(!ui.tabHtml(3).contains("Unrelated report must never appear")
                        && !ui.tabHtml(3).contains("Download ai-review.txt"),
                "an active report outside the selected run cannot be viewed or downloaded");
        Files.writeString(report, original + "\nTampered content must never appear");
        try {
            var savedState = new io.javelit.datastructure.TypedMap(new HashMap<>());
            App.openGeneratedAiReport(savedRun, "Saved AI report: " + report, savedState);
            String savedError = savedState.getString("ai-error");
            check(App.aiErrorTitle(savedError).contains("was saved, but could not be opened")
                            && !savedState.containsKey("ai-active-report"),
                    "a failed opening is distinguished from a failed generation after backend save confirmation");
            ui.putState("ai-active-report", "");
            ui.putState("ai-error", savedError);
            ui.render("/saved-results");
            check(ui.tabHtml(3).contains("Restart the application")
                            && ui.tabHtml(3).contains("You do not need to generate again")
                            && ui.tabHtml(3).contains("Saved AI reports")
                            && !ui.tabHtml(3).contains("Tampered content must never appear"),
                    "saved-but-unreadable recovery preserves history and avoids another Groq request");
            ui.update("ai-history-" + savedRun, reports.indexOf(report.toString()));
            ui.render("/saved-results");
            ui.update("ai-open-report", true);
            ui.render("/saved-results");
            check(!ui.tabHtml(3).contains("Tampered content must never appear")
                            && !ui.tabHtml(3).contains("Download ai-review.txt")
                            && ui.tabHtml(3).contains("Unreadable report") && ui.tabHtml(1).contains("Marks overview"),
                    "a corrupt saved report is rejected while grading results remain available");
        } finally {
            Files.writeString(report, original);
        }
        Path studentReport = saveSyntheticAiReport(savedRun, fixture, "Review the compiler diagnostic.",
                ai.AiTask.STUDENT_FEEDBACK, "bob");
        ui.render("/saved-results");
        List<String> studentHistory = SavedRunCatalog.savedAiReports(savedRun);
        ui.update("ai-history-" + savedRun, studentHistory.indexOf(studentReport.toString()));
        ui.render("/saved-results");
        ui.update("ai-open-report", true);
        ui.render("/saved-results");
        String studentPage = ui.tabHtml(3);
        check(studentPage.contains("Feedback (AI)") && studentPage.contains("Review the compiler diagnostic.")
                        && studentPage.contains("Recorded observations (Java)")
                        && !studentPage.contains("Code review — AI estimates") && !studentPage.contains(" / 5"),
                "saved student feedback renders descriptive advice alongside Java observations without ratings");
        String studentDownload = Files.readString(studentReport);
        check(studentPage.split("Download ai-review.txt", -1).length - 1 == 1
                        && studentDownload.contains("Review the compiler diagnostic.")
                        && studentDownload.contains("Feedback (AI)") && !studentDownload.contains(" / 5"),
                "the single report download preserves descriptive feedback without numerical ratings");
        ui.update("cancel-ai-review", true);
        ui.render("/saved-results");
        check(Files.readString(report).equals(original) && Files.isRegularFile(second),
                "clearing the viewer preserves both saved reports unchanged");
    }

    private static Path saveSyntheticAiReport(Path run, Path fixture, String advice) throws Exception {
        return saveSyntheticAiReport(run, fixture, advice, ai.AiTask.CLASS_REVIEW, "");
    }

    private static Path saveSyntheticAiReport(Path run, Path fixture, String advice,
                                             ai.AiTask task, String student) throws Exception {
        Path configFile = Files.writeString(fixture.resolve("ai-test.properties"),
                "ai.api.key.env=AI_UI_TEST_NO_KEY\nai.max.input.characters=18000\n");
        var service = new ai.AiReviewService(config.AppConfig.load(configFile));
        var request = service.preview(run, task, student,
                task == ai.AiTask.STUDENT_FEEDBACK ? "Q1" : "", "Synthetic UI test only");
        var parse = ai.AiReport.class.getDeclaredMethod("parse", String.class, ai.AiRequest.class,
                String.class, String.class);
        parse.setAccessible(true);
        String issueId = "";
        for (var record : new com.fasterxml.jackson.databind.ObjectMapper().readTree(request.evidenceJson()).get("records")) {
            if ((record.path("kind").asText().equals("part_summary")
                    && record.path("status_counts").path("COMPILE_ERROR").asInt() > 0)
                    || (record.path("kind").asText().equals("part_result")
                    && record.path("status").asText().equals("COMPILE_ERROR"))) {
                issueId = record.path("id").asText();
                break;
            }
        }
        if (issueId.isEmpty()) throw new AssertionError("UI fixture needs a part with a compilation error");
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("findings", List.of(Map.of("evidence_ids", List.of(issueId), "next_step", advice)));
        String response = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(fields);
        var report = (ai.AiReport) parse.invoke(null, response, request, "synthetic-ui-model", "Groq");
        return service.save(run, request, report);
    }

    private static void checkSubmissionFolderValidation() throws Exception {
        var archive = new io.javelit.core.JtUploadedFile(
                "demo/submissions/2023-2024-amy.zip", "application/zip", new byte[0]);
        var extracted = new io.javelit.core.JtUploadedFile(
                "demo/arranged/amy/Q1/Main.java", "text/plain", new byte[0]);
        var tester = new io.javelit.core.JtUploadedFile("tests/Q1aTester.java", "text/plain", new byte[0]);
        List<io.javelit.core.JtUploadedFile> parentFolder = List.of(archive, extracted);
        UiSession ui = new UiSession();
        ui.render("/new-grading");
        ui.update("tester-files", List.of(tester));
        ui.render("/new-grading");
        ui.update("submission-files", parentFolder);
        String invalid = ui.render("/new-grading");
        check(ui.gradeButtonDisabled() && invalid.contains("Check the student submissions folder")
                        && invalid.contains("demo/submissions") && invalid.contains("Expand Step 1"),
                "selecting a parent folder identifies the submissions subfolder before grading starts");
        check(ui.getState("grading-task") == null, "upload validation does not launch a grading job");

        ui.putState("backend-log", "previous saved run stays available");
        ui.putState("grading-error", "Ambiguous submissions for the same identity or folder: old failure");
        String retry = ui.render("/new-grading");
        check(ui.buttonDisabled("retry-grading") && retry.contains("one extracted copy per student"),
                "an earlier duplicate-submission failure has specific recovery guidance and cannot retry bad inputs");
        ui.update("run-grading", true);
        ui.render("/new-grading");
        ui.update("retry-grading", true);
        ui.render("/new-grading");
        check(ui.getState("grading-task") == null, "even a submitted disabled action cannot start this invalid batch");

        ui.update("submission-files", List.of(archive));
        String corrected = ui.render("/new-grading");
        check(!ui.gradeButtonDisabled() && !ui.buttonDisabled("retry-grading")
                        && !corrected.contains("Check the student submissions folder")
                        && ui.hasUploadTotal("submission", 1),
                "replacing the parent with the submissions folder removes the warning and enables Run and Retry");
        check(ui.getState("backend-log").equals("previous saved run stays available"),
                "correcting uploads preserves previous results state");
        ui.update("submission-files", List.of(extracted));
        ui.render("/new-grading");
        check(!ui.gradeButtonDisabled(), "one extracted copy per student remains a valid upload");
        check(App.submissionProblem(parentFolder, List.of(new io.javelit.core.JtUploadedFile(
                        "Q2Tester.java", "text/plain", new byte[0]))).isEmpty(),
                "only questions in the selected tester suite identify student directories");

        // The worker also checks before creating its run folder or starting the backend.
        var grade = App.class.getDeclaredMethod("grade", List.class, List.class, boolean.class, GradingTask.Progress.class);
        grade.setAccessible(true);
        boolean rejected = false;
        try {
            grade.invoke(null, parentFolder, List.of(tester), false,
                    (GradingTask.Progress) (message, done, total) -> {
                        throw new AssertionError("Invalid upload reached file preparation: " + message);
                    });
        } catch (java.lang.reflect.InvocationTargetException e) {
            rejected = e.getCause() instanceof IOException
                    && e.getCause().getMessage().contains("demo/submissions");
        }
        check(rejected, "the worker rejects duplicate submissions before preparing any files");
    }

    private static void checkHistoryAcrossHotReload() throws Exception {
        try (var firstLoader = reloadedAppLoader(); var secondLoader = reloadedAppLoader()) {
            Class<?> first = firstLoader.loadClass("App");
            Class<?> second = secondLoader.loadClass("App");
            check(first != second, "hot-reload fixture uses separate definitions of the same App class");
            UiSession ui = new UiSession();
            ui.application = () -> invokeApplication(first);
            ui.render("/new-grading");
            var submission = new io.javelit.core.JtUploadedFile("student/Q1/Main.java", "text/plain", new byte[] {1, 2});
            var tester = new io.javelit.core.JtUploadedFile("Q1Tester.java", "text/plain", new byte[] {3, 4});
            ui.update("submission-files", List.of(submission));
            ui.render("/new-grading");
            ui.update("tester-files", List.of(tester));
            ui.render("/new-grading");
            Object history = ui.getState("grading-history");
            check(history instanceof Map<?, ?>, "session history contains reload-independent data rather than App instances");

            ui.application = () -> invokeApplication(second);
            ui.render("/new-grading");
            check(!ui.gradeButtonDisabled() && ui.hasUploadTotal("submission", 1) && ui.hasUploadTotal("tester", 1),
                    "selected uploads remain usable after App is reloaded by a different class loader");
            check(ui.getState("grading-history") == history, "hot reload preserves the existing selection history");
            ui.update("undo-grading-inputs", true);
            ui.render("/new-grading");
            check(ui.gradeButtonDisabled() && ui.hasUploadTotal("tester", 0) && ui.hasUploadTotal("submission", 1),
                    "history created before hot reload can still restore the previous uploads");
            ui.update("tester-files", List.of(tester));
            ui.render("/new-grading");

            // Simulate an old session containing an application object instead of plain data.
            ui.putState("grading-history", new Object());
            ui.putState("restore-grading-inputs", true);
            ui.putState("backend-log", "keep existing results state");
            ui.render("/new-grading");
            check(ui.getState("grading-history") instanceof Map<?, ?> && !ui.gradeButtonDisabled()
                            && ui.hasUploadTotal("submission", 1) && ui.hasUploadTotal("tester", 1),
                    "an existing session with stale App$InputHistory recovers without losing its selected uploads");
            check(ui.getState("backend-log").equals("keep existing results state"),
                    "recovering legacy history leaves unrelated results state intact");
        }
    }

    private static java.net.URLClassLoader reloadedAppLoader() {
        return reloadedAppLoader(App.class.getClassLoader());
    }

    private static java.net.URLClassLoader reloadedAppLoader(ClassLoader parent) {
        return new java.net.URLClassLoader(new java.net.URL[] {
                App.class.getProtectionDomain().getCodeSource().getLocation()}, parent) {
            @Override
            protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (!name.equals("App") && !name.startsWith("App$")) return super.loadClass(name, resolve);
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) loaded = findClass(name);
                if (resolve) resolveClass(loaded);
                return loaded;
            }
        };
    }

    private static void checkDashboardAcrossHotReload(Path root) throws Exception {
        Path source = Files.createDirectories(root.resolve("source/ui/javelit")).resolve("PerformanceDashboard.java");
        Files.writeString(source, """
                package ui.javelit;
                public final class PerformanceDashboard {
                    public static String styled(String content) { return content; }
                    public static String overview(java.util.List<?> students, double benchmark) { return "old dashboard"; }
                }
                """);
        Path staleClasses = Files.createDirectories(root.resolve("classes"));
        check(javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-encoding", "UTF-8", "-d", staleClasses.toString(), source.toString()) == 0,
                "stale backend fixture compiles without the new charts method");
        var part = new marking.PartResult("Q1", "Q1", "Q1Tester", 10, 7, marking.GradeStatus.PARTIAL,
                List.of(), List.of(), "");
        Path run = new marking.ResultStore(root.resolve("results")).save(new marking.GradingRun(
                "20990101-120000", java.time.LocalDateTime.of(2099, 1, 1, 12, 0), "reload fixture", List.of(
                        new marking.StudentResult("amy", "", List.of(new marking.QuestionResult("Q1", 1, List.of(part))),
                                0, List.of(), List.of()))));
        try (var staleBackend = new java.net.URLClassLoader(new java.net.URL[] {staleClasses.toUri().toURL()},
                App.class.getClassLoader()) {
            @Override
            protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (!name.equals("ui.javelit.PerformanceDashboard")) return super.loadClass(name, resolve);
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) loaded = findClass(name);
                if (resolve) resolveClass(loaded);
                return loaded;
            }
        }) {
            Class<?> oldDashboard = staleBackend.loadClass("ui.javelit.PerformanceDashboard");
            check(Arrays.stream(oldDashboard.getDeclaredMethods()).noneMatch(method -> method.getName().equals("charts")),
                    "shared dependency loader retains an older dashboard API");
            UiSession ui = new UiSession();
            for (int reload = 0; reload < 2; reload++) {
                try (var appLoader = reloadedAppLoader(staleBackend)) {
                    Class<?> application = appLoader.loadClass("App");
                    try {
                        ui.application = () -> invokeApplication(application);
                        ui.render("/new-grading");
                        ui.putState("latest-run", run.toAbsolutePath().normalize().toString());
                        String page = ui.render("/new-grading");
                        check(page.contains("<jt-echarts") && page.contains("Score distribution")
                                        && !page.contains("old dashboard"),
                                "charts render after reload despite a cached backend without charts(): " + reload);
                        check(appLoader.loadClass("App$PerformanceDashboard").getClassLoader() == appLoader,
                                "dashboard presentation reloads with App rather than using the shared backend loader");
                    } finally {
                        var stop = application.getDeclaredMethod("stopDownloads");
                        stop.setAccessible(true);
                        stop.invoke(null);
                    }
                }
            }
        }
    }

    private static void invokeApplication(Class<?> application) {
        try {
            application.getMethod("main", String[].class).invoke(null, (Object) new String[0]);
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException failure) throw failure;
            if (e.getCause() instanceof Error failure) throw failure;
            throw new IllegalStateException(e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void checkAiReviewNavigation(UiSession ui, Path savedRun) throws Exception {
        // Both pages can display the same run, but each page owns its review-type selector.
        Object previousLatestRun = ui.getState("latest-run");
        try {
            ui.update("ai-task", 1);
            ui.render("/saved-results");
            check(ui.widgetHtml("ai-task").contains("index=\"1\"")
                            && ui.tabHtml(3).contains("Question to review"),
                    "saved results starts navigation with student feedback selected");
            String savedModeWidget = ui.internalKey("ai-task");

            ui.putState("latest-run", savedRun.toString());
            ui.render("/new-grading");
            check(ui.widgetHtml("ai-task").contains("index=\"0\"")
                            && !ui.tabHtml(3).contains("Question to review"),
                    "a newly visited grading page immediately shows its own class-review selection and controls");
            check(!ui.internalKey("ai-task").equals(savedModeWidget),
                    "review-type widgets have separate identities on different pages");

            ui.render("/saved-results");
            check(ui.widgetHtml("ai-task").contains("index=\"1\"")
                            && ui.tabHtml(3).contains("Question to review"),
                    "returning to saved results immediately restores matching student selection and question controls");
            ui.update("ai-task", 0);
            ui.render("/saved-results");
        } finally {
            if (previousLatestRun == null) ui.removeState("latest-run");
            else ui.putState("latest-run", previousLatestRun);
        }
    }

    private static final class UiSession {
        Runnable application = () -> App.main(new String[0]);
        final String session = "frontend-navigation-" + java.util.UUID.randomUUID();
        final Class<?> manager = Class.forName("io.javelit.core.StateManager");
        final Class<?> renderer = Class.forName("io.javelit.core.StateManager$RenderServer");
        final Class<?> urlContext = Class.forName("io.javelit.core.UrlContext");
        final java.lang.reflect.Method begin = manager.getDeclaredMethod("beginExecution", String.class, renderer);
        final java.lang.reflect.Method end = manager.getDeclaredMethod("endExecution");
        final java.lang.reflect.Method setUrl = manager.getDeclaredMethod("setUrlContext", String.class, urlContext);
        final java.lang.reflect.Method update = manager.getDeclaredMethod("handleComponentUpdate", String.class, String.class, Object.class);
        List<io.javelit.core.JtComponent<?>> components = new java.util.ArrayList<>();
        Map<String, String> contentByContainer = new LinkedHashMap<>();
        String html;

        UiSession() throws Exception {
            for (var method : List.of(begin, end, setUrl, update)) method.setAccessible(true);
        }

        String render(String route) throws Exception {
            return render(route, 0);
        }

        boolean hasUploadTotal(String kind, int count) {
            return html.replace("&lt;", "<").replace("&gt;", ">")
                    .contains("Total " + kind + " files selected: <strong>" + count + "</strong>");
        }

        private String render(String route, int reruns) throws Exception {
            if (reruns > 5) throw new AssertionError("Page did not settle after rerunning");
            var constructor = urlContext.getDeclaredConstructor(String.class, Map.class);
            constructor.setAccessible(true);
            setUrl.invoke(null, session, constructor.newInstance(route, Map.of()));
            Object server = java.lang.reflect.Proxy.newProxyInstance(renderer.getClassLoader(), new Class<?>[] {renderer},
                    (proxy, method, arguments) -> null);
            begin.invoke(null, session, server);
            boolean rerun = false;
            try {
                application.run();
            } catch (RuntimeException e) {
                if (!e.getClass().getSimpleName().equals("BreakAndReloadAppException")) throw e;
                rerun = true;
            } finally {
                end.invoke(null);
            }
            if (rerun) return render(route, reruns + 1);
            var executions = manager.getDeclaredField("LAST_EXECUTIONS");
            executions.setAccessible(true);
            Object execution = ((Map<?, ?>) executions.get(null)).get(session);
            var containers = execution.getClass().getDeclaredField("containerToComponents");
            containers.setAccessible(true);
            components.clear();
            contentByContainer.clear();
            StringBuilder result = new StringBuilder();
            var render = io.javelit.core.JtComponent.class.getDeclaredMethod("render");
            render.setAccessible(true);
            for (var entry : ((Map<?, ?>) containers.get(execution)).entrySet()) {
                StringBuilder content = new StringBuilder();
                for (Object value : ((Map<?, ?>) entry.getValue()).values()) {
                    var component = (io.javelit.core.JtComponent<?>) value;
                    components.add(component);
                    content.append(render.invoke(component));
                }
                contentByContainer.put(((io.javelit.core.JtContainer) entry.getKey()).frontendDataContainerField(), content.toString());
                result.append(content);
            }
            html = result.toString();
            return html;
        }

        void update(String keyPart, Object value) throws Exception {
            updateInternal(internalKey(keyPart), value);
        }

        void updateInternal(String internalKey, Object value) throws Exception {
            update.invoke(null, session, internalKey, value);
        }

        String internalKey(String keyPart) throws Exception {
            return widget(keyPart).getInternalKey();
        }

        String widgetHtml(String keyPart) throws Exception {
            var render = io.javelit.core.JtComponent.class.getDeclaredMethod("render");
            render.setAccessible(true);
            return (String) render.invoke(widget(keyPart));
        }

        private io.javelit.core.JtComponent<?> widget(String keyPart) throws Exception {
            var userKey = io.javelit.core.JtComponent.class.getDeclaredMethod("getUserKey");
            userKey.setAccessible(true);
            // Prefer an exact widget key so ai-context does not match its enclosing ai-context-panel.
            for (boolean exact : List.of(true, false)) {
                for (var component : components) {
                    String key = (String) userKey.invoke(component);
                    if (key != null && (exact ? key.equals(keyPart) || key.endsWith("/" + keyPart) : key.contains(keyPart))) {
                        return component;
                    }
                }
            }
            throw new AssertionError("Widget not rendered: " + keyPart);
        }

        @SuppressWarnings("unchecked")
        void putState(String key, Object value) throws Exception {
            userState().put(key, value);
        }

        Object getState(String key) throws Exception {
            return userState().get(key);
        }

        void removeState(String key) throws Exception {
            userState().remove(key);
        }

        @SuppressWarnings("unchecked")
        private Map<String, Object> userState() throws Exception {
            var sessions = manager.getDeclaredField("SESSIONS");
            sessions.setAccessible(true);
            Object internal = ((Map<?, ?>) sessions.get(null)).get(session);
            var userState = internal.getClass().getDeclaredField("userState");
            userState.setAccessible(true);
            return (Map<String, Object>) userState.get(internal);
        }

        String pagePath(String title) throws Exception {
            var navigation = (io.javelit.core.NavigationComponent) components.stream()
                    .filter(c -> c instanceof io.javelit.core.NavigationComponent).findFirst().orElseThrow();
            var pages = new com.fasterxml.jackson.databind.ObjectMapper().readTree(navigation.getPagesJson());
            for (var page : pages) {
                if (page.path("title").asText().equals(title)) return page.path("urlPath").asText();
            }
            throw new AssertionError("Sidebar page not found: " + title);
        }

        String tabHtml(int index) throws Exception {
            String prefix = tabPath(index);
            StringBuilder result = new StringBuilder();
            contentByContainer.forEach((path, content) -> {
                if (path.equals(prefix) || path.startsWith(prefix + ",")) result.append(content);
            });
            return result.toString();
        }

        String tabPath(int index) throws Exception {
            var component = components.stream().filter(c -> c instanceof io.javelit.components.layout.TabsComponent)
                    .findFirst().orElseThrow();
            var value = io.javelit.core.JtComponent.class.getDeclaredField("currentValue");
            value.setAccessible(true);
            var tabs = (io.javelit.components.layout.TabsComponent.Tabs) value.get(component);
            return tabs.tab(index).frontendDataContainerField();
        }

        boolean resultTabPathsAreSelectorSafe() throws Exception {
            for (int index = 0; index < 4; index++) {
                String path = tabPath(index);
                if (path.contains("\\") || path.contains("\"") || path.contains("\n") || path.contains("\r")
                        || path.contains("frontend, test-")) return false;
            }
            return true;
        }

        boolean gradeButtonDisabled() throws Exception {
            var button = components.stream().filter(c -> c instanceof io.javelit.components.input.ButtonComponent)
                    .findFirst().orElseThrow();
            var disabled = button.getClass().getDeclaredField("disabled");
            disabled.setAccessible(true);
            return (boolean) disabled.get(button);
        }

        boolean buttonDisabled(String key) throws Exception {
            var userKey = io.javelit.core.JtComponent.class.getDeclaredMethod("getUserKey");
            userKey.setAccessible(true);
            for (var component : components) {
                String actualKey = (String) userKey.invoke(component);
                if (component instanceof io.javelit.components.input.ButtonComponent
                        && actualKey != null && (key.equals(actualKey) || actualKey.endsWith("/" + key))) {
                    var disabled = component.getClass().getDeclaredField("disabled");
                    disabled.setAccessible(true);
                    return (boolean) disabled.get(component);
                }
            }
            throw new AssertionError("Button not rendered: " + key);
        }
    }

    // Exercise the bundled framework's state restoration and actual rendered index, not just label mapping.
    private static void checkSelectboxReruns() throws Exception {
        Class<?> manager = Class.forName("io.javelit.core.StateManager");
        Class<?> renderer = Class.forName("io.javelit.core.StateManager$RenderServer");
        var begin = manager.getDeclaredMethod("beginExecution", String.class, renderer);
        var end = manager.getDeclaredMethod("endExecution");
        var update = manager.getDeclaredMethod("handleComponentUpdate", String.class, String.class, Object.class);
        for (var method : List.of(begin, end, update)) {
            method.setAccessible(true);
        }
        Object server = java.lang.reflect.Proxy.newProxyInstance(renderer.getClassLoader(), new Class<?>[] {renderer},
                (proxy, method, arguments) -> null);
        String session = "frontend-selectbox-" + java.util.UUID.randomUUID();
        Class<?> urlContext = Class.forName("io.javelit.core.UrlContext");
        var setUrl = manager.getDeclaredMethod("setUrlContext", String.class, urlContext);
        var context = urlContext.getDeclaredConstructor(String.class, Map.class);
        setUrl.setAccessible(true);
        context.setAccessible(true);
        setUrl.invoke(null, session, context.newInstance("/saved-results", Map.of()));
        List<String> options = ai.AiTask.available().stream().map(ai.AiTask::label).toList();
        String componentKey;
        begin.invoke(null, session, server);
        try {
            var component = App.statefulSelectbox("Review type", options, "ai-task").build();
            check(component.use().equals("Class review"), "review selector starts with the visible class option");
            componentKey = component.getInternalKey();
        } finally {
            end.invoke(null);
        }
        for (int selection : List.of(1, 0, 1)) {
            update.invoke(null, session, componentKey, selection);
            for (int rerun = 0; rerun < 2; rerun++) {
                begin.invoke(null, session, server);
                try {
                    var component = App.statefulSelectbox("Review type", options, "ai-task").build();
                    String actual = component.use();
                    var render = component.getClass().getDeclaredMethod("render");
                    render.setAccessible(true);
                    String html = (String) render.invoke(component);
                    check(actual.equals(options.get(selection)) && html.contains("index=\"" + selection + "\""),
                            "review mode and rendered selection agree after a selection or unrelated widget rerun: "
                                    + selection + "/" + rerun + " returned " + actual + ": " + html);
                    check(component.getInternalKey().equals(componentKey),
                            "changing only the selected index preserves the browser's widget identity");
                } finally {
                    end.invoke(null);
                }
            }
        }
        String previousOptionsKey = componentKey;
        for (List<String> changedOptions : List.of(List.of("Student feedback", "Class review"),
                List.of("Class review"), options)) {
            begin.invoke(null, session, server);
            try {
                var component = App.statefulSelectbox("Review type", changedOptions, "ai-task").build();
                String actual = component.use();
                check(changedOptions.contains(actual), "removed options cannot revive a stale selected value");
                check(!component.getInternalKey().equals(previousOptionsKey),
                        "changed option order or membership creates a new identity for index-based browser events");
                if (changedOptions.equals(options)) {
                    check(actual.equals("Class review"), "restoring options does not revive a removed previous selection");
                }
                previousOptionsKey = component.getInternalKey();
            } finally {
                end.invoke(null);
            }
        }
    }

    private static void checkPlagiarismReports(Path root, HttpClient client, ReportDownloads downloads) throws Exception {
        Path first = Files.createDirectories(root.resolve("plagiarism-first"));
        Path second = Files.createDirectories(root.resolve("plagiarism-second"));
        Files.writeString(first.resolve("index.html"), "<a href='pair-1.html'>first report</a>");
        Files.writeString(first.resolve("pair-1.html"), "first comparison");
        Files.writeString(first.resolve("private.txt"), "must not be served");
        Files.writeString(second.resolve("index.html"), "second report");
        String link = downloads.reportLink(first);
        URI uri = URI.create(link.substring(link.indexOf("href='") + 6, link.indexOf("' target=")));
        String other = downloads.reportLink(second);
        check(!link.equals(other) && client.send(HttpRequest.newBuilder(uri).GET().build(),
                        HttpResponse.BodyHandlers.ofString()).body().contains("first report"),
                "opening another report does not replace an existing report link");
        check(client.send(HttpRequest.newBuilder(uri.resolve("pair-1.html")).GET().build(),
                        HttpResponse.BodyHandlers.ofString()).body().equals("first comparison"),
                "relative comparison links stay inside their report token");
        check(client.send(HttpRequest.newBuilder(uri.resolve("private.txt")).GET().build(),
                        HttpResponse.BodyHandlers.ofString()).statusCode() == 404,
                "report routes expose only generated report filenames");
        check(client.send(HttpRequest.newBuilder(uri.resolve("../index.html")).GET().build(),
                        HttpResponse.BodyHandlers.ofString()).statusCode() == 404,
                "parent-path report requests cannot escape their report token");
        check(App.reportFolder("Report: old\nReport: " + first + "\n").equals(first),
                "plagiarism report selection uses the final backend marker");
        String pairs = "question,student_a,student_b,similarity,overlap,flagged\n"
                + "Q1,amy,bob,95%,90%,true\nQ1,amy,zoe,5%,2%,false\n";
        check(App.flaggedPairsTable(pairs).rowCount() == 1
                        && App.flaggedPairsTable(pairs).stringColumn("Student B").get(0).equals("bob"),
                "the plagiarism summary only presents pairs above the configured threshold");
        check(App.flaggedPairsTable("question,student_a,student_b,similarity,overlap,flagged\n").rowCount() == 0,
                "an empty comparison report renders without inventing flagged pairs");
    }

    private static void checkSavedReportDownloads(Path root, HttpClient client, ReportDownloads downloads) throws Exception {
        Path run = fixtureRun(root.resolve("generated-scores-one"));
        String original = "\uFEFFusername,total\r\n\"amy, tan\",18.5\r\n";
        Path file = Files.writeString(run.resolve("scores.csv"), original, StandardCharsets.UTF_8);
        ReportFiles.Report scores = ReportFiles.scores(run);
        check(scores.available() && scores.filename().equals("scores.csv") && scores.content().equals(original),
                "saved scores retain their original CSV content and filename");
        String link = downloads.fileLink(scores);
        URI uri = URI.create(link.substring(link.indexOf("href='") + 6, link.indexOf("'>Download")));
        var response = client.send(HttpRequest.newBuilder(uri).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        check(response.statusCode() == 200 && Arrays.equals(response.body(), Files.readAllBytes(file))
                        && response.headers().firstValue("Content-Disposition").orElse("").contains("scores.csv"),
                "scores download preserves exact UTF-8 bytes, BOM, quoting and filename");
        byte[] arrangement = "student,issue,action\r\n\"amy, tan\",folder name,renamed\r\n".getBytes(StandardCharsets.UTF_8);
        Files.write(run.resolve("arrangement-report.csv"), arrangement);
        String arrangementLink = downloads.fileLink(run.resolve("arrangement-report.csv"), "arrangement-report.csv", false);
        URI arrangementUri = URI.create(arrangementLink.substring(arrangementLink.indexOf("href='") + 6,
                arrangementLink.indexOf("'>Download")));
        var arrangementResponse = client.send(HttpRequest.newBuilder(arrangementUri).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        check(arrangementResponse.statusCode() == 200 && Arrays.equals(arrangementResponse.body(), arrangement)
                        && arrangementResponse.headers().firstValue("Content-Disposition").orElse("").contains("arrangement-report.csv"),
                "arrangement download streams the saved run's original CSV bytes with its filename");
        Path otherRun = fixtureRun(root.resolve("generated-scores-two"));
        String otherContent = "username,total\r\nbob,7\r\n";
        Files.writeString(otherRun.resolve("scores.csv"), otherContent);
        check(ReportFiles.scores(otherRun).content().equals(otherContent) && scores.content().equals(original),
                "changing runs does not replace an earlier score preview");
        byte[] large = ("username,total\n" + "amy,9\n".repeat(400000)).getBytes(StandardCharsets.UTF_8);
        Files.write(file, large);
        ReportFiles.Report oversized = ReportFiles.scores(run);
        check(oversized.available() && !oversized.previewAvailable() && oversized.previewNotice().contains("2 MiB"),
                "large scores remain downloadable with a bounded preview");
        String largeLink = downloads.fileLink(oversized);
        URI largeUri = URI.create(largeLink.substring(largeLink.indexOf("href='") + 6, largeLink.indexOf("'>Download")));
        var largeResponse = client.send(HttpRequest.newBuilder(largeUri).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        check(largeResponse.statusCode() == 200 && Arrays.equals(largeResponse.body(), large),
                "scores download streams the complete report above the preview limit");
    }

    private static void checkLegacyScoreDownloads(Path root, HttpClient client, ReportDownloads downloads) throws Exception {
        List<String> sources = List.of(
                "\uFEFFusername,section,Q1 total,penalty,total,max,percent,status,flags\r\n"
                        + "\"amy, tan\",G1,9.5,0,9.5,10,95.0,REVIEW,\"First line\r\nSecond \"\"quoted\"\" line\"\r\n"
                        + "'@bob,G2,8,0.5,7.5,10,75.0,REVIEW,'=formula guard\r\n",
                "OrgDefinedId,Username,Last Name,First Name,Email,Calculated Final Grade Numerator,"
                        + "Calculated Final Grade Denominator,section,Q1 total,penalty,status,flags\n"
                        + "id-1,#amy.tan.2025,\"Tan, Jr.\",Amy,amy@example.invalid,9.5,10,G1,9.5,0,OK,\n");
        for (int example = 0; example < sources.size(); example++) {
            Path run = fixtureRun(root.resolve("legacy-score-download-" + example));
            String source = sources.get(example);
            Path scores = run.resolve("scores.csv");
            Files.writeString(scores, source, StandardCharsets.UTF_8);
            ui.javelit.ReportFiles.Report report = ReportFiles.scores(run);
            check(report.available(), "historical score download is available for schema " + example);
            List<List<String>> originalRows = csv.CsvCodec.parse(source);
            List<List<String>> downloadedRows = csv.CsvCodec.parse(report.content());
            int section = originalRows.get(0).indexOf("section");
            List<List<String>> expected = new java.util.ArrayList<>();
            for (List<String> row : originalRows) {
                List<String> withoutSection = new java.util.ArrayList<>(row);
                withoutSection.remove(section);
                expected.add(withoutSection);
            }
            check(downloadedRows.equals(expected),
                    "historical score export removes only section and preserves every identity, mark and quoted flag: "
                            + example);
            check(Files.readString(scores, StandardCharsets.UTF_8).equals(source),
                    "historical scores remain unchanged on disk for schema " + example);
            String link = downloads.fileLink(report);
            URI uri = URI.create(link.substring(link.indexOf("href='") + 6, link.indexOf("'>Download")));
            var response = client.send(HttpRequest.newBuilder(uri).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            check(response.statusCode() == 200 && response.body().equals(report.content()),
                    "historical scores download serves the section-free export for schema " + example);
        }
        Path malformedRun = fixtureRun(root.resolve("malformed-legacy-score-download"));
        for (String row : List.of("\"amy,G1,10", "a\"my,G1,10", "\"amy\"extra,G1,10")) {
            String malformed = "username,section,total\n" + row + "\n";
            Files.writeString(malformedRun.resolve("scores.csv"), malformed);
            ui.javelit.ReportFiles.Report report = ReportFiles.scores(malformedRun);
            check(!report.available() && report.error().contains("malformed CSV") && report.content().isEmpty(),
                    "malformed score quoting is rejected before creating a changed download");
        }
    }

    private static void checkMissingScores(Path root) throws Exception {
        Path run = Files.createDirectory(root.resolve("missing-scores"));
        ReportFiles.Report missing = ReportFiles.scores(run);
        check(!missing.available() && missing.content().isEmpty() && missing.error().contains("Expected scores.csv"),
                "missing scores are unavailable even without run metadata");
        Path file = Files.createDirectory(run.resolve("scores.csv"));
        check(!ReportFiles.scores(run).available(), "a directory is not offered as a scores download");
        Files.delete(file);
        Files.writeString(file, "username,total\namy,10\n");
        check(ReportFiles.scores(run).available(), "score previews do not depend on removed supporting-report metadata");
    }

    private static Path fixtureRun(Path path) throws IOException {
        Files.createDirectories(path);
        Files.writeString(path.resolve("run.properties"),
                "run.id=fixture\nstorage.version=6\nstorage.state=complete\nparts.count=0\ntests.count=0\n");
        Files.writeString(path.resolve("scores.csv"), "username,total\namy,10\n");
        return path.toAbsolutePath().normalize();
    }

    private static void check(boolean value, String description) {
        if (!value) {
            throw new AssertionError(description);
        }
        checks++;
    }
}

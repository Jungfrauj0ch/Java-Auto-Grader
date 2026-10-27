import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Comparator;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** AI-assisted with Codex: verifies the frontend's saved-run and explicit AI-request boundaries. */
public final class FrontendStateTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("frontend-ai-test-");
        try {
            Path config = Files.writeString(root.resolve("app.properties"), "results.dir=custom-results\n");
            check(App.savedRuns(root, config, "").isEmpty(), "new workspace has a clean empty saved-run state");
            Path saved = fixtureRun(root.resolve("custom-results").resolve("20261020-110000"));
            Path upload = fixtureRun(root.resolve("output/ui-runs/run-local/results/20261020-120000"));
            Path ignored = fixtureRun(root.resolve("custom-results/.staging-incomplete"));
            Files.createDirectories(root.resolve("custom-results/incomplete"));
            List<String> runs = App.savedRuns(root, config, upload.toString());
            check(runs.size() == 2 && runs.get(0).equals(upload.toString()) && runs.contains(saved.toString()),
                    "current upload and configured completed runs are available exactly once");
            check(!runs.contains(ignored.toString()), "staging directories are never offered as completed runs");
            check(App.savedRuns(root, config, "").contains(upload.toString()),
                    "previous frontend results remain discoverable after a new session");

            String csv = "username,section,total\n\"amy, tan\",G1,10\n\"<script>alert(1)</script>\",G2,8\n";
            check(App.studentNames(csv).equals(List.of("<script>alert(1)</script>", "amy, tan")),
                    "student selector uses CSV parsing and preserves exact usernames");
            check(App.studentNames("other,total\nx,1\n").isEmpty(), "missing username column produces no student selection");
            check(App.studentNames("username,total\n\"'@amy\",1\n\"''amy\",2\n\"'-bob\",3\n")
                    .equals(List.of("'amy", "-bob", "@amy")),
                    "formula-guarded CSV usernames are decoded to the exact saved-run identifiers");
            checkScoreSchemas();
            checkSelectboxReruns();
            checkNavigationAndUploads();
            String report = "<img src=x onerror=alert(1)>\nprivate student's feedback";
            String link = App.downloadLink(report, "ai-review.txt", "text/plain");
            check(!link.contains("<img") && link.contains("/download/"), "report text is not embedded as HTML");
            URI uri = URI.create(link.substring(link.indexOf("href='") + 6, link.indexOf("'>Download")));
            var client = HttpClient.newHttpClient();
            var download = client.send(HttpRequest.newBuilder(uri).GET().build(), HttpResponse.BodyHandlers.ofString());
            check(download.statusCode() == 200 && download.body().equals(report),
                    "download contains the exact report");
            check(download.headers().firstValue("Content-Disposition").orElse("").contains("ai-review.txt")
                    && download.headers().firstValue("Cache-Control").orElse("").equals("no-store"),
                    "download has filename and is not cached");
            String second = App.downloadLink("another session", "ai-review.txt", "text/plain");
            check(!link.equals(second)
                    && client.send(HttpRequest.newBuilder(uri).GET().build(), HttpResponse.BodyHandlers.ofString())
                            .body().equals(report),
                    "downloads contain their own content rather than shared latest-report state");
            URI absent = uri.resolve("/download/00000000-0000-0000-0000-000000000000");
            check(client.send(HttpRequest.newBuilder(absent).GET().build(), HttpResponse.BodyHandlers.ofString())
                    .statusCode() == 404, "unknown download tokens expose no content");
            checkGeneratedCsvReports(root, client);
            checkLegacyScoreDownloads(root, client);
            checkMissingReportMetadata(root);
            checkPlagiarismReports(root, client);

            String scope = App.selectionKey(saved, "student", "amy", "context");
            check(!scope.equals(App.selectionKey(upload, "student", "amy", "context"))
                    && !scope.equals(App.selectionKey(saved, "class", "amy", "context"))
                    && !scope.equals(App.selectionKey(saved, "student", "bob", "context"))
                    && !scope.equals(App.selectionKey(saved, "student", "amy", "changed")),
                    "run, mode, student and context changes invalidate the reviewed preview");
            Path context = root.resolve("context file.txt");
            List<String> preview = App.aiArguments(saved, "class", "", context, null);
            check(!preview.contains("--generate") && !preview.contains("--preview-hash"),
                    "preview command cannot generate or send an AI request");
            String hash = "a".repeat(64);
            List<String> generate = App.aiArguments(saved, "student", "amy tan", context, hash);
            check(generate.contains("--generate") && generate.contains("--preview-hash")
                    && generate.contains(hash) && generate.contains("--student=amy tan") && generate.contains(context.toString()),
                    "generation carries exact reviewed hash and structured arguments with spaces");
            check(App.aiArguments(saved, "student", "-amy", context, null).contains("--student=-amy"),
                    "leading-dash usernames use an unambiguous CLI option value");
            check(App.lineValue("Input hash: malicious\nInput hash: " + hash + "\n", "Input hash: ").equals(hash),
                    "backend final hash marker takes precedence over preview text");

            Path reports = saved.getParent().resolve(".ai-reviews").resolve(saved.getFileName());
            Path reportFile = Files.createDirectories(reports.resolve("20261020-130000")).resolve("report.txt");
            Files.writeString(reportFile, report);
            Files.createDirectories(reports.resolve("incomplete"));
            Files.writeString(Files.createDirectories(reports.resolve(".pending-incomplete")).resolve("report.txt"), "partial");
            check(App.savedAiReports(saved).equals(List.of(reportFile.toString())),
                    "history offers complete report files for the selected saved run");
            check(App.savedAiReports(upload).isEmpty(), "other runs do not inherit this run's reports");
            check(App.readBounded(reportFile).equals(report), "saved report reopens unchanged");
            Path tooLarge = root.resolve("too-large.txt");
            Files.write(tooLarge, new byte[2 * 1024 * 1024 + 1]);
            boolean rejected = false;
            try {
                App.readBounded(tooLarge);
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

    private static void checkScoreSchemas() {
        String course = "\uFEFFOrgDefinedId,Username,Last Name,First Name,Email,Calculated Final Grade Numerator,"
                + "Calculated Final Grade Denominator,Q1 total,penalty,status,flags\n"
                + "id-1,#amy.tan.2025,,Amy,amy@example.invalid,9,10,9,0,REVIEW,\"<script>bad</script>\nReview manually\"\n"
                + "id-2,#zoe.lim.2025,,Zoe,zoe@example.invalid,10,10,10,0,OK,\n";
        check(App.studentNames(course).equals(List.of("amy.tan.2025", "zoe.lim.2025")),
                "course-format scores with BOM remove the export-only # prefix for AI selection");
        check(App.studentNames("username,total\n#actual-user,1\n").equals(List.of("#actual-user")),
                "legacy saved usernames preserve a literal leading #");
        String rendered = App.scoresTable(course);
        check(rendered.contains("Calculated Final Grade Numerator") && rendered.contains("Amy")
                        && rendered.contains("amy@example.invalid") && rendered.contains("Q1 total")
                        && !rendered.contains("missing a required column") && !rendered.contains(">section<"),
                "course scores render student identity and marks without a section column");
        check(!rendered.contains("<script>") && rendered.contains("&lt;script&gt;")
                        && rendered.contains("<br>Review manually") && rendered.contains("#fecaca"),
                "new score columns retain escaping, multiline flags and review highlights");
        String legacy = "username,section,Q1 total,penalty,total,max,percent,status,flags\n"
                + "amy,G1,9,0,9,10,90.0,OK,\n";
        String legacyRendered = App.scoresTable(legacy);
        check(legacyRendered.contains("percent") && legacyRendered.contains(">amy<")
                        && !legacyRendered.contains("missing a required column")
                        && !legacyRendered.contains(">section<") && !legacyRendered.contains(">G1<"),
                "previous saved scores retain marks and percentage without displaying saved section assignments");
        String oldCourse = course.replace("Denominator,Q1 total", "Denominator,section,Q1 total")
                .replace(",9,10,9,0,REVIEW,", ",9,10,G1,9,0,REVIEW,")
                .replace(",10,10,10,0,OK,", ",10,10,G2,10,0,OK,");
        check(App.scoresTable(oldCourse).equals(rendered),
                "historical course scores ignore their section field and render the same identity and marks");
        check(App.studentNames(course).stream().allMatch(student ->
                        App.aiArguments(Path.of("saved"), "student", student, Path.of("context.txt"), null)
                                .contains("--student=" + student)),
                "course-format usernames form exact backend AI selection arguments");
    }

    // Render the real pages and update their actual Javelit widgets, without running student code.
    private static void checkNavigationAndUploads() throws Exception {
        Path output = Files.createDirectories(Path.of("output/ui-runs"));
        Path fixture = Files.createTempDirectory(output, "frontend navigation, test-");
        try {
            Path savedRun = fixtureRun(fixture.resolve("results/20990101-000000"));
            UiSession ui = new UiSession();
            String home = ui.render("/");
            check(home.contains("No batch has been graded in this session") && !home.contains("Marks overview"),
                    "startup stays empty even when a completed historical run is present on disk");
            check(home.contains("Past gradings") && !home.contains("How to use") && ui.gradeButtonDisabled(),
                    "sidebar exposes grading and history without the removed help page");
            String newGrading = ui.pagePath("New grading");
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
            check(ui.render("/saved-results").contains("Saved grading run"), "saved results is a separate navigable page");
            ui.render(ui.pagePath("New grading"));
            check(!ui.gradeButtonDisabled(),
                    "uploaded folders survive a trip to another sidebar page");
            ui.update("submission-files", List.of());
            check(ui.render(newGrading).contains("Choose the student submissions folder") && ui.gradeButtonDisabled(),
                    "removing uploaded submissions clears cached files and disables grading");

            ui.render("/saved-results");
            List<String> saved = App.savedRuns(Path.of("").toAbsolutePath(),
                    Path.of("app/backend/config/app.properties"), "");
            ui.update("saved-run-", saved.indexOf(savedRun.toString()));
            String history = ui.render("/saved-results");
            check(history.contains("Viewing saved marks from run") && history.contains("<jt-tabs")
                            && history.contains("slot=\"tab_0\"") && history.contains("slot=\"tab_2\""),
                    "history labels saved marks and provides native result tabs");
            check(ui.resultTabPathsAreSelectorSafe(),
                    "tab content uses CSS selector paths without Windows backslashes or raw run-folder names");
            check(ui.tabHtml(0).contains("Marks overview") && !ui.tabHtml(0).contains("AI Review Assistant"),
                    "marks and downloads stay inside the first tab");
            check(ui.tabHtml(1).contains("No code similarity report is available")
                            && !ui.tabHtml(1).contains("Marks overview"),
                    "the similarity tab has its own missing-report state");
            check(ui.tabHtml(2).contains("AI Review Assistant") && !ui.tabHtml(2).contains("Marks overview"),
                    "AI tools stay inside their own tab");
            ui.render("/saved-results");
            check(ui.tabHtml(0).contains("Marks overview") && ui.tabHtml(2).contains("AI Review Assistant"),
                    "tab contents remain in their containers after reruns");
            String returned = ui.render(ui.pagePath("New grading"));
            check(returned.contains("Student Submissions") && !returned.contains("Marks overview"),
                    "viewing history does not turn old marks into a newly graded session result");
        } finally {
            try (var paths = Files.walk(fixture)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private static final class UiSession {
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
                App.main(new String[0]);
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
            var userKey = io.javelit.core.JtComponent.class.getDeclaredMethod("getUserKey");
            userKey.setAccessible(true);
            for (var component : components) {
                String key = (String) userKey.invoke(component);
                if (key != null && key.contains(keyPart)) {
                    update.invoke(null, session, component.getInternalKey(), value);
                    return;
                }
            }
            throw new AssertionError("Widget not rendered: " + keyPart);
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
            for (int index = 0; index < 3; index++) {
                String path = tabPath(index);
                if (path.contains("\\") || path.contains("\"") || path.contains("\n") || path.contains("\r")
                        || path.contains("frontend navigation, test-")) return false;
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
        List<String> options = List.of("Class review", "Student feedback", "Test ideas");
        String componentKey;
        begin.invoke(null, session, server);
        try {
            var component = App.statefulSelectbox("Review type", options, "ai-task").build();
            check(component.use().equals("Class review"), "review selector starts with the visible class option");
            componentKey = component.getInternalKey();
        } finally {
            end.invoke(null);
        }
        for (int selection : List.of(1, 2, 0)) {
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
                    componentKey = component.getInternalKey();
                } finally {
                    end.invoke(null);
                }
            }
        }
    }

    private static void checkPlagiarismReports(Path root, HttpClient client) throws Exception {
        Path first = Files.createDirectories(root.resolve("plagiarism-first"));
        Path second = Files.createDirectories(root.resolve("plagiarism-second"));
        Files.writeString(first.resolve("index.html"), "<a href='pair-1.html'>first report</a>");
        Files.writeString(first.resolve("pair-1.html"), "first comparison");
        Files.writeString(first.resolve("private.txt"), "must not be served");
        Files.writeString(second.resolve("index.html"), "second report");
        String link = App.reportLink(first);
        URI uri = URI.create(link.substring(link.indexOf("href='") + 6, link.indexOf("' target=")));
        String other = App.reportLink(second);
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

    // AI-assisted with Codex: saved reports must download unchanged, including CSV formatting and partial-run gaps.
    private static void checkGeneratedCsvReports(Path root, HttpClient client) throws Exception {
        Path run = fixtureRun(root.resolve("generated-reports-one"));
        Map<String, String> originals = new LinkedHashMap<>();
        originals.put("scores.csv", "\uFEFFusername,total\r\namy,18.5\r\n");
        originals.put("diagnostics.csv", "username,message\r\namy,\"Missing file, checked twice\"\r\n");
        originals.put("parts.csv", "username,part,notes\namy,Q1a,\"café 测试\"\n");
        originals.put("tests.csv", "username,test,output\r\namy,example,\"first line\r\nsecond \"\"quoted\"\" line\"\r\n");
        originals.put("arrangement-report.csv", "username,source,status\namy,\"folder, with comma/Main.java\",COPIED\n");
        for (Map.Entry<String, String> original : originals.entrySet()) {
            Files.writeString(run.resolve(original.getKey()), original.getValue(), StandardCharsets.UTF_8);
        }

        List<ui.javelit.ReportFiles.Report> reports = App.generatedCsvReports(run);
        check(reports.stream().map(ui.javelit.ReportFiles.Report::filename).toList().equals(List.copyOf(originals.keySet())),
                "generated report downloads include all five files with scores first");
        for (ui.javelit.ReportFiles.Report report : reports) {
            byte[] expected = Files.readAllBytes(run.resolve(report.filename()));
            check(report.available() && report.error().isEmpty()
                            && Arrays.equals(report.content().getBytes(StandardCharsets.UTF_8), expected),
                    report.filename() + " preserves the saved UTF-8 CSV without rewriting formatting");
            String link = App.reportDownloadLink(report);
            URI uri = URI.create(link.substring(link.indexOf("href='") + 6, link.indexOf("'>Download")));
            var response = client.send(HttpRequest.newBuilder(uri).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            check(response.statusCode() == 200 && Arrays.equals(response.body(), expected)
                            && response.headers().firstValue("Content-Disposition").orElse("")
                                    .contains(report.filename()),
                    report.filename() + " downloads its exact saved bytes with the correct filename");
        }

        Path otherRun = fixtureRun(root.resolve("generated-reports-two"));
        String otherScores = "username,total\r\nbob,7\r\n";
        Files.writeString(otherRun.resolve("scores.csv"), otherScores, StandardCharsets.UTF_8);
        ui.javelit.ReportFiles.Report other = reportNamed(App.generatedCsvReports(otherRun), "scores.csv");
        check(other.available() && other.content().equals(otherScores)
                        && reportNamed(reports, "scores.csv").content().equals(originals.get("scores.csv")),
                "changing the selected run reads that run's scores without replacing previous report content");

        Files.delete(run.resolve("diagnostics.csv"));
        Files.write(run.resolve("tests.csv"), new byte[2 * 1024 * 1024 + 1]);
        Files.delete(run.resolve("parts.csv"));
        Files.createDirectory(run.resolve("parts.csv"));
        List<ui.javelit.ReportFiles.Report> partial = App.generatedCsvReports(run);
        for (String filename : List.of("diagnostics.csv", "parts.csv")) {
            ui.javelit.ReportFiles.Report unavailable = reportNamed(partial, filename);
            check(!unavailable.available() && !unavailable.error().isBlank()
                            && (unavailable.content() == null || unavailable.content().isEmpty()),
                    filename + " is reported unavailable rather than offered as a fabricated empty CSV");
        }
        var large = reportNamed(partial, "tests.csv");
        check(large.available() && !large.previewAvailable() && large.previewNotice().contains("2 MiB"),
                "a large report remains downloadable while its preview is bounded");
        String largeLink = App.reportDownloadLink(large);
        URI largeUri = URI.create(largeLink.substring(largeLink.indexOf("href='") + 6, largeLink.indexOf("'>Download")));
        var largeResponse = client.send(HttpRequest.newBuilder(largeUri).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        check(largeResponse.statusCode() == 200 && largeResponse.body().length == 2 * 1024 * 1024 + 1,
                "the frontend downloads a complete report above the preview limit");
        check(List.of("scores.csv", "arrangement-report.csv").stream().allMatch(filename -> {
            ui.javelit.ReportFiles.Report available = reportNamed(partial, filename);
            return available.available() && available.content().equals(originals.get(filename));
        }), "missing, unreadable and oversized reports do not hide the other saved CSV downloads");
    }

    private static ui.javelit.ReportFiles.Report reportNamed(List<ui.javelit.ReportFiles.Report> reports, String filename) {
        return reports.stream().filter(report -> report.filename().equals(filename)).findFirst().orElseThrow();
    }

    private static void checkLegacyScoreDownloads(Path root, HttpClient client) throws Exception {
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
            ui.javelit.ReportFiles.Report report = reportNamed(App.generatedCsvReports(run), "scores.csv");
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
            String link = App.reportDownloadLink(report);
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
            ui.javelit.ReportFiles.Report report = reportNamed(App.generatedCsvReports(malformedRun), "scores.csv");
            check(!report.available() && report.error().contains("malformed CSV") && report.content().isEmpty(),
                    "malformed score quoting is rejected before creating a changed download");
        }
    }

    private static void checkMissingReportMetadata(Path root) throws Exception {
        Path versionTwo = fixtureRun(root.resolve("reports-version-two"));
        Path versionThree = fixtureRun(root.resolve("reports-version-three"));
        Files.writeString(versionTwo.resolve("run.properties"), "storage.version=2\n");
        Files.writeString(versionThree.resolve("run.properties"), "storage.version=3\n");
        List<ui.javelit.ReportFiles.Report> older = App.generatedCsvReports(versionTwo);
        List<ui.javelit.ReportFiles.Report> current = App.generatedCsvReports(versionThree);
        check(reportNamed(older, "diagnostics.csv").error().contains("not recorded")
                        && reportNamed(current, "diagnostics.csv").error().contains("Expected report is missing"),
                "missing diagnostics distinguishes older runs from an incomplete current run");
        check(List.of(older, current).stream().allMatch(reports ->
                        reportNamed(reports, "tests.csv").error().contains("Expected report is missing")),
                "both version two and version three require their individual test report");

        Files.writeString(versionThree.resolve("run.properties"),
                "storage.version=3\narrangement.report=arrangement-report.csv\n");
        check(reportNamed(current, "arrangement-report.csv").error().contains("not recorded")
                        && reportNamed(App.generatedCsvReports(versionThree), "arrangement-report.csv")
                                .error().contains("Expected report is missing"),
                "an optional arrangement report becomes required when the run declares it");

        Files.writeString(versionThree.resolve("run.properties"), "storage.version=99\n");
        Files.delete(versionTwo.resolve("run.properties"));
        check(reportNamed(App.generatedCsvReports(versionThree), "diagnostics.csv").error().contains("not recognised")
                        && reportNamed(App.generatedCsvReports(versionTwo), "diagnostics.csv").error()
                                .contains("metadata could not be read"),
                "unknown or unreadable metadata does not claim that a missing report was intentionally omitted");

        Path oversizedScores = fixtureRun(root.resolve("reports-oversized-scores"));
        for (String filename : List.of("diagnostics.csv", "parts.csv", "tests.csv", "arrangement-report.csv")) {
            Files.writeString(oversizedScores.resolve(filename), "username,value\namy,example\n");
        }
        Files.write(oversizedScores.resolve("scores.csv"), new byte[2 * 1024 * 1024 + 1]);
        List<ui.javelit.ReportFiles.Report> reports = App.generatedCsvReports(oversizedScores);
        check(reportNamed(reports, "scores.csv").available()
                        && !reportNamed(reports, "scores.csv").previewAvailable()
                        && reportNamed(reports, "scores.csv").previewNotice().contains("2 MiB")
                        && reports.stream().filter(report -> !report.filename().equals("scores.csv"))
                                .allMatch(ui.javelit.ReportFiles.Report::available),
                "large scores remain downloadable and leave all supporting reports available");
    }

    private static Path fixtureRun(Path path) throws IOException {
        Files.createDirectories(path);
        Files.writeString(path.resolve("run.properties"), "run.id=fixture\n");
        Files.writeString(path.resolve("scores.csv"), "username,total\namy,10\n");
        Files.writeString(path.resolve("parts.csv"), "fixture\n");
        return path.toAbsolutePath().normalize();
    }

    private static void check(boolean value, String description) {
        if (!value) {
            throw new AssertionError(description);
        }
        checks++;
    }
}

package ui.web;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import analytics.ClassAnalytics;
import analytics.Statistics;
import analytics.StudentStanding;
import grading.GradingRun;
import grading.PartResult;
import grading.QuestionResult;
import grading.ResultStore;
import grading.StudentResult;
import rbac.AccessDeniedException;
import rbac.AccessPolicy;
import rbac.AccessScope;
import rbac.Permission;
import rbac.User;
import report.diagnostics.DiagnosticEntry;
import report.diagnostics.DiagnosticsFormatter;
import report.diagnostics.RunDiagnostics;
import report.scoresheet.ExportPreview;
import report.scoresheet.ScoresheetExporter;
import report.scoresheet.ScoresheetTemplate;

/**
 * Saved runs: listing, class results, analytics, one student's detail, the signed-in student's
 * own results, diagnostics and exports. Every response is built from
 * {@link AccessPolicy#scope(User, GradingRun)}: students outside the user's sections (and, for
 * section-limited staff, students the roster left Unassigned) never reach a response, an
 * analysis or an export.
 */
final class RunEndpoints {

    private static final int HARDEST_TESTS = 5;
    /** Most changes, warnings or conflicts listed in a scoresheet preview; the counts are always complete. */
    private static final int PREVIEW_LIMIT = 200;

    private final WebContext ctx;
    private final AccessPolicy policy;

    RunEndpoints(WebContext ctx) {
        this.ctx = ctx;
        this.policy = ctx.policy;
    }

    void register(ApiRouter router) {
        router.route("GET", "runs", this::runs);
        router.route("GET", "runs/latest", this::latest);
        router.route("GET", "runs/{runId}", this::run);
        router.route("GET", "runs/{runId}/analytics", this::analytics);
        router.route("GET", "runs/{runId}/students/{username}", this::student);
        router.route("GET", "runs/{runId}/students/{username}/raw/{part}", this::rawOutput);
        router.route("GET", "runs/{runId}/diagnostics", this::diagnostics);
        router.route("GET", "runs/{runId}/diagnostics/{index}", this::diagnosticDetails);
        router.route("GET", "runs/{runId}/export/marks.csv", this::exportMarks);
        router.route("GET", "runs/{runId}/export/scoresheet", this::scoresheetPreview);
        router.route("POST", "runs/{runId}/export/scoresheet", this::exportScoresheet);
        router.route("GET", "me/results", this::ownResults);
    }

    // ------------------------------------------------------------------ lists

    private Reply runs(ApiRequest request) throws IOException {
        return Reply.json(Json.obj().put("runs", visibleRuns(request.user())));
    }

    /** Not in API.md: the first entry of {@code GET /api/runs}, or 404 when there is none. */
    private Reply latest(ApiRequest request) throws IOException {
        List<Json.Obj> runs = visibleRuns(request.user());
        if (runs.isEmpty()) {
            throw ApiException.notFound("There are no saved runs yet.");
        }
        return Reply.json(runs.get(0));
    }

    /** Run summaries the user may list, newest first; a student only sees runs that contain them. */
    private List<Json.Obj> visibleRuns(User user) throws IOException {
        policy.require(user, Permission.VIEW_RUNS);
        AccessScope scope = policy.scopeOf(user);
        List<Json.Obj> list = new ArrayList<>();
        for (GradingRun summary : ctx.catalog.summaries()) {
            GradingRun scoped = policy.scope(user, summary);
            if (scope.selfOnly() && scoped.students().isEmpty()) {
                continue;
            }
            List<String> sections = scope.selfOnly() ? scoped.sections() : policy.visibleSections(user, summary);
            list.add(Json.obj()
                    .put("runId", summary.runId())
                    .put("createdAt", summary.createdAt())
                    .put("students", scoped.students().size())
                    .put("sections", sections)
                    .put("source", scope.allSections() ? summary.source() : null)
                    .put("latest", list.isEmpty()));
        }
        return list;
    }

    // ------------------------------------------------------------ one run

    private Reply run(ApiRequest request) throws IOException {
        User user = request.user();
        policy.require(user, Permission.VIEW_CLASS_RESULTS);
        GradingRun run = loadRun(request);
        GradingRun scoped = policy.scope(user, run);
        List<Json.Obj> questions = new ArrayList<>();
        List<Json.Obj> parts = new ArrayList<>();
        if (!scoped.students().isEmpty()) {
            StudentResult first = scoped.students().get(0);
            for (QuestionResult question : first.questions()) {
                questions.add(Json.obj().put("name", question.question()).put("maxMarks", question.maxMarks()));
                for (PartResult part : question.parts()) {
                    parts.add(Json.obj().put("name", part.part()).put("question", part.question())
                            .put("maxMarks", part.maxMarks()));
                }
            }
        }
        return Reply.json(Json.obj()
                .put("runId", run.runId())
                .put("createdAt", run.createdAt())
                .put("questions", questions)
                .put("parts", parts)
                .put("sections", policy.visibleSections(user, run))
                .put("students", scoped.students().stream().map(JsonViews::studentRow).toList()));
    }

    private Reply analytics(ApiRequest request) throws IOException {
        User user = request.user();
        policy.require(user, Permission.VIEW_ANALYTICS);
        GradingRun run = loadRun(request);
        String section = sectionFilter(request, user, run);
        // ClassAnalytics.sections() covers every student passed in, so only scoped students go in.
        GradingRun scoped = policy.scope(user, run);
        ClassAnalytics analysis = ClassAnalytics.compute(scoped.students(), section, ctx.grader.analytics());

        List<Json.Obj> atRisk = new ArrayList<>();
        for (StudentStanding standing : analysis.atRisk()) {
            StudentResult s = standing.student();
            atRisk.add(Json.obj().put("username", s.username()).put("section", s.section())
                    .put("total", s.total()).put("percent", s.percent()));
        }
        List<Json.Obj> sections = new ArrayList<>();
        for (Map.Entry<String, Statistics> entry : analysis.sections().entrySet()) {
            if (policy.sectionAllowed(user, entry.getKey())) {
                Statistics stats = entry.getValue();
                sections.add(Json.obj().put("section", entry.getKey()).put("count", stats.count())
                        .put("mean", stats.mean()).put("median", stats.median()).put("stdDev", stats.stdDev()));
            }
        }
        return Reply.json(Json.obj()
                .put("section", section)
                .put("students", analysis.size())
                .put("maxTotal", analysis.maxTotal())
                .put("passPercent", analysis.settings().passPercent())
                .put("passRate", analysis.passRate())
                .put("totals", JsonViews.stats(analysis.totals()))
                .put("percents", JsonViews.stats(analysis.percents()))
                .put("histogram", JsonViews.histogram(analysis.histogram()))
                .put("questions", analysis.questions().stream().map(JsonViews::item).toList())
                .put("parts", analysis.parts().stream().map(JsonViews::item).toList())
                .put("hardestTests", analysis.hardestTestCases(HARDEST_TESTS).stream().map(JsonViews::testCaseStat).toList())
                .put("atRisk", atRisk)
                .put("sections", sections)
                .put("statusTotals", JsonViews.statusCounts(analysis.statusTotals())));
    }

    private Reply student(ApiRequest request) throws IOException {
        User user = request.user();
        String username = request.param("username");
        boolean classView = policy.can(user, Permission.VIEW_CLASS_RESULTS);
        boolean ownView = policy.can(user, Permission.VIEW_OWN_RESULT) && AccessPolicy.isSameStudent(username, user.username());
        if (!classView && !ownView) {
            if (policy.can(user, Permission.VIEW_OWN_RESULT)) {
                throw new AccessDeniedException(null, "You can only open your own results.");
            }
            policy.require(user, Permission.VIEW_CLASS_RESULTS);
        }
        StudentResult student = visibleStudent(user, loadRun(request), username);
        return Reply.json(JsonViews.studentDetail(student, policy.can(user, Permission.VIEW_TEST_DETAILS)));
    }

    private Reply rawOutput(ApiRequest request) throws IOException {
        User user = request.user();
        policy.require(user, Permission.VIEW_TEST_DETAILS);
        StudentResult student = visibleStudent(user, loadRun(request), request.param("username"));
        String name = request.param("part");
        PartResult part = student.parts().stream().filter(p -> p.part().equalsIgnoreCase(name)).findFirst()
                .orElseThrow(() -> ApiException.notFound("No sub-question with that name for this student."));
        return Reply.json(Json.obj().put("part", part.part()).put("testerName", part.testerName())
                .put("rawOutput", part.rawOutput()));
    }

    /** The signed-in student's rows in every run, with class aggregates only (no other student's data). */
    private Reply ownResults(ApiRequest request) throws IOException {
        User user = request.user();
        policy.require(user, Permission.VIEW_OWN_RESULT);
        boolean details = policy.can(user, Permission.VIEW_TEST_DETAILS);
        List<Json.Obj> results = new ArrayList<>();
        for (GradingRun summary : ctx.catalog.summaries()) {
            if (summary.students().stream().noneMatch(s -> AccessPolicy.isSameStudent(s.username(), user.username()))) {
                continue;
            }
            Optional<GradingRun> run = ctx.catalog.run(summary.runId());
            if (run.isEmpty()) {
                continue;
            }
            Optional<StudentResult> own = run.get().students().stream()
                    .filter(s -> AccessPolicy.isSameStudent(s.username(), user.username()))
                    .filter(s -> policy.canSeeStudent(user, s))
                    .findFirst();
            if (own.isEmpty()) {
                continue;
            }
            Statistics percents = Statistics.of(run.get().students().stream().mapToDouble(StudentResult::percent).toArray());
            results.add(Json.obj()
                    .put("runId", summary.runId())
                    .put("createdAt", summary.createdAt())
                    .put("student", JsonViews.studentDetail(own.get(), details))
                    .put("class", Json.obj()
                            .put("students", percents.count())
                            .put("meanPercent", percents.mean())
                            .put("medianPercent", percents.median())));
        }
        return Reply.json(Json.obj().put("results", results));
    }

    // ------------------------------------------------------------ diagnostics

    private Reply diagnostics(ApiRequest request) throws IOException {
        User user = request.user();
        policy.require(user, Permission.VIEW_DIAGNOSTICS);
        GradingRun run = loadRun(request);
        RunDiagnostics report = scopedDiagnostics(user, run);
        Map<String, Object> severities = new LinkedHashMap<>();
        for (DiagnosticEntry.Severity severity : List.of(DiagnosticEntry.Severity.ERROR,
                DiagnosticEntry.Severity.WARNING, DiagnosticEntry.Severity.INFO)) {
            severities.put(severity.name(), report.severityCounts().getOrDefault(severity, 0L));
        }
        List<Json.Obj> entries = new ArrayList<>();
        for (int i = 0; i < report.entries().size(); i++) {
            entries.add(JsonViews.diagnosticEntry(i + 1, report.entries().get(i)));
        }
        return Reply.json(Json.obj()
                .put("available", report.coverage() != RunDiagnostics.Coverage.UNAVAILABLE)
                .put("outcome", report.outcome().name())
                .put("coverage", report.coverage().name())
                .put("summary", DiagnosticsFormatter.summary(report))
                .put("severityCounts", severities)
                .put("codeCounts", report.codeCounts())
                .put("entries", entries));
    }

    private Reply diagnosticDetails(ApiRequest request) throws IOException {
        User user = request.user();
        policy.require(user, Permission.VIEW_DIAGNOSTIC_EVIDENCE);
        GradingRun run = loadRun(request);
        List<DiagnosticEntry> entries = scopedDiagnostics(user, run).entries();
        String text = request.param("index");
        int index = text.matches("[1-9]\\d{0,8}") ? Integer.parseInt(text) : 0;
        if (index < 1 || index > entries.size()) {
            throw ApiException.notFound("No diagnostic record with that number.");
        }
        return Reply.json(Json.obj().put("index", index)
                .put("details", DiagnosticsFormatter.entryDetails(entries.get(index - 1))));
    }

    /** The saved diagnostics cut down to the user's students (run-level records only for every-section users). */
    private RunDiagnostics scopedDiagnostics(User user, GradingRun run) throws IOException {
        RunDiagnostics report = ctx.catalog.diagnostics(run.runId())
                .orElseThrow(() -> ApiException.notFound("No saved run with that id."));
        return policy.scope(user, report, policy.scope(user, run));
    }

    // ---------------------------------------------------------------- exports

    private Reply exportMarks(ApiRequest request) throws IOException {
        User user = request.user();
        policy.require(user, Permission.EXPORT_MARKS);
        GradingRun run = loadRun(request);
        String section = sectionFilter(request, user, run);
        GradingRun scoped = policy.scope(user, run);
        List<StudentResult> students = scoped.students().stream()
                .filter(s -> section == null || s.section().equalsIgnoreCase(section)).toList();
        GradingRun export = new GradingRun(run.runId(), run.createdAt(), run.source(), students);

        Path temp = Files.createTempDirectory("autograder-web-export-");
        byte[] csv;
        try {
            Path file = temp.resolve("marks.csv");
            new ResultStore(temp).writeScores(export, file);
            csv = Files.readAllBytes(file);
        } finally {
            deleteTree(temp);
        }
        String target = run.runId() + (section == null ? "" : " section " + section);
        ctx.audit.record(user.username(), "export.marks", target, students.size() + " students");
        String name = "marks-" + run.runId() + (section == null ? "" : "-" + safeName(section)) + ".csv";
        return Reply.file("text/csv; charset=utf-8", name, csv);
    }

    /**
     * What a course scoresheet export of this run would do: the template rows it matches, the
     * blank marks it would fill in, and its warnings and conflicts (the same reconciliation as
     * the download, the CLI's --check and the GUI's Preview). A missing or unreadable template is
     * described in {@code problem} rather than refused, so the dashboard can explain how to fix it.
     */
    private Reply scoresheetPreview(ApiRequest request) throws IOException {
        User user = request.user();
        requireCourseExport(user);
        GradingRun run = loadRun(request);
        CourseTemplate course = courseTemplate();
        Json.Obj body = Json.obj().put("runId", run.runId()).put("template", course.fileName());
        if (course.template() == null) {
            return Reply.json(body.put("problem", course.problem()).put("canExport", false));
        }
        ExportPreview preview = new ScoresheetExporter().preview(policy.scope(user, run), course.template());
        List<Json.Obj> changes = new ArrayList<>();
        for (ExportPreview.Change change : preview.changes().subList(0, Math.min(PREVIEW_LIMIT, preview.changes().size()))) {
            changes.add(Json.obj()
                    .put("row", change.rowNumber())
                    .put("username", HttpIO.printable(change.username(), 200))
                    .put("before", HttpIO.printable(change.before(), 200))
                    .put("after", change.after()));
        }
        return Reply.json(body
                .put("problem", null)
                .put("rows", preview.rowCount())
                .put("matched", preview.matchedCount())
                .put("changeCount", preview.changes().size())
                .put("changes", changes)
                .put("warningCount", preview.warnings().size())
                .put("warnings", previewLines(preview.warnings()))
                .put("conflictCount", preview.conflicts().size())
                .put("conflicts", previewLines(preview.conflicts()))
                .put("canExport", preview.canExport()));
    }

    /**
     * Fills the configured course scoresheet template from a run and returns it as a download.
     * 409 when no template is configured or the template does not reconcile with the run.
     */
    private Reply exportScoresheet(ApiRequest request) throws IOException {
        User user = request.user();
        requireCourseExport(user);
        request.allowOnly(Set.of());
        GradingRun run = loadRun(request);
        Path folder = ctx.catalog.folder(run.runId())
                .orElseThrow(() -> ApiException.notFound("No saved run with that id."));
        CourseTemplate course = courseTemplate();
        if (course.template() == null) {
            throw ApiException.conflict(course.problem());
        }
        ScoresheetExporter exporter = new ScoresheetExporter();
        ExportPreview preview = exporter.preview(policy.scope(user, run), course.template());
        if (!preview.canExport()) {
            String reason = preview.conflicts().isEmpty() ? "no student in the template matched this run"
                    : preview.conflicts().get(0) + (preview.conflicts().size() > 1
                            ? " (and " + (preview.conflicts().size() - 1) + " more)" : "");
            ctx.audit.record(user.username(), "export.scoresheet", run.runId(), "blocked");
            throw ApiException.conflict("The scoresheet cannot be exported: " + HttpIO.printable(reason, 300));
        }
        Path temp = Files.createTempDirectory("autograder-web-scoresheet-");
        byte[] csv;
        try {
            Path file = temp.resolve("course.csv");
            exporter.write(preview, file, List.of(ctx.store.root(), folder), false);
            csv = Files.readAllBytes(file);
        } finally {
            deleteTree(temp);
        }
        ctx.audit.record(user.username(), "export.scoresheet", run.runId(), preview.matchedCount() + " matched");
        return Reply.file("text/csv; charset=utf-8", "course-scoresheet-" + run.runId() + ".csv", csv);
    }

    /** The course export needs EXPORT_COURSE_SCORESHEET and every section, because the sheet covers the whole course. */
    private void requireCourseExport(User user) {
        policy.require(user, Permission.EXPORT_COURSE_SCORESHEET);
        if (!policy.scopeOf(user).allSections()) {
            throw new AccessDeniedException(Permission.EXPORT_COURSE_SCORESHEET,
                    "The course scoresheet covers every section, so only users with access to all sections can export it.");
        }
    }

    /** The configured template, or why there is none: exactly one of {@code template} and {@code problem} is set. */
    private record CourseTemplate(ScoresheetTemplate template, String fileName, String problem) {
    }

    /** Reads {@code scoresheet.template} afresh, so edits to the template apply to the next preview. */
    private CourseTemplate courseTemplate() {
        String configured = ctx.config.optional("scoresheet.template", "").trim();
        if (configured.isEmpty()) {
            return new CourseTemplate(null, null, "No course scoresheet template is configured. Set scoresheet.template "
                    + "in the config file to the course's eight-column CSV, then restart the dashboard.");
        }
        Path path;
        try {
            path = Path.of(configured);
        } catch (InvalidPathException e) {
            return new CourseTemplate(null, null, "The configured scoresheet.template is not a valid file path.");
        }
        String fileName = path.getFileName() == null ? configured : path.getFileName().toString();
        try {
            return new CourseTemplate(ScoresheetTemplate.load(path), fileName, null);
        } catch (NoSuchFileException e) {
            return new CourseTemplate(null, fileName, "The course scoresheet template " + fileName + " was not found.");
        } catch (IOException e) {
            return new CourseTemplate(null, fileName, "The course scoresheet template could not be read: "
                    + HttpIO.printable(e.getMessage(), 300));
        }
    }

    /** The first {@value #PREVIEW_LIMIT} messages, one printable line each; the full count is sent alongside. */
    private static List<String> previewLines(List<String> lines) {
        return lines.stream().limit(PREVIEW_LIMIT).map(line -> HttpIO.printable(line, 300)).toList();
    }

    // ---------------------------------------------------------------- helpers

    private GradingRun loadRun(ApiRequest request) throws IOException {
        return ctx.catalog.run(request.param("runId"))
                .orElseThrow(() -> ApiException.notFound("No saved run with that id."));
    }

    /**
     * The {@code ?section=} filter in its saved spelling, or null for none. A section outside the
     * user's scope is refused (403); one in scope but absent from the run is a 404, never a silent
     * empty result.
     */
    private String sectionFilter(ApiRequest request, User user, GradingRun run) {
        String section = request.query("section");
        if (section == null || section.isBlank()) {
            return null;
        }
        String wanted = section.trim();
        policy.requireSection(user, wanted);
        return policy.visibleSections(user, run).stream().filter(s -> s.equalsIgnoreCase(wanted)).findFirst()
                .orElseThrow(() -> ApiException.notFound("No students from that section in this run."));
    }

    /** A student row the user may open; 404 when the run has no such student, 403 when out of scope. */
    private StudentResult visibleStudent(User user, GradingRun run, String username) {
        StudentResult student = run.students().stream().filter(s -> s.username().equalsIgnoreCase(username))
                .findFirst().orElse(null);
        if (student == null) {
            throw ApiException.notFound("No student with that username in this run.");
        }
        if (!policy.canSeeStudent(user, student)) {
            throw new AccessDeniedException(null, "That student is outside your sections.");
        }
        return student;
    }

    private static String safeName(String text) {
        return text.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static void deleteTree(Path root) {
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException e) {
            System.err.println("Could not remove temporary export files in " + root + ": " + e.getMessage());
        }
    }
}

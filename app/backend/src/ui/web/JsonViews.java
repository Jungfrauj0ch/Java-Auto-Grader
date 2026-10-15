package ui.web;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import analytics.Histogram;
import analytics.ItemAnalytics;
import analytics.Statistics;
import analytics.TestCaseStat;
import grading.GradeStatus;
import grading.PartResult;
import grading.QuestionResult;
import grading.StudentResult;
import grading.TestCaseResult;
import rbac.AuditLog;
import rbac.CourseSection;
import rbac.Role;
import rbac.User;
import report.diagnostics.DiagnosticEntry;

/**
 * JSON shapes from {@code app/web/API.md}. Each method builds exactly the documented fields and
 * nothing else, so adding a field to a model class never leaks it to the browser by accident.
 * Strings that came from student code (test descriptions, expected/actual values, remarks,
 * flags) are passed through as data; the JSON writer escapes them and the browser must render
 * them as text.
 */
final class JsonViews {

    private JsonViews() {
    }

    /** UserView. Never includes password hashes. */
    static Json.Obj user(User user) {
        return Json.obj()
                .put("username", user.username())
                .put("displayName", user.displayName())
                .put("role", user.role().name())
                .put("roleLabel", user.role().label())
                .put("allSections", user.allSections())
                .put("sections", sorted(user.sections()))
                .put("active", user.active());
    }

    static Json.Obj role(Role role) {
        return Json.obj().put("name", role.name()).put("label", role.label());
    }

    static Json.Obj section(CourseSection section) {
        return Json.obj().put("id", section.id()).put("title", section.title()).put("course", section.course());
    }

    /** StatsView (analytics.Statistics). Unavailable values (empty sets) are null. */
    static Json.Obj stats(Statistics stats) {
        return Json.obj()
                .put("count", stats.count())
                .put("mean", stats.mean())
                .put("median", stats.median())
                .put("min", stats.min())
                .put("max", stats.max())
                .put("stdDev", stats.stdDev())
                .put("q1", stats.q1())
                .put("q3", stats.q3())
                .put("iqr", stats.iqr())
                .put("skewness", stats.skewness())
                .put("modes", stats.modes());
    }

    /** HistogramView: one entry per bin of percentages. */
    static Json.Obj histogram(Histogram histogram) {
        List<Json.Obj> bins = new ArrayList<>();
        for (int i = 0; i < histogram.bins(); i++) {
            bins.add(Json.obj()
                    .put("label", histogram.label(i))
                    .put("start", histogram.binStart(i))
                    .put("end", histogram.binEnd(i))
                    .put("count", histogram.count(i))
                    .put("expected", histogram.expected(i)));
        }
        return Json.obj()
                .put("bins", bins)
                .put("total", histogram.total())
                .put("maxCount", histogram.maxCount())
                .put("maxExpected", histogram.maxExpected());
    }

    static Json.Obj testCaseStat(TestCaseStat stat) {
        return Json.obj()
                .put("part", stat.part())
                .put("number", stat.number())
                .put("label", stat.label())
                .put("description", stat.description())
                .put("attempts", stat.attempts())
                .put("passed", stat.passed())
                .put("passRate", stat.passRate());
    }

    /** ItemView for a question or sub-question. */
    static Json.Obj item(ItemAnalytics item) {
        List<Json.Obj> tests = item.testCases().stream().map(JsonViews::testCaseStat).toList();
        return Json.obj()
                .put("name", item.name())
                .put("question", item.question())
                .put("isPart", item.isPart())
                .put("maxMarks", item.maxMarks())
                .put("mean", item.stats().mean())
                .put("median", item.stats().median())
                .put("stdDev", item.stats().stdDev())
                .put("facility", item.facility())
                .put("difficulty", item.difficulty())
                .put("discrimination", item.discrimination())
                .put("discriminationQuality", item.discriminationQuality())
                .put("fullMarksRate", item.fullMarksRate())
                .put("zeroRate", item.zeroRate())
                .put("statusCounts", statusCounts(item.statusCounts()))
                .put("testCases", tests);
    }

    /** Counts for every grade status, in {@link GradeStatus#values()} order, zero when absent. */
    static Map<String, Object> statusCounts(Map<GradeStatus, Integer> counts) {
        Map<String, Object> ordered = new LinkedHashMap<>();
        for (GradeStatus status : GradeStatus.values()) {
            Integer n = counts.get(status);
            ordered.put(status.name(), n == null ? 0 : n);
        }
        return ordered;
    }

    /** StudentRow for the class table. */
    static Json.Obj studentRow(StudentResult student) {
        Map<String, Object> questions = new LinkedHashMap<>();
        for (QuestionResult question : student.questions()) {
            questions.put(question.question(), question.awarded());
        }
        return Json.obj()
                .put("username", student.username())
                .put("section", student.section())
                .put("total", student.total())
                .put("maxTotal", student.maxTotal())
                .put("percent", student.percent())
                .put("penalty", student.penalty())
                .put("needsReview", student.needsReview())
                .put("flagCount", student.flags().size())
                .put("questions", questions);
    }

    /**
     * StudentDetail. Expected and actual values and the raw-output marker are included only when
     * {@code testDetails} is true (VIEW_TEST_DETAILS); otherwise they would reveal the answer key.
     */
    static Json.Obj studentDetail(StudentResult student, boolean testDetails) {
        List<Json.Obj> questions = new ArrayList<>();
        for (QuestionResult question : student.questions()) {
            List<Json.Obj> parts = new ArrayList<>();
            for (PartResult part : question.parts()) {
                parts.add(part(part, testDetails));
            }
            questions.add(Json.obj()
                    .put("question", question.question())
                    .put("weight", question.weight())
                    .put("awarded", question.awarded())
                    .put("maxMarks", question.maxMarks())
                    .put("parts", parts));
        }
        return Json.obj()
                .put("username", student.username())
                .put("section", student.section())
                .put("total", student.total())
                .put("maxTotal", student.maxTotal())
                .put("percent", student.percent())
                .put("penalty", student.penalty())
                .put("penaltyReasons", student.penaltyReasons())
                .put("flags", student.flags())
                .put("canViewTestDetails", testDetails)
                .put("questions", questions);
    }

    private static Json.Obj part(PartResult part, boolean testDetails) {
        List<Json.Obj> tests = new ArrayList<>();
        for (TestCaseResult test : part.testCases()) {
            Json.Obj view = Json.obj()
                    .put("number", test.number())
                    .put("description", test.description())
                    .put("outcome", test.outcome().name())
                    .put("outcomeLabel", test.outcome().label())
                    .put("detail", test.detail());
            if (testDetails) {
                view.put("expected", test.expected()).put("actual", test.actual());
            }
            tests.add(view);
        }
        Json.Obj view = Json.obj()
                .put("part", part.part())
                .put("testerName", part.testerName())
                .put("awarded", part.awarded())
                .put("maxMarks", part.maxMarks())
                .put("status", part.status().name())
                .put("statusLabel", part.status().label())
                .put("passedTests", part.passedTests())
                .put("totalTests", part.totalTests())
                .put("remarks", part.remarks());
        if (testDetails) {
            view.put("hasRawOutput", !part.rawOutput().isEmpty());
        }
        return view.put("testCases", tests);
    }

    /** A diagnostics list entry: evidence channel names only, never their contents. */
    static Json.Obj diagnosticEntry(int index, DiagnosticEntry entry) {
        return Json.obj()
                .put("index", index)
                .put("stage", entry.stage())
                .put("code", entry.code())
                .put("severity", entry.severity().name())
                .put("student", entry.student())
                .put("question", entry.question())
                .put("part", entry.part())
                .put("tester", entry.tester())
                .put("detail", entry.detail())
                .put("evidence", new ArrayList<>(entry.evidence().keySet()));
    }

    /** JobView. */
    static Json.Obj job(GradingJobs.View job) {
        return Json.obj()
                .put("id", job.id())
                .put("state", job.state().name())
                .put("stage", job.stage())
                .put("done", job.done())
                .put("total", job.total())
                .put("message", job.message())
                .put("startedBy", job.startedBy())
                .put("startedAt", job.startedAt())
                .put("finishedAt", job.finishedAt())
                .put("runId", job.runId())
                .put("error", job.error());
    }

    static Json.Obj jobEvent(GradingJobs.Event event) {
        return Json.obj().put("seq", event.seq()).put("type", event.type()).put("text", event.text());
    }

    static Json.Obj auditEvent(AuditLog.Event event) {
        return Json.obj()
                .put("at", event.at())
                .put("user", event.actor())
                .put("action", event.action())
                .put("target", event.target())
                .put("outcome", event.outcome());
    }

    static List<String> sorted(Iterable<String> values) {
        TreeSet<String> sorted = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        values.forEach(sorted::add);
        return new ArrayList<>(sorted);
    }
}

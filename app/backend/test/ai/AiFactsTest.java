package ai;

import marking.GradeStatus;
import marking.GradingRun;
import marking.PartResult;
import marking.QuestionResult;
import marking.StudentResult;
import marking.TestCaseResult;
import marking.TestOutcome;
import report.diagnostics.DiagnosticEntry;
import report.diagnostics.RunDiagnostics;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Regression cases from the class review comparison; no provider or credentials needed. */
public final class AiFactsTest {
    private static int checks;

    public static void main(String[] args) {
        Fixture fixture = fixture();
        classCounts(fixture);
        diagnosticCounts(fixture);
        limitedEvidence(fixture);
        studentFacts(fixture);
        questionFacts();
        observationsBesideChecks(fixture);
        reviewTargets(fixture);
        System.out.println("AiFactsTest: " + checks + " checks passed.");
    }

    private static void classCounts(Fixture fixture) {
        AiRequest request = preview(fixture, 16000);
        Map<String, Object> evidence = Json.object(Json.read(request.evidenceJson()));
        check(number(evidence, "omitted_records") == 0, "ordinary class fixture retains all evidence");
        Map<String, Object> q1 = find(request, "part_summary", "part", "Q1b");
        check(number(Json.object(q1.get("status_counts")), "FULL_MARKS") == 3, "three full-mark students preserved");
        Map<String, Object> q3 = find(request, "part_summary", "part", "Q3");
        check(number(Json.object(q3.get("status_counts")), "FULL_MARKS") == 1, "successful Q3 student is not hidden");
        Map<String, Object> test = find(request, "test_summary", "part", "Q1b");
        check(test.get("observed").equals("Q1b test 1: 3 passed, 3 failed, 1 not run, 0 exceptions (7 observations)."),
                "plain counts prevent treating a failure sample as the whole class");
        check(Json.array(test.get("failure_actual_samples")).equals(List.of("-1")), "failure sample remains useful");
        check(!request.payload().contains("NOT_RUN_MARKER") && !request.payload().contains("EXCEPTION_MARKER"),
                "not-run and exception text is not labelled as a failed comparison sample");
        String summary = AiFacts.summary(request);
        check(summary.contains("3 FULL_MARKS") && summary.contains("1 FULL_MARKS"), "facts show successful groups");
        check(summary.contains("Q3 test 4: 1 passed, 3 failed, 2 not run, 1 exceptions"), "exception outcomes stay distinct");
        check(!summary.contains("-1"), "factual section does not repeat arbitrary sample output");
        check(request.payload().contains("FAILED outputs only") && request.payload().contains("not proof of a runtime exception"),
                "payload explains samples and event categories");
        check(!request.payload().contains("private.student") && !request.payload().contains("PRIVATE_RAW_LOG"),
                "identities and raw evidence stay local");
        check(preview(fixture, 16000).equals(request), "count summaries and preview remain deterministic");
    }

    private static void diagnosticCounts(Fixture fixture) {
        AiRequest request = preview(fixture, 16000);
        Map<String, Object> compile = find(request, "diagnostic_count", "severity_and_code", "ERROR:COMPILATION_FAILED");
        check(number(compile, "event_count") == 4 && number(compile, "count") == 4, "four events retained with legacy count");
        check(number(compile, "affected_student_count") == 2, "four part errors affect two distinct students");
        Map<String, Object> execution = find(request, "diagnostic_count", "severity_and_code", "ERROR:EXECUTION_RESULT");
        Map<String, Object> statuses = Json.object(execution.get("execution_status_counts"));
        check(number(statuses, "COMPILE_ERROR") == 4 && number(statuses, "MISSING_SOURCE") == 3
                && number(statuses, "TIMEOUT") == 1, "execution category explains actual statuses without inventing causes");
        check(!statuses.containsKey("RUNTIME_ERROR"), "no invented runtime exception status");
        Map<String, Object> batch = find(request, "diagnostic_count", "severity_and_code", "INFO:BATCH_NOTICE");
        check(number(batch, "affected_student_count") == 0 && number(batch, "unattributed_event_count") == 1,
                "blank identity is not counted as a student");
        check(AiFacts.summary(request).contains("4 events; 2 distinct students identified"),
                "displayed facts distinguish events from students");
        check(AiFacts.summary(request).contains("1 unattributed events"),
                "unattributed event does not imply no student could be affected");
    }

    private static void limitedEvidence(Fixture fixture) {
        AiRequest request = preview(fixture, 4000);
        Map<String, Object> evidence = Json.object(Json.read(request.evidenceJson()));
        int omitted = number(evidence, "omitted_records");
        check(request.payload().length() <= 4000, "entire preview obeys input budget");
        check(omitted > 0, "small budget explicitly omits records");
        check(Json.array(evidence.get("records")).size() + omitted == 13, "omitted counts reconcile with original records");
        String summary = AiFacts.summary(request);
        check(summary.contains("Omitted evidence records: " + omitted), "facts disclose their limited scope");
        check(summary.contains("Missing evidence is not evidence of success or failure"), "omissions are not interpreted as outcomes");
        RunDiagnostics partial = fixture.diagnostics.withCoverage(RunDiagnostics.Coverage.PARTIAL);
        AiRequest partialRequest = AiEvidence.build(fixture.run, partial, AiTask.CLASS_REVIEW, "", "", 16000);
        check(AiFacts.summary(partialRequest).contains("Diagnostics coverage: PARTIAL"), "incomplete diagnostics remain visible");
        RunDiagnostics unavailable = RunDiagnostics.unavailable(fixture.run.runId(), fixture.run.source());
        AiRequest unavailableRequest = AiEvidence.build(fixture.run, unavailable, AiTask.CLASS_REVIEW, "", "", 16000);
        check(AiFacts.summary(unavailableRequest).contains("Diagnostics coverage: UNAVAILABLE"), "absent diagnostics remain unknown");
    }

    private static void studentFacts(Fixture fixture) {
        AiRequest request = AiEvidence.build(fixture.run, fixture.diagnostics, AiTask.STUDENT_FEEDBACK,
                "private.student.0", "", 16000);
        String summary = AiFacts.summary(request);
        check(summary.contains("Student total:") && summary.contains("Q1b test 1: PASSED"), "individual feedback has factual outcomes too");
        check(!summary.contains("private.student.0"), "factual text omits student identity");
    }

    private static void questionFacts() {
        Map<String, Object> total = Map.of("id", "E0001", "kind", "question_result", "question", "Q1",
                "awarded", 6, "maximum", 12, "question_weight", 2);
        Map<String, Object> source = Map.of("id", "E0002", "kind", "source_file", "file", "Q1/Main.java",
                "start_line", 1, "end_line", 1, "code", "class Main {}\n");
        String json = Json.write(Map.of("scope", "one_question", "question", "Q1", "records", List.of(total, source)));
        AiRequest request = new AiRequest(AiTask.STUDENT_FEEDBACK, "run", "student", "", json,
                AiRequest.hash(AiTask.STUDENT_FEEDBACK, "", json), java.util.Set.of("E0001", "E0002"));
        String summary = AiFacts.summary(request);
        check(summary.startsWith("Review scope: Q1 only.\n")
                        && summary.contains("[E0001] Q1 total: 6/12; question weight 2."),
                "question facts label the selected scope and preserve its recorded weighted total");
        check(!summary.contains("Student total:") && !summary.contains("penalty"),
                "question facts do not imply a whole-student total or penalty allocation");
        check(AiFacts.sourceEvidenceIds(request).equals(java.util.Set.of("E0002")),
                "question review ratings recognize complete source files");
        check(AiFacts.observations(request, List.of("E0001")).equals("[E0001] Q1 total: 6/12; question weight 2."),
                "cited question facts use Java formatting rather than model prose");
    }

    private static void observationsBesideChecks(Fixture fixture) {
        AiRequest request = preview(fixture, 16000);
        String testId = (String) find(request, "test_summary", "part", "Q1b").get("id");
        String compileId = (String) find(request, "diagnostic_count", "severity_and_code", "ERROR:COMPILATION_FAILED").get("id");
        List<String> ids = List.of(testId, compileId);
        String observations = AiFacts.observations(request, ids);
        check(observations.contains("[" + testId + "] Q1b test 1: 3 passed, 3 failed, 1 not run, 0 exceptions"),
                "check shows successful and unrun observations alongside failures");
        check(observations.contains("[" + compileId + "] ERROR:COMPILATION_FAILED: 4 events; 2 distinct students identified"),
                "cited diagnostics keep event and student counts separate");
        check(observations.lines().count() == 2 && !observations.contains("Q3"),
                "check uses only its cited records without combining students across records");

        Map<String, Object> evidence = Json.object(Json.read(request.evidenceJson()));
        List<Map<String, Object>> changedRecords = new ArrayList<>();
        for (Object row : Json.array(evidence.get("records"))) {
            Map<String, Object> record = Json.object(row);
            record.put("observed", "Every student failed and returned -1.");
            if (record.containsKey("failure_actual_samples")) { record.put("failure_actual_samples", List.of()); }
            changedRecords.add(record);
        }
        evidence.put("records", changedRecords);
        String json = Json.write(evidence);
        AiRequest changed = new AiRequest(request.task(), request.runId(), request.student(), request.context(),
                json, AiRequest.hash(request.task(), request.context(), json), request.evidenceIds());
        check(AiFacts.observations(changed, ids).equals(observations),
                "check facts come from counts, not cached prose or the presence of output samples");
    }

    private static void reviewTargets(Fixture fixture) {
        AiRequest classReview = preview(fixture, 16000);
        var ids = AiFacts.reviewEvidenceIds(classReview);
        check(ids.contains(find(classReview, "part_summary", "part", "Q1b").get("id"))
                        && ids.contains(find(classReview, "test_summary", "part", "Q3").get("id")),
                "class feedback can target parts and tests with mixed successful and unsuccessful outcomes");
        check(!ids.contains(find(classReview, "diagnostic_count", "severity_and_code", "INFO:BATCH_NOTICE").get("id"))
                        && !ids.contains(find(classReview, "diagnostic_count", "severity_and_code", "ERROR:COMPILATION_FAILED").get("id")),
                "diagnostic records remain context rather than standalone feedback targets");

        AiRequest passing = AiEvidence.build(fixture.run, fixture.diagnostics, AiTask.STUDENT_FEEDBACK,
                "private.student.0", "", 16000);
        check(AiFacts.reviewEvidenceIds(passing).isEmpty(), "all-passing evidence does not create feedback targets");
        AiRequest interrupted = AiEvidence.build(fixture.run, fixture.diagnostics, AiTask.STUDENT_FEEDBACK,
                "private.student.6", "", 16000);
        check(AiFacts.reviewEvidenceIds(interrupted).contains(find(interrupted, "test_result", "part", "Q1b").get("id"))
                        && AiFacts.reviewEvidenceIds(interrupted).contains(find(interrupted, "part_result", "part", "Q3").get("id")),
                "tests not run and missing parts remain actionable without labelling them failed comparisons");
        for (GradeStatus status : List.of(GradeStatus.PARTIAL, GradeStatus.ZERO, GradeStatus.TIMEOUT,
                GradeStatus.RUNTIME_ERROR, GradeStatus.COMPILE_ERROR, GradeStatus.MISSING, GradeStatus.NOT_GRADED)) {
            check(AiFacts.needsReview(Map.of("kind", "part_result", "status", status.name())),
                    status + " is a feedback target, including partial marks without an error status");
        }
        check(AiFacts.needsReview(Map.of("kind", "test_result", "outcome", "EXCEPTION")),
                "exception outcomes can support a focused check");
        check(!AiFacts.needsReview(Map.of("kind", "test_summary", "outcome_counts", Map.of("PASSED", 3, "FAILED", 0)))
                        && !AiFacts.needsReview(Map.of("kind", "part_summary", "status_counts", Map.of("FULL_MARKS", 3, "ZERO", 0))),
                "zero-count failure categories do not create an issue in an otherwise successful class");
    }

    private static AiRequest preview(Fixture fixture, int budget) {
        return AiEvidence.build(fixture.run, fixture.diagnostics, AiTask.CLASS_REVIEW, "", "", budget);
    }

    private static Map<String, Object> find(AiRequest request, String kind, String field, String value) {
        Map<String, Object> evidence = Json.object(Json.read(request.evidenceJson()));
        return Json.array(evidence.get("records")).stream().map(Json::object)
                .filter(row -> kind.equals(row.get("kind")) && value.equals(row.get(field))).findFirst().orElseThrow();
    }

    private static int number(Map<String, Object> values, String key) { return ((Number) values.get(key)).intValue(); }
    private static void check(boolean valid, String message) { if (!valid) { throw new AssertionError(message); } checks++; }

    private record Fixture(GradingRun run, RunDiagnostics diagnostics) { }

    private static Fixture fixture() {
        List<StudentResult> students = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            GradeStatus first = i < 3 ? GradeStatus.FULL_MARKS : i < 6 ? GradeStatus.ZERO : GradeStatus.COMPILE_ERROR;
            GradeStatus third = i == 0 ? GradeStatus.FULL_MARKS : i < 5 ? GradeStatus.ZERO
                    : i == 5 ? GradeStatus.COMPILE_ERROR : GradeStatus.MISSING;
            students.add(new StudentResult("private.student." + i, "", List.of(
                    new QuestionResult("Q1", 1, List.of(part("Q1b", "Q1", first, 3, i))),
                    new QuestionResult("Q3", 1, List.of(part("Q3", "Q3", third, 4, i)))), 0, List.of(), List.of()));
        }
        GradingRun run = new GradingRun("20261026-120000", LocalDateTime.of(2026, 10, 26, 12, 0), "private-source", students);
        List<DiagnosticEntry> entries = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            String student = i == 0 ? "private.student.5" : "private.student.6";
            entries.add(event("COMPILATION_FAILED", student, "COMPILE_ERROR"));
            entries.add(event("EXECUTION_RESULT", student, "COMPILE_ERROR"));
        }
        for (int i = 0; i < 3; i++) { entries.add(event("EXECUTION_RESULT", "private.student.4", "MISSING_SOURCE")); }
        entries.add(event("EXECUTION_RESULT", "private.student.3", "TIMEOUT"));
        entries.add(DiagnosticEntry.message("TESTING", "BATCH_NOTICE", DiagnosticEntry.Severity.INFO, "PRIVATE_RAW_LOG"));
        Instant start = Instant.parse("2026-10-26T04:00:00Z");
        RunDiagnostics diagnostics = new RunDiagnostics("test-attempt", run.runId(), RunDiagnostics.Outcome.COMPLETED,
                RunDiagnostics.Coverage.COMPLETE, start, start.plusSeconds(1), "private-source", entries);
        return new Fixture(run, diagnostics);
    }

    private static DiagnosticEntry event(String code, String student, String status) {
        return DiagnosticEntry.builder("TESTING", code, DiagnosticEntry.Severity.ERROR).student(student)
                .executionStatus(status).detail("PRIVATE_RAW_LOG").evidence("stderr", "PRIVATE_RAW_LOG").build();
    }

    private static PartResult part(String label, String question, GradeStatus status, int count, int student) {
        List<TestCaseResult> tests = new ArrayList<>();
        for (int n = 1; n <= count; n++) {
            TestOutcome outcome = status == GradeStatus.FULL_MARKS ? TestOutcome.PASSED
                    : status == GradeStatus.ZERO ? TestOutcome.FAILED : TestOutcome.NOT_RUN;
            if (label.equals("Q3") && n == 4 && student == 4) { outcome = TestOutcome.EXCEPTION; }
            String actual = switch (outcome) {
                case PASSED -> "6";
                case FAILED -> "-1";
                case NOT_RUN -> "NOT_RUN_MARKER";
                case EXCEPTION -> "EXCEPTION_MARKER";
            };
            tests.add(new TestCaseResult(n, "Call for private.student." + student, "6", actual, outcome, ""));
        }
        return new PartResult(label, question, label + "Tester", count, status == GradeStatus.FULL_MARKS ? count : 0,
                status, tests, List.of(), "PRIVATE_RAW_LOG");
    }
}

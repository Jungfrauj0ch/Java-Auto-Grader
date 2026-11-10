package grader;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import config.AppConfig;
import execution.*;
import marking.*;
import model.*;
import report.ArrangementReport;
import report.diagnostics.RunDiagnostics;
import validation.ArrangementPipeline;

/**
 * Prepares inputs, arranges submissions, runs testers, calculates marks and
 * saves the batch.
 */
public final class GradingPipeline {
    private static final long COMPLETION_POLL_MILLIS = 100;

    private final AppConfig config;
    private final GraderSettings settings;
    private final Path testersOverride;
    private final TestExecutor executor;
    private final ResultStore resultStore;
    // Java files the starter code gives students, by lower-case question folder. Students write these
    // classes, so a compiled .class of one is never graded in place of its missing source.
    private final Map<String, List<String>> starterSources;

    /**
     * @param config          loaded config
     * @param testersOverride tester folder or .zip to use instead of searching for
     *                        {@code tester.folder}; null to search
     */
    public GradingPipeline(AppConfig config, Path testersOverride) {
        this.config = Objects.requireNonNull(config);
        this.settings = GraderSettings.from(config);
        this.testersOverride = testersOverride;
        this.executor = new ProcessTestExecutor(settings.runTimeout(), settings.compileTimeout());
        this.resultStore = new ResultStore(settings.resultsDir());
        this.starterSources = readStarterSources(config);
    }

    private static Map<String, List<String>> readStarterSources(AppConfig config) {
        Map<String, List<String>> sources = new HashMap<>();
        Optional<Path> starter = config.starterTemplateDir();
        if (starter.isEmpty()) {
            return Map.of();
        }
        try {
            for (Path question : filesystem.FileTree.list(starter.get())) {
                if (!java.nio.file.Files.isDirectory(question)) {
                    continue;
                }
                List<String> javaFiles = new ArrayList<>();
                for (Path file : filesystem.FileTree.list(question)) {
                    String name = file.getFileName().toString();
                    if (java.nio.file.Files.isRegularFile(file) && name.endsWith(".java")) {
                        javaFiles.add(name);
                    }
                }
                sources.put(question.getFileName().toString().toLowerCase(Locale.ROOT), List.copyOf(javaFiles));
            }
        } catch (IOException unreadable) {
            return Map.of(); // grading still works; only the stale-class guard for starter files is lost
        }
        return Map.copyOf(sources);
    }

    /** Student-written files for a question: the testers' answer files plus the starter's Java files. */
    private List<String> studentFiles(MarkingScheme scheme, String question) {
        Set<String> files = new LinkedHashSet<>(scheme.answerFilesFor(question));
        files.addAll(starterSources.getOrDefault(question.toLowerCase(Locale.ROOT), List.of()));
        return List.copyOf(files);
    }

    /** Outcome of a run: the graded results and the folder they were saved to. */
    public record Result(GradingRun run, Path savedTo, MarkingScheme scheme, GraderSettings settings,
            RunDiagnostics diagnostics) {
    }

    public Result run(PipelineListener listener) throws IOException {
        return run(listener, new RunControl());
    }

    /** Runs the batch and releases its temporary files on success, failure or cancellation. */
    public Result run(PipelineListener listener, RunControl control) throws IOException {
        Objects.requireNonNull(listener);
        Objects.requireNonNull(control).start();

        DiagnosticCollector diagnostics = new DiagnosticCollector(config.optional("submissions.dir", ""));
        PipelineEvents events = new PipelineEvents(listener, control, diagnostics);
        PreparedInputs prepared = null;
        RunWorkspace workspace = null;
        PipelineStage outcome = PipelineStage.FAILED;

        try {
            events.stage(PipelineStage.PREPARING);
            prepared = new PreparedInputs(config, settings, testersOverride, events);
            workspace = RunWorkspace.create(prepared.config, prepared.submissions, events);
            logMarkingScheme(prepared, events);

            List<Submission> submissions = arrangeSubmissions(workspace, events, diagnostics);
            MarkingScheme scheme = prepared.scheme;
            List<StudentResult> results = gradeStudents(submissions, scheme, events, diagnostics);

            events.checkCancelled();
            closeWithWarning(prepared, events);
            prepared = null;

            control.beginSaving();
            Result result = saveResults(results, scheme, workspace, events, diagnostics);
            outcome = PipelineStage.COMPLETED;
            events.log("Results saved to " + result.savedTo().toAbsolutePath());
            return result;
        } catch (CancellationException cancelled) {
            outcome = PipelineStage.CANCELLED;
            throw cancelled;
        } catch (IOException | RuntimeException problem) {
            if (!control.isSaving() && (events.isCancelled() || Thread.currentThread().isInterrupted())) {
                CancellationException cancelled = new CancellationException("Grading was cancelled");
                cancelled.initCause(problem);
                outcome = PipelineStage.CANCELLED;
                throw cancelled;
            }
            throw new IOException(
                    events.currentStage().displayName() + " failed: " + problem, problem);
        } finally {
            closeWithWarning(workspace, events);
            closeWithWarning(prepared, events);
            control.finish();
            events.stage(outcome);
        }
    }

    private List<Submission> arrangeSubmissions(RunWorkspace workspace, PipelineListener listener,
            DiagnosticCollector diagnostics) throws IOException {
        listener.checkCancelled();
        listener.stage(PipelineStage.ARRANGING);
        listener.log("Run workspace: " + workspace.work);
        listener.log("Arranged submissions: " + workspace.arranged);

        ArrangementPipeline arranger = new ArrangementPipeline(workspace.config);
        List<Submission> submissions = new ArrayList<>();
        for (Path input : workspace.submissions) {
            listener.checkCancelled();
            Submission submission = arranger.process(input);
            submissions.add(submission);
            diagnostics.arranged(submission);
            listener.progress(submissions.size(), workspace.submissions.size(), submission.getUsername());
        }

        listener.checkCancelled();
        Path report = workspace.config.reportFile();
        ArrangementReport.writeCsv(submissions, report);
        listener.log("Issues report: " + report.toAbsolutePath());
        return submissions;
    }

    /** Grade students in parallel, keeping each student's testers in order. */
    private List<StudentResult> gradeStudents(List<Submission> submissions, MarkingScheme scheme,
            PipelineListener listener, DiagnosticCollector diagnostics) throws IOException {
        listener.checkCancelled();
        listener.stage(PipelineStage.TESTING);
        AtomicInteger completedTests = new AtomicInteger();
        int totalTests = submissions.size() * scheme.allParts().size();
        ExecutorService pool = Executors.newFixedThreadPool(settings.threads());
        CompletionService<StudentResult> completed = new ExecutorCompletionService<>(pool);
        try {
            for (Submission submission : submissions) {
                listener.checkCancelled();
                completed.submit(() -> gradeStudent(submission, scheme, listener, diagnostics,
                        completedTests, totalTests));
            }
            List<StudentResult> results = new ArrayList<>();
            while (results.size() < submissions.size()) {
                listener.checkCancelled();
                Future<StudentResult> next = completed.poll(COMPLETION_POLL_MILLIS, TimeUnit.MILLISECONDS);
                if (next != null) {
                    StudentResult result = next.get();
                    results.add(result);
                    listener.graded(result, results.size(), submissions.size());
                }
            }
            listener.checkCancelled();
            return results;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Grading was interrupted");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof CancellationException cancelled) { throw cancelled; }
            if (e.getCause() instanceof Error error) { throw error; }
            throw new IOException("Grading failed: " + e.getCause(), e.getCause());
        } finally {
            pool.shutdownNow();
            awaitWorkers(pool);
        }
    }

    private StudentResult gradeStudent(Submission submission, MarkingScheme scheme,
            PipelineListener listener, DiagnosticCollector diagnostics, AtomicInteger completedTests, int totalTests) {
        String user = submission.getUsername();
        List<ExecutionResult> executions = new ArrayList<>();
        for (TesterInfo tester : scheme.allParts()) {
            listener.checkCancelled();
            ExecutionResult execution = executeTester(submission, tester, scheme);
            executions.add(execution);
            diagnostics.executed(execution, tester);
            listener.checkCancelled();
            synchronized (listener) {
                listener.progress(completedTests.incrementAndGet(), totalTests, user + " " + tester.testerName());
            }
        }
        listener.checkCancelled();
        StudentDetails details = StudentDetails.fromSubmission(user,
                submission.getStudentName(), submission.getStudentEmail(), config.emailDomain());
        StudentResult result = new GradingEngine(scheme).grade(user, StudentResult.UNASSIGNED_SECTION,
                executions, submission.getAnomalies()).withDetails(details);
        diagnostics.graded(result);
        return result;
    }

    /** Workers must release their subprocesses and files before the run's workspace is closed. */
    private static void awaitWorkers(ExecutorService pool) {
        boolean interrupted = Thread.interrupted();
        try {
            while (!pool.isTerminated()) {
                try {
                    pool.awaitTermination(1, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) { Thread.currentThread().interrupt(); }
        }
    }

    /** Reports an arrangement failure as a missing submission; otherwise executes the tester. */
    private ExecutionResult executeTester(Submission submission, TesterInfo tester, MarkingScheme scheme) {
        String user = submission.getUsername();
        if (submission.getArrangedDir() == null) {
            String reason = "Submission could not be arranged";
            for (Anomaly anomaly : submission.getAnomalies()) {
                if (!anomaly.autoFixed()) {
                    reason = anomaly.type().description();
                    break;
                }
            }
            return ExecutionResult.notRun(user, tester.testerName(), ExecutionStatus.MISSING_SOURCE, reason);
        }

        Path questionDir = submission.getArrangedDir().resolve(tester.question());
        return executor.executeTester(user, questionDir, tester, studentFiles(scheme, tester.question()));
    }

    private Result saveResults(List<StudentResult> results, MarkingScheme scheme, RunWorkspace workspace,
            PipelineListener listener, DiagnosticCollector diagnostics) throws IOException {
        listener.stage(PipelineStage.SAVING);
        GradingRun run = GradingRun.create(config.submissionsDir().toAbsolutePath().toString(), results);
        RunDiagnostics runDiagnostics = diagnostics.snapshot(run.runId());
        Path saved = resultStore.save(run, workspace.config.reportFile(), runDiagnostics);
        workspace.retain();

        String savedId = saved.getFileName().toString();
        GradingRun savedRun = new GradingRun(savedId, run.createdAt(), run.source(), run.students());
        return new Result(savedRun, saved, scheme, settings, runDiagnostics.withRunId(savedId));
    }

    private void logMarkingScheme(PreparedInputs prepared, PipelineListener listener) {
        MarkingScheme scheme = prepared.scheme;
        listener.log("Found " + prepared.submissions.size() + " submission(s) in " + config.submissionsDir());
        for (TesterInfo tester : scheme.allParts()) {
            String maximum = Double.isNaN(tester.maxMarks()) ? "unknown" : MarkMath.format(tester.maxMarks());
            listener.log(String.format("  %-6s %-12s %d test(s), %s mark(s)", tester.part(), tester.testerName(),
                    tester.testCount(), maximum));
        }
        for (TesterInfo tester : scheme.partsWithUnknownMax()) {
            listener.warn("UNKNOWN_MAXIMUM", "Maximum marks for " + tester.part() + " could not be read from "
                    + tester.testerFile().getFileName() + "; set grading.max." + tester.part() + " in the config");
        }
        listener.log("Marking scheme: " + scheme.allParts().size() + " tester(s), " + MarkMath.format(scheme.maxTotal())
                + " marks in total");
    }

    /** Cleanup warnings must not hide a grading error or turn a saved run into a failure. */
    private static void closeWithWarning(AutoCloseable resource, PipelineListener listener) {
        if (resource == null) {
            return;
        }
        try {
            resource.close();
        } catch (Exception cleanup) {
            listener.warn("CLEANUP_FAILURE", "Could not remove run scratch files: " + cleanup);
        }
    }

}

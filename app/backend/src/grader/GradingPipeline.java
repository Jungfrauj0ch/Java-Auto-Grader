package grader;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

import config.AppConfig;
import execution.*;
import marking.*;
import model.*;
import report.ArrangementReport;
import validation.ArrangementPipeline;
import report.diagnostics.RunDiagnostics;

/**
 * Runs the whole batch: arrange submissions, find testers, run every tester for
 * every student, grade, and save the results.
 *
 * <p>
 * Main controller. It calls each module through its public
 * entry point so modules can be swapped without touching the user interfaces,
 * which only see {@link #run} and {@link PipelineListener}.
 */
public final class GradingPipeline {

    private final AppConfig config;
    private GraderSettings settings;
    private final Path testersOverride;
    private TestExecutor executor;
    private final ResultSaver resultSaver;

    /** Tests replace this one operation to reproduce disk failures and save warnings. */
    @FunctionalInterface
    interface ResultSaver {
        Path save(GradingRun run, Path arrangementReport, RunDiagnostics diagnostics,
                Consumer<IOException> warning) throws IOException;
    }

    /**
     * @param config          loaded config
     * @param testersOverride tester folder or .zip to use instead of searching for
     *                        {@code tester.folder}; null to search
     */
    public GradingPipeline(AppConfig config, Path testersOverride) {
        this(config, testersOverride, null, null);
    }

    GradingPipeline(AppConfig config, Path testersOverride,
            TestExecutor executor, ResultSaver resultSaver) {
        this.config = Objects.requireNonNull(config);
        this.testersOverride = testersOverride;
        this.executor = executor;
        this.resultSaver = resultSaver == null ? new ResultStore(settings().resultsDir())::save : resultSaver;
    }

    public synchronized GraderSettings settings() {
        if (settings == null) {
            settings = GraderSettings.from(config);
        }
        return settings;
    }

    private synchronized TestExecutor executor() {
        if (executor == null) {
            GraderSettings value = settings();
            executor = new ProcessTestExecutor(value.runTimeout(), value.compileTimeout());
        }
        return executor;
    }

    /** Outcome of a run: the graded results and the folder they were saved to. */
    public record Result(GradingRun run, Path savedTo, MarkingScheme scheme, GraderSettings settings,
            RunDiagnostics diagnostics) {
    }

    public Result run(PipelineListener listener) throws IOException {
        return run(listener, new RunControl());
    }

    public Result run(PipelineListener listener, RunControl control) throws IOException {
        Objects.requireNonNull(listener);
        Objects.requireNonNull(control).start();

        DiagnosticCollector diagnostics = new DiagnosticCollector(config.optional("submissions.dir", ""));
        PipelineEvents events = new PipelineEvents(listener, control, diagnostics);
        RunState state = new RunState();

        try {
            return runBatch(events, control, diagnostics, state);
        } catch (CancellationException cancelled) {
            state.failure = cancelled;
            state.outcome = PipelineStage.CANCELLED;
            throw cancelled;
        } catch (IOException | RuntimeException problem) {
            throw contextualFailure(problem, events, control, state);
        } catch (Error error) {
            state.failure = error;
            throw error;
        } finally {
            finishRun(state, events, control, diagnostics);
        }
    }

    private Result runBatch(PipelineEvents events, RunControl control, DiagnosticCollector diagnostics,
            RunState state) throws IOException {
        events.stage(PipelineStage.PREPARING);
        events.checkCancelled();

        GraderSettings runSettings = settings();
        state.prepared = PreparedInputs.prepare(config, runSettings, testersOverride, events);
        state.scheme = state.prepared.scheme;
        state.workspace = RunWorkspace.create(state.prepared.config, state.prepared.submissions, events);
        logMarkingScheme(state.prepared, events);

        events.checkCancelled();
        events.stage(PipelineStage.ARRANGING);
        events.log("Run workspace: " + state.workspace.work);
        events.log("Arranged submissions: " + state.workspace.arranged);
        List<Submission> submissions = arrange(state.workspace.submissions, state.workspace.config, events, diagnostics);

        events.checkCancelled();
        events.stage(PipelineStage.TESTING);
        List<StudentResult> results = gradeStudents(submissions, state.prepared.scheme, events,
                diagnostics);
        events.checkCancelled();

        close(state.prepared, events, null);
        state.prepared = null;
        events.checkCancelled();

        control.beginSaving();
        return saveResults(results, runSettings, events, diagnostics, state);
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

    private Result saveResults(List<StudentResult> results, GraderSettings runSettings, PipelineEvents events,
            DiagnosticCollector diagnostics, RunState state) throws IOException {
        events.stage(PipelineStage.SAVING);
        GradingRun run = GradingRun.create(config.submissionsDir().toAbsolutePath().toString(), results);
        RunDiagnostics publishedDiagnostics = diagnostics.snapshot(run.runId());
        Consumer<IOException> warningHandler = warning -> {
            events.warn("PUBLICATION_CLEANUP_WARNING",
                    "Grading results were published, but publication cleanup failed: " + warning);
        };
        Path saved = resultSaver.save(run, state.workspace.config.reportFile(), publishedDiagnostics, warningHandler);

        state.outcome = PipelineStage.COMPLETED;
        state.workspace.retain();
        GradingRun savedRun = new GradingRun(saved.getFileName().toString(), run.createdAt(), run.source(),
                run.students());
        events.log("Results saved to " + saved.toAbsolutePath());
        return new Result(savedRun, saved, state.scheme, runSettings,
                publishedDiagnostics.withRunId(savedRun.runId()));
    }

    private IOException contextualFailure(Exception problem, PipelineEvents events, RunControl control,
            RunState state) {
        if (problem instanceof WorkerCleanupException && state.workspace != null) {
            state.workspace.retain();
            if (state.prepared != null) {
                state.prepared.retain();
            }
            events.warn("Workers have not stopped; keeping their private workspace: " + state.workspace.work);
        }

        if (!(problem instanceof WorkerCleanupException) && !control.isSaving()
                && (events.isCancelled() || Thread.currentThread().isInterrupted())) {
            CancellationException cancelled = new CancellationException("Grading was cancelled");
            cancelled.initCause(problem);
            state.failure = cancelled;
            state.outcome = PipelineStage.CANCELLED;
            throw cancelled;
        }

        String reason = problem.getMessage() == null ? problem.getClass().getSimpleName() : problem.getMessage();
        IOException contextual = new IOException(events.currentStage().displayName() + " failed: " + reason, problem);
        state.failure = contextual;
        return contextual;
    }

    private void finishRun(RunState state, PipelineEvents events, RunControl control,
            DiagnosticCollector diagnostics) {
        close(state.workspace, events, state.failure);
        close(state.prepared, events, state.failure);
        control.finish();
        events.stage(state.outcome);
        diagnostics.seal();
    }

    private static final class RunState {
        private PreparedInputs prepared;
        private RunWorkspace workspace;
        private MarkingScheme scheme;
        private PipelineStage outcome = PipelineStage.FAILED;
        private Throwable failure;
    }

    private static void close(AutoCloseable resource, PipelineListener listener, Throwable failure) {
        if (resource == null) {
            return;
        }
        try {
            resource.close();
        } catch (Exception cleanup) {
            if (failure != null) {
                failure.addSuppressed(cleanup);
            }
            listener.warn("CLEANUP_FAILURE", "Could not remove run scratch files: " + cleanup);
        }
    }

    private List<Submission> arrange(List<Path> inputs, AppConfig runConfig, PipelineListener listener,
            DiagnosticCollector diagnostics) throws IOException {
        ArrangementPipeline arranger = new ArrangementPipeline(runConfig);
        List<Submission> submissions = new ArrayList<>();
        for (int i = 0; i < inputs.size(); i++) {
            listener.checkCancelled();
            Submission submission = arranger.process(inputs.get(i));
            diagnostics.arranged(submission);
            listener.checkCancelled();
            submissions.add(submission);
            long problems = submission.getAnomalies().stream().filter(a -> !a.autoFixed()).count();
            listener.progress(i + 1, inputs.size(), submission.getUsername()
                    + (submission.getAnomalies().isEmpty() ? ""
                            : " (" + submission.getAnomalies().size()
                                    + " issue(s), " + problems + " need attention)"));
        }
        listener.checkCancelled();
        new ArrangementReport(System.out).writeCsv(submissions, runConfig.reportFile());
        listener.log("Issues report: " + runConfig.reportFile().toAbsolutePath());
        return submissions;
    }

    private List<StudentResult> gradeStudents(List<Submission> submissions, MarkingScheme scheme,
            PipelineListener listener, DiagnosticCollector diagnostics) throws IOException {

        Progress progress = new Progress(submissions.size(), scheme.allParts().size());

        ExecutorService pool = Executors.newFixedThreadPool(settings().threads(), runnable -> {
            Thread t = new Thread(runnable, "grader");
            t.setDaemon(true);
            return t;
        });
        List<Future<StudentResult>> futures = new ArrayList<>();
        ExecutorCompletionService<StudentResult> completed = new ExecutorCompletionService<>(pool);
        Throwable failure = null;
        try {
            for (Submission submission : submissions) {
                listener.checkCancelled();
                // Students run in parallel; each student's testers run in order.
                futures.add(completed.submit(() -> gradeStudent(submission, scheme, listener, diagnostics, progress)));
            }
            List<StudentResult> results = new ArrayList<>();
            while (results.size() < submissions.size()) {
                listener.checkCancelled();
                Future<StudentResult> next = completed.poll(100, TimeUnit.MILLISECONDS);
                if (next != null) {
                    results.add(next.get());
                }
            }
            listener.checkCancelled();
            return results;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            CancellationException cancelled = new CancellationException("Grading was interrupted");
            cancelled.initCause(e);
            failure = cancelled;
            throw cancelled;
        } catch (ExecutionException e) {
            failure = e.getCause();
            if (e.getCause() instanceof CancellationException cancelled) {
                throw cancelled;
            }
            if (e.getCause() instanceof Error error) {
                throw error;
            }
            throw new IOException("Grading failed: " + e.getCause(), e.getCause());
        } catch (RuntimeException | Error problem) {
            failure = problem;
            throw problem;
        } finally {
            futures.forEach(f -> f.cancel(true));
            pool.shutdownNow();
            if (!awaitWorkers(pool)) {
                WorkerCleanupException cleanup = new WorkerCleanupException(
                        "Grading workers did not stop within 10 seconds; no completed run was saved");
                if (failure != null) {
                    cleanup.addSuppressed(failure);
                }
                throw cleanup;
            }
        }
    }

    /** Run every tester for one student, then turn the captured results into marks. */
    private StudentResult gradeStudent(Submission submission, MarkingScheme scheme,
            PipelineListener listener, DiagnosticCollector diagnostics, Progress progress) {
        List<ExecutionResult> executions = new ArrayList<>();
        for (TesterInfo tester : scheme.allParts()) {
            listener.checkCancelled();
            ExecutionResult execution = runTester(submission, tester, scheme, diagnostics);
            diagnostics.executed(execution, tester);
            executions.add(execution);
            listener.checkCancelled();
            synchronized (listener) {
                listener.progress(progress.nextTest(), progress.totalSteps,
                        submission.getUsername() + " " + tester.testerName());
            }
        }
        listener.checkCancelled();
        StudentDetails details = StudentDetails.fromSubmission(submission.getUsername(),
                submission.getStudentName(), submission.getStudentEmail(), config.emailDomain());
        StudentResult result = new GradingEngine(scheme).grade(submission.getUsername(),
                StudentResult.UNASSIGNED_SECTION, executions, submission.getAnomalies()).withDetails(details);
        diagnostics.graded(result);
        listener.graded(result, progress.nextStudent(), progress.studentCount);
        return result;
    }

    /**
     * Wait for resource owners before any workspace deletion, retaining the
     * caller's interrupt.
     */
    private static boolean awaitWorkers(ExecutorService pool) {
        boolean interrupted = Thread.interrupted();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        try {
            while (!pool.isTerminated()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return false;
                }
                try {
                    pool.awaitTermination(remaining, TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            return true;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static final class WorkerCleanupException extends IOException {
        private static final long serialVersionUID = 1L;

        WorkerCleanupException(String message) {
            super(message);
        }
    }

    private static final class Progress {
        private final int studentCount;
        private final int totalSteps;
        private int completedTests;
        private int completedStudents;

        Progress(int studentCount, int testersPerStudent) {
            this.studentCount = studentCount;
            this.totalSteps = studentCount * testersPerStudent;
        }

        synchronized int nextTest() {
            return ++completedTests;
        }

        synchronized int nextStudent() {
            return ++completedStudents;
        }
    }

    private ExecutionResult runTester(Submission submission, TesterInfo tester, MarkingScheme scheme,
            DiagnosticCollector diagnostics) {
        String user = submission.getUsername();
        if (submission.getArrangedDir() == null) {
            String reason = submission.getAnomalies().stream()
                    .filter(a -> !a.autoFixed())
                    .map(Anomaly::type)
                    .map(AnomalyType::description)
                    .findFirst()
                    .orElse("Submission could not be arranged");
            return ExecutionResult.notRun(user, tester.testerName(), ExecutionStatus.MISSING_SOURCE, reason);
        }
        List<String> questionAnswers = scheme.partsOf(tester.question()).stream()
                .flatMap(part -> part.answerFiles().stream()).distinct().toList();
        return executor().executeTester(user, submission.getArrangedDir().resolve(tester.question()), tester, questionAnswers,
                evidence -> diagnostics.phase(user, tester, evidence));
    }

}

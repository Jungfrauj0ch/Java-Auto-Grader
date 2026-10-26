package grader;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import config.AppConfig;
import execution.*;
import grading.*;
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
    private final RunPersistence persistence;

    /**
     * @param config          loaded config
     * @param testersOverride tester folder or .zip to use instead of searching for
     *                        {@code tester.folder}; null to search
     */
    public GradingPipeline(AppConfig config, Path testersOverride) {
        this(config, testersOverride, null, null);
    }

    public GradingPipeline(AppConfig config, Path testersOverride,
            TestExecutor executor, RunPersistence persistence) {
        this.config = Objects.requireNonNull(config);
        this.testersOverride = testersOverride;
        this.executor = executor;
        this.persistence = persistence == null ? resultStorePersistence() : persistence;
    }

    private RunPersistence resultStorePersistence() {
        ResultStore store = new ResultStore(settings().resultsDir());
        return new RunPersistence() {
            @Override
            public Path save(GradingRun run, Path report) throws IOException {
                return store.save(run, report);
            }

            @Override
            public Path save(GradingRun run, Path report, RunDiagnostics diagnostics,
                    Consumer<IOException> postCommitWarning) throws IOException {
                return store.save(run, report, diagnostics, postCommitWarning);
            }
        };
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
            executor = new ProcessTestExecutor(value.runTimeout(), value.compileTimeout(), value.maxOutputBytes());
        }
        return executor;
    }

    /** Outcome of a run: the graded results and the folder they were saved to. */
    public record Result(GradingRun run, Path savedTo, MarkingScheme scheme, GraderSettings settings,
            RunDiagnostics diagnostics) {
        public Result(GradingRun run, Path savedTo, MarkingScheme scheme, GraderSettings settings) {
            this(run, savedTo, scheme, settings, null);
        }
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
        state.resultsDirectory = PreparedInputs.canonical(runSettings.resultsDir());
        state.workspace = RunWorkspace.create(state.prepared.config, state.prepared.submissions, events);
        logMarkingScheme(state.prepared, events);

        events.checkCancelled();
        events.stage(PipelineStage.ARRANGING);
        events.log("Run workspace: " + state.workspace.work);
        events.log("Arranged submissions: " + state.workspace.arranged);
        List<Submission> submissions = arrange(state.workspace.submissions, state.workspace.config, events, diagnostics);

        events.checkCancelled();
        events.stage(PipelineStage.TESTING);
        List<StudentResult> results = execute(submissions, state.prepared.scheme, state.prepared.roster, events,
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
            String maximum = Double.isNaN(tester.maxMarks()) ? "unknown" : fmt(tester.maxMarks());
            listener.log(String.format("  %-6s %-12s %d test(s), %s mark(s)", tester.part(), tester.testerName(),
                    tester.testCount(), maximum));
        }
        for (TesterInfo tester : scheme.partsWithUnknownMax()) {
            listener.warn("UNKNOWN_MAXIMUM", "Maximum marks for " + tester.part() + " could not be read from "
                    + tester.testerFile().getFileName() + "; set grading.max." + tester.part() + " in the config");
        }
        listener.log("Marking scheme: " + scheme.allParts().size() + " tester(s), " + fmt(scheme.maxTotal())
                + " marks in total");
    }

    private Result saveResults(List<StudentResult> results, GraderSettings runSettings, PipelineEvents events,
            DiagnosticCollector diagnostics, RunState state) throws IOException {
        events.stage(PipelineStage.SAVING);
        GradingRun run = GradingRun.create(config.submissionsDir().toAbsolutePath().toString(), results);
        RunDiagnostics publishedDiagnostics = diagnostics.snapshot(run.runId(), RunDiagnostics.Outcome.COMPLETED);
        state.publishedCallbackFailures = events.callbackFailures();

        Consumer<IOException> warningHandler = new Consumer<IOException>() {
            @Override
            public void accept(IOException warning) {
                state.publicationWarning.set(true);
                events.warn("PUBLICATION_CLEANUP_WARNING",
                        "Grading results were published, but publication cleanup failed: " + warning);
            }
        };
        Path saved = persistence.save(run, state.workspace.config.reportFile(), publishedDiagnostics, warningHandler);

        state.savedFolder = saved;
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

        PipelineException contextual = new PipelineException(events.currentStage(), problem);
        state.failure = contextual;
        return contextual;
    }

    private void finishRun(RunState state, PipelineEvents events, RunControl control,
            DiagnosticCollector diagnostics) {
        boolean cleanupFailed = !close(state.workspace, events, state.failure);
        cleanupFailed |= !close(state.prepared, events, state.failure);
        control.finish();
        recordFailure(state, events, diagnostics);
        events.stage(state.outcome);

        boolean needsAttemptReport = state.outcome != PipelineStage.COMPLETED || cleanupFailed
                || state.publicationWarning.get() || events.callbackFailures() > state.publishedCallbackFailures;
        if (!needsAttemptReport && state.savedFolder != null) {
            events.diagnosticsSaved(state.savedFolder);
            needsAttemptReport = events.callbackFailures() > state.publishedCallbackFailures;
        }
        if (needsAttemptReport) {
            saveAttemptReport(state, events, diagnostics);
        }
        diagnostics.seal();
    }

    private void recordFailure(RunState state, PipelineEvents events, DiagnosticCollector diagnostics) {
        if (state.failure == null) {
            return;
        }
        if (state.outcome == PipelineStage.CANCELLED) {
            diagnostics.message(events.currentStage().name(), "ATTEMPT_CANCELLED",
                    report.diagnostics.DiagnosticEntry.Severity.INFO, state.failure.toString());
            if (state.failure.getSuppressed().length > 0) {
                diagnostics.failure("CLEANUP", "", "", state.failure);
            }
            return;
        }
        diagnostics.failure(events.currentStage().name(), "", "", state.failure);
    }

    private void saveAttemptReport(RunState state, PipelineEvents events, DiagnosticCollector diagnostics) {
        String runId = state.savedFolder == null ? "" : state.savedFolder.getFileName().toString();
        RunDiagnostics report = diagnostics.snapshot(runId, RunDiagnostics.Outcome.valueOf(state.outcome.name()));
        diagnostics.seal();

        boolean interrupted = Thread.interrupted();
        try {
            Path reportFolder = AttemptReports.save(report, state.resultsDirectory);
            int beforeNotification = events.callbackFailures();
            events.diagnosticsSaved(reportFolder);
            if (events.callbackFailures() != beforeNotification) {
                System.err.println("Diagnostics saved to " + reportFolder.toAbsolutePath());
            }
        } catch (IOException | RuntimeException reportFailure) {
            if (state.failure != null) {
                state.failure.addSuppressed(reportFailure);
            }
            System.err.println("Could not save attempt diagnostics: " + reportFailure);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static final class RunState {
        private PreparedInputs prepared;
        private RunWorkspace workspace;
        private MarkingScheme scheme;
        private PipelineStage outcome = PipelineStage.FAILED;
        private Throwable failure;
        private Path resultsDirectory;
        private Path savedFolder;
        private int publishedCallbackFailures;
        private final AtomicBoolean publicationWarning = new AtomicBoolean();
    }

    private static boolean close(AutoCloseable resource, PipelineListener listener, Throwable failure) {
        if (resource == null) {
            return true;
        }
        try {
            resource.close();
            return true;
        } catch (Exception cleanup) {
            if (failure != null) {
                failure.addSuppressed(cleanup);
            }
            listener.warn("CLEANUP_FAILURE", "Could not remove run scratch files: " + cleanup);
            return false;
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
        listener.log("Arrangement report: " + runConfig.reportFile().toAbsolutePath());
        return submissions;
    }

    private List<StudentResult> execute(List<Submission> submissions, MarkingScheme scheme, Roster roster,
            PipelineListener listener, DiagnosticCollector diagnostics) throws IOException {

        GradingEngine engine = new GradingEngine(scheme);
        List<TesterInfo> specs = scheme.allParts();
        int totalSteps = submissions.size() * specs.size();
        Progress progress = new Progress();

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
                futures.add(completed.submit(() -> {
                    List<model.ExecutionResult> runs = new ArrayList<>();
                    for (TesterInfo spec : specs) {
                        listener.checkCancelled();
                        model.ExecutionResult execution;
                        try {
                            execution = runOne(submission, spec, diagnostics);
                        } catch (RuntimeException | Error problem) {
                            if (!(problem instanceof CancellationException)) {
                                diagnostics.failure("TESTING", submission.getUsername(), spec.testerName(), problem);
                            }
                            throw problem;
                        }
                        diagnostics.executed(execution, spec);
                        runs.add(execution);
                        listener.checkCancelled();
                        synchronized (listener) {
                            listener.progress(progress.nextTest(), totalSteps,
                                    submission.getUsername() + " " + spec.testerName());
                        }
                    }
                    listener.checkCancelled();
                    StudentDetails details = StudentDetails.fromSubmission(submission.getUsername(),
                            submission.getStudentName(), submission.getStudentEmail(), config.emailDomain());
                    StudentResult result = engine.grade(submission.getUsername(),
                            roster.sectionOf(submission.getUsername()), runs, submission.getAnomalies())
                            .withDetails(details);
                    diagnostics.graded(result);
                    listener.graded(result, progress.nextStudent(), submissions.size());
                    return result;
                }));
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
        private int completedTests;
        private int completedStudents;

        synchronized int nextTest() {
            return ++completedTests;
        }

        synchronized int nextStudent() {
            return ++completedStudents;
        }
    }

    private model.ExecutionResult runOne(Submission submission, TesterInfo spec, DiagnosticCollector diagnostics) {
        String user = submission.getUsername();
        if (submission.getArrangedDir() == null) {
            String reason = submission.getAnomalies().stream()
                    .filter(a -> !a.autoFixed())
                    .map(Anomaly::type)
                    .map(AnomalyType::description)
                    .findFirst()
                    .orElse("Submission could not be arranged");
            return model.ExecutionResult.notRun(user, spec.testerName(), ExecutionStatus.MISSING_SOURCE, reason);
        }
        return executor().execute(user, submission.getArrangedDir().resolve(spec.question()), spec.testerFile(),
                evidence -> diagnostics.phase(user, spec, evidence));
    }

    private static String fmt(double marks) {
        return MarkMath.format(marks);
    }

}

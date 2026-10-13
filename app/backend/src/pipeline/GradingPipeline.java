package pipeline;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import config.AppConfig;
import execution.ProcessTestExecutor;
import execution.TestExecutor;
import grading.GradingEngine;
import grading.GradingRun;
import grading.MarkMath;
import grading.MarkingScheme;
import grading.ResultStore;
import grading.Roster;
import grading.StudentResult;
import grading.TesterSpec;
import model.Anomaly;
import model.AnomalyType;
import model.ExecutionResult;
import model.ExecutionStatus;
import model.Submission;
import report.ArrangementReport;
import validation.ArrangementPipeline;
import report.diagnostics.RunDiagnostics;

/**
 * Runs the whole batch: arrange submissions, find testers, run every tester for
 * every student, grade, and save the results.
 *
 * <p>Main controller. It calls each module through its public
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

    /** AI-assisted with Codex: inject module boundaries without changing production callers. */
    public GradingPipeline(AppConfig config, Path testersOverride,
            TestExecutor executor, RunPersistence persistence) {
        this.config = Objects.requireNonNull(config);
        this.testersOverride = testersOverride;
        this.executor = executor;
        this.persistence = persistence != null ? persistence
                : new RunPersistence() {
                    @Override public Path save(GradingRun run, Path report) throws IOException {
                        return new ResultStore(settings().resultsDir()).save(run, report);
                    }
                    @Override public Path save(GradingRun run, Path report, RunDiagnostics diagnostics) throws IOException {
                        return new ResultStore(settings().resultsDir()).save(run, report, diagnostics);
                    }
                    @Override public Path save(GradingRun run, Path report, RunDiagnostics diagnostics,
                            Consumer<IOException> postCommitWarning) throws IOException {
                        return new ResultStore(settings().resultsDir()).save(run, report, diagnostics, postCommitWarning);
                    }
                };
    }

    public synchronized GraderSettings settings() {
        if (settings == null) { settings = GraderSettings.from(config); }
        return settings;
    }

    private synchronized TestExecutor executor() {
        if (executor == null) {
            GraderSettings value = settings();
            executor = new ProcessTestExecutor(value.runTimeout(), value.compileTimeout(), value.maxOutputBytes(), value.maxHeap());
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

    /** AI-assisted with Codex: one terminal outcome, with cleanup after all work has stopped. */
    public Result run(PipelineListener listener, RunControl control) throws IOException {
        Objects.requireNonNull(listener);
        Objects.requireNonNull(control).start();
        DiagnosticCollector diagnostics = new DiagnosticCollector(config.optional("submissions.dir", ""));
        PipelineEvents events = new PipelineEvents(listener, control, diagnostics);
        PreparedInputs prepared = null;
        RunWorkspace workspace = null;
        PipelineStage outcome = PipelineStage.FAILED;
        Throwable failure = null;
        Path validatedResults = null;
        Path savedFolder = null;
        int publishedCallbackFailures = 0;
        AtomicBoolean publicationWarning = new AtomicBoolean();
        try {
            events.stage(PipelineStage.PREPARING);
            checkCancelled(events);
            GraderSettings runSettings = settings();
            prepared = PreparedInputs.prepare(config, runSettings, testersOverride, events);
            validatedResults = PreparedInputs.canonical(runSettings.resultsDir());
            workspace = RunWorkspace.create(config, prepared.archives, events);
            events.log("Found " + prepared.archives.size() + " submission(s) in " + config.submissionsDir());
            MarkingScheme scheme = prepared.scheme;
            for (TesterSpec spec : scheme.allParts()) {
                events.log(String.format("  %-6s %-12s %d test(s), %s mark(s)", spec.part(), spec.testerName(),
                        spec.testCount(), Double.isNaN(spec.maxMarks()) ? "unknown" : fmt(spec.maxMarks())));
            }
            scheme.partsWithUnknownMax().forEach(spec -> events.warn("UNKNOWN_MAXIMUM", "Maximum marks for " + spec.part()
                    + " could not be read from " + spec.testerFile().getFileName() + "; set grading.max."
                    + spec.part() + " in the config"));
            events.log("Marking scheme: " + scheme.allParts().size() + " tester(s), " + fmt(scheme.maxTotal())
                    + " marks in total");
            checkCancelled(events);
            events.stage(PipelineStage.ARRANGING);
            events.log("Run workspace: " + workspace.work);
            events.log("Arranged submissions: " + workspace.arranged);
            List<Submission> submissions = arrange(workspace.archives, workspace.config, events, diagnostics);
            checkCancelled(events);
            events.stage(PipelineStage.TESTING);
            List<StudentResult> results = execute(submissions, scheme, prepared.roster, events, diagnostics);
            checkCancelled(events);
            // Release disposable tester inputs before freezing the published report, including cleanup warnings.
            close(prepared, events, null);
            prepared = null;
            checkCancelled(events);
            control.beginSaving();
            events.stage(PipelineStage.SAVING);
            GradingRun run = GradingRun.create(config.submissionsDir().toAbsolutePath().toString(), results);
            RunDiagnostics publishedDiagnostics = diagnostics.snapshot(run.runId(), RunDiagnostics.Outcome.COMPLETED);
            publishedCallbackFailures = events.callbackFailures();
            Path saved = persistence.save(run, workspace.config.reportFile(), publishedDiagnostics, warning -> {
                publicationWarning.set(true);
                events.warn("PUBLICATION_CLEANUP_WARNING", "Grading results were published, but publication cleanup failed: " + warning);
            });
            savedFolder = saved;
            outcome = PipelineStage.COMPLETED;
            workspace.retain();
            run = new GradingRun(saved.getFileName().toString(), run.createdAt(), run.source(), run.students());
            events.log("Results saved to " + saved.toAbsolutePath());
            return new Result(run, saved, scheme, runSettings, publishedDiagnostics.withRunId(run.runId()));
        } catch (CancellationException cancelled) {
            failure = cancelled;
            outcome = PipelineStage.CANCELLED;
            throw cancelled;
        } catch (IOException | RuntimeException problem) {
            if (problem instanceof WorkerCleanupException && workspace != null) {
                workspace.retain();
                if (prepared != null) { prepared.retain(); }
                events.warn("Workers have not stopped; keeping their private workspace: " + workspace.work);
            }
            if (!(problem instanceof WorkerCleanupException) && !control.isSaving()
                    && (events.isCancelled() || Thread.currentThread().isInterrupted())) {
                CancellationException cancelled = new CancellationException("Grading was cancelled");
                cancelled.initCause(problem);
                failure = cancelled;
                outcome = PipelineStage.CANCELLED;
                throw cancelled;
            }
            PipelineException contextual = new PipelineException(events.currentStage(), problem);
            failure = contextual;
            throw contextual;
        } catch (Error error) {
            failure = error;
            throw error;
        } finally {
            boolean cleanupFailed = !close(workspace, events, failure);
            cleanupFailed |= !close(prepared, events, failure);
            control.finish();
            if (failure != null) {
                if (outcome == PipelineStage.CANCELLED) {
                    diagnostics.message(events.currentStage().name(), "ATTEMPT_CANCELLED",
                            report.diagnostics.DiagnosticEntry.Severity.INFO, failure.toString());
                    if (failure.getSuppressed().length > 0) { diagnostics.failure("CLEANUP", "", "", failure); }
                } else { diagnostics.failure(events.currentStage().name(), "", "", failure); }
            }
            events.stage(outcome);
            boolean attemptNeeded = outcome != PipelineStage.COMPLETED || cleanupFailed || publicationWarning.get()
                    || events.callbackFailures() > publishedCallbackFailures;
            if (!attemptNeeded && savedFolder != null) {
                events.diagnosticsSaved(savedFolder);
                attemptNeeded = events.callbackFailures() > publishedCallbackFailures;
            }
            if (attemptNeeded) {
                RunDiagnostics report = diagnostics.snapshot(savedFolder == null ? "" : savedFolder.getFileName().toString(),
                        RunDiagnostics.Outcome.valueOf(outcome.name()));
                diagnostics.seal();
                // Cancellation interrupts the coordinator; clear it only while retaining its diagnostic artifact.
                boolean interrupted = Thread.interrupted();
                try {
                    Path reportFolder = AttemptReports.save(report, validatedResults);
                    int beforeNotification = events.callbackFailures();
                    events.diagnosticsSaved(reportFolder);
                    if (events.callbackFailures() != beforeNotification) {
                        System.err.println("Diagnostics saved to " + reportFolder.toAbsolutePath());
                    }
                } catch (IOException | RuntimeException reportFailure) {
                    if (failure != null) { failure.addSuppressed(reportFailure); }
                    System.err.println("Could not save attempt diagnostics: " + reportFailure);
                } finally { if (interrupted) { Thread.currentThread().interrupt(); } }
            }
            diagnostics.seal();
        }
    }

    private static boolean close(AutoCloseable resource, PipelineListener listener, Throwable failure) {
        if (resource == null) { return true; }
        try { resource.close(); return true; }
        catch (Exception cleanup) {
            if (failure != null) { failure.addSuppressed(cleanup); }
            listener.warn("CLEANUP_FAILURE", "Could not remove run scratch files: " + cleanup);
            return false;
        }
    }

    private List<Submission> arrange(List<Path> archives, AppConfig runConfig, PipelineListener listener,
            DiagnosticCollector diagnostics) throws IOException {
        ArrangementPipeline arranger = new ArrangementPipeline(runConfig);
        List<Submission> submissions = new ArrayList<>();
        for (int i = 0; i < archives.size(); i++) {
            checkCancelled(listener);
            Submission submission = arranger.process(archives.get(i));
            diagnostics.arranged(submission);
            checkCancelled(listener);
            submissions.add(submission);
            long problems = submission.getAnomalies().stream().filter(a -> !a.autoFixed()).count();
            listener.progress(i + 1, archives.size(), submission.getUsername()
                    + (submission.getAnomalies().isEmpty() ? "" : " (" + submission.getAnomalies().size()
                            + " issue(s), " + problems + " need attention)"));
        }
        checkCancelled(listener);
        new ArrangementReport(System.out).writeCsv(submissions, runConfig.reportFile());
        listener.log("Arrangement report: " + runConfig.reportFile().toAbsolutePath());
        return submissions;
    }

    private List<StudentResult> execute(List<Submission> submissions, MarkingScheme scheme, Roster roster,
            PipelineListener listener, DiagnosticCollector diagnostics) throws IOException {

        GradingEngine engine = new GradingEngine(scheme);
        List<TesterSpec> specs = scheme.allParts();
        int totalSteps = submissions.size() * specs.size();
        AtomicInteger steps = new AtomicInteger();
        AtomicInteger graded = new AtomicInteger();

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
                checkCancelled(listener);
                futures.add(completed.submit(() -> {
                    List<ExecutionResult> runs = new ArrayList<>();
                    for (TesterSpec spec : specs) {
                        checkCancelled(listener);
                        ExecutionResult execution;
                        try { execution = runOne(submission, spec, diagnostics); }
                        catch (RuntimeException | Error problem) {
                            if (!(problem instanceof CancellationException)) {
                                diagnostics.failure("TESTING", submission.getUsername(), spec.testerName(), problem);
                            }
                            throw problem;
                        }
                        diagnostics.executed(execution, spec);
                        runs.add(execution);
                        checkCancelled(listener);
                        synchronized (listener) {
                            listener.progress(steps.incrementAndGet(), totalSteps,
                                    submission.getUsername() + " " + spec.testerName());
                        }
                    }
                    checkCancelled(listener);
                    StudentResult result = engine.grade(submission.getUsername(),
                            roster.sectionOf(submission.getUsername()), runs, submission.getAnomalies());
                    diagnostics.graded(result);
                    listener.graded(result, graded.incrementAndGet(), submissions.size());
                    return result;
                }));
            }
            List<StudentResult> results = new ArrayList<>();
            while (results.size() < submissions.size()) {
                checkCancelled(listener);
                Future<StudentResult> next = completed.poll(100, TimeUnit.MILLISECONDS);
                if (next != null) { results.add(next.get()); }
            }
            checkCancelled(listener);
            return results;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            CancellationException cancelled = new CancellationException("Grading was interrupted");
            cancelled.initCause(e);
            failure = cancelled;
            throw cancelled;
        } catch (ExecutionException e) {
            failure = e.getCause();
            if (e.getCause() instanceof CancellationException cancelled) { throw cancelled; }
            if (e.getCause() instanceof Error error) { throw error; }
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
                if (failure != null) { cleanup.addSuppressed(failure); }
                throw cleanup;
            }
        }
    }

    /** Wait for resource owners before any workspace deletion, retaining the caller's interrupt. */
    private static boolean awaitWorkers(ExecutorService pool) {
        boolean interrupted = Thread.interrupted();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        try {
            while (!pool.isTerminated()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) { return false; }
                try { pool.awaitTermination(remaining, TimeUnit.NANOSECONDS); }
                catch (InterruptedException e) { interrupted = true; }
            }
            return true;
        } finally { if (interrupted) { Thread.currentThread().interrupt(); } }
    }

    private static final class WorkerCleanupException extends IOException {
        private static final long serialVersionUID = 1L;
        WorkerCleanupException(String message) { super(message); }
    }

    private ExecutionResult runOne(Submission submission, TesterSpec spec, DiagnosticCollector diagnostics) {
        String user = submission.getUsername();
        if (submission.getArrangedDir() == null) {
            String reason = submission.getAnomalies().stream()
                    .filter(a -> !a.autoFixed())
                    .map(Anomaly::type)
                    .map(AnomalyType::description)
                    .findFirst()
                    .orElse("Submission could not be arranged");
            return ExecutionResult.notRun(user, spec.testerName(), ExecutionStatus.MISSING_SOURCE, reason);
        }
        return executor().execute(user, submission.getArrangedDir().resolve(spec.question()), spec.testerFile(),
                evidence -> diagnostics.phase(user, spec, evidence));
    }

    private static void checkCancelled(PipelineListener listener) {
        if (listener.isCancelled() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Grading was cancelled");
        }
    }

    private static String fmt(double marks) {
        return MarkMath.format(marks);
    }

}

package pipeline;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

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

/**
 * Runs the whole batch: arrange submissions, find testers, run every tester for
 * every student, grade, and save the results.
 *
 * <p>Skeleton of the Main Controller. It calls each module through its public
 * entry point so modules can be swapped without touching the user interfaces,
 * which only see {@link #run} and {@link PipelineListener}.
 */
public final class GradingPipeline {

    private final AppConfig config;
    private final GraderSettings settings;
    private final Path testersOverride;
    private final TestExecutor executor;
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
        this.settings = GraderSettings.from(config);
        this.testersOverride = testersOverride;
        this.executor = executor != null ? executor
                : new ProcessTestExecutor(settings.runTimeout(), settings.compileTimeout(), settings.maxOutputBytes(), settings.maxHeap());
        this.persistence = persistence != null ? persistence
                : (run, report) -> new ResultStore(settings.resultsDir()).save(run);
    }

    public GraderSettings settings() {
        return settings;
    }

    /** Outcome of a run: the graded results and the folder they were saved to. */
    public record Result(GradingRun run, Path savedTo, MarkingScheme scheme, GraderSettings settings) {
    }

    public Result run(PipelineListener listener) throws IOException {
        listener.stage("Preparing inputs");
        try (PreparedInputs prepared = PreparedInputs.prepare(config, settings, testersOverride, listener);
                RunWorkspace workspace = RunWorkspace.create(config, prepared.archives, listener)) {
            listener.log("Found " + prepared.archives.size() + " submission(s) in " + config.submissionsDir());
            MarkingScheme scheme = prepared.scheme;
            for (TesterSpec spec : scheme.allParts()) {
                listener.log(String.format("  %-6s %-12s %d test(s), %s mark(s)", spec.part(), spec.testerName(),
                        spec.testCount(), Double.isNaN(spec.maxMarks()) ? "unknown" : fmt(spec.maxMarks())));
            }
            scheme.partsWithUnknownMax().forEach(spec -> listener.warn("Maximum marks for " + spec.part()
                    + " could not be read from " + spec.testerFile().getFileName() + "; set grading.max."
                    + spec.part() + " in the config"));
            listener.log("Marking scheme: " + scheme.allParts().size() + " tester(s), " + fmt(scheme.maxTotal())
                    + " marks in total");
            listener.stage("Arranging submissions");
            listener.log("Run workspace: " + workspace.work);
            listener.log("Arranged submissions: " + workspace.arranged);
            List<Submission> submissions = arrange(workspace.archives, workspace.config, listener);
            listener.stage("Running testers");
            List<StudentResult> results = execute(submissions, scheme, prepared.roster, listener);
            listener.stage("Saving results");
            GradingRun run = GradingRun.create(config.submissionsDir().toAbsolutePath().toString(), results);
            Path saved = persistence.save(run, workspace.config.reportFile());
            workspace.retain();
            run = new GradingRun(saved.getFileName().toString(), run.createdAt(), run.source(), run.students());
            listener.log("Results saved to " + saved.toAbsolutePath());
            return new Result(run, saved, scheme, settings);
        }
    }

    private List<Submission> arrange(List<Path> archives, AppConfig runConfig, PipelineListener listener) throws IOException {
        ArrangementPipeline arranger = new ArrangementPipeline(runConfig);
        List<Submission> submissions = new ArrayList<>();
        for (int i = 0; i < archives.size(); i++) {
            checkCancelled(listener);
            Submission submission = arranger.process(archives.get(i));
            submissions.add(submission);
            long problems = submission.getAnomalies().stream().filter(a -> !a.autoFixed()).count();
            listener.progress(i + 1, archives.size(), submission.getUsername()
                    + (submission.getAnomalies().isEmpty() ? "" : " (" + submission.getAnomalies().size()
                            + " issue(s), " + problems + " need attention)"));
        }
        new ArrangementReport(System.out).writeCsv(submissions, runConfig.reportFile());
        listener.log("Arrangement report: " + runConfig.reportFile().toAbsolutePath());
        return submissions;
    }

    private List<StudentResult> execute(List<Submission> submissions, MarkingScheme scheme, Roster roster,
            PipelineListener listener) throws IOException {

        GradingEngine engine = new GradingEngine(scheme);
        List<TesterSpec> specs = scheme.allParts();
        int totalSteps = submissions.size() * specs.size();
        AtomicInteger steps = new AtomicInteger();
        AtomicInteger graded = new AtomicInteger();

        ExecutorService pool = Executors.newFixedThreadPool(settings.threads(), runnable -> {
            Thread t = new Thread(runnable, "grader");
            t.setDaemon(true);
            return t;
        });
        try {
            List<Future<StudentResult>> futures = new ArrayList<>();
            for (Submission submission : submissions) {
                futures.add(pool.submit(() -> {
                    List<ExecutionResult> runs = new ArrayList<>();
                    for (TesterSpec spec : specs) {
                        checkCancelled(listener);
                        runs.add(runOne(submission, spec));
                        listener.progress(steps.incrementAndGet(), totalSteps,
                                submission.getUsername() + " " + spec.testerName());
                    }
                    StudentResult result = engine.grade(submission.getUsername(),
                            roster.sectionOf(submission.getUsername()), runs, submission.getAnomalies());
                    listener.graded(result, graded.incrementAndGet(), submissions.size());
                    return result;
                }));
            }
            List<StudentResult> results = new ArrayList<>();
            for (Future<StudentResult> future : futures) {
                results.add(future.get());
            }
            return results;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Grading was interrupted");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof CancellationException cancelled) {
                throw cancelled;
            }
            throw new IOException("Grading failed: " + e.getCause(), e.getCause());
        } finally {
            pool.shutdownNow();
        }
    }

    private ExecutionResult runOne(Submission submission, TesterSpec spec) {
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
        return executor.execute(user, submission.getArrangedDir().resolve(spec.question()), spec.testerFile());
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

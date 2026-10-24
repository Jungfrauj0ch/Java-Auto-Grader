package grader;

import filesystem.FileTree;

import java.util.*;
import execution.TestExecutor;
import grading.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import model.*;
import report.diagnostics.*;

public final class PipelineAttemptDiagnosticsTest {
    private static int checks;
    public static void main(String[] args) throws Exception {
        for (String scenario : new String[] {"settings", "unsafe-results", "execution", "saving", "cancel"}) {
            try (PipelineFixture f = new PipelineFixture()) {
                Path original = f.student("student");
                byte[] bytes = Files.readAllBytes(original);
                AtomicReference<Path> folder = new AtomicReference<>();
                PipelineListener listener = new PipelineListener() {
                    @Override public void diagnosticsSaved(Path value) { folder.set(value); }
                };
                var config = scenario.equals("settings") ? f.config.with("execution.threads", "0")
                        : scenario.equals("unsafe-results") ? f.config.with("results.dir", f.submissions.toString()) : f.config;
                RunControl control = new RunControl();
                if (scenario.equals("cancel")) { control.requestCancellation(); }
                try {
                    new GradingPipeline(config, null, (user, question, tester) -> {
                        if (scenario.equals("execution")) { throw new IllegalStateException("fixture infrastructure failure"); }
                        return PipelineFixture.passed(user, question, tester);
                    }, (run, report) -> { throw new IOException("fixture saving failure"); }).run(listener, control);
                    throw new AssertionError("failed attempt returned success");
                } catch (PipelineException expected) {
                    check(!scenario.equals("cancel") && expected.getCause() != null, "original failure preserved");
                } catch (CancellationException expected) { check(scenario.equals("cancel"), "cancellation classification"); }
                finally { Thread.interrupted(); }
                Path reportFolder = folder.get();
                check(reportFolder != null && Files.isRegularFile(reportFolder.resolve("diagnostics.txt")), "diagnostic path delivered: " + scenario);
                try {
                    var report = DiagnosticsIO.read(reportFolder);
                    check(report.coverage() == RunDiagnostics.Coverage.PARTIAL && report.runId().isEmpty(), "attempt not advertised as complete grades");
                    check(report.outcome() == (scenario.equals("cancel") ? RunDiagnostics.Outcome.CANCELLED : RunDiagnostics.Outcome.FAILED), "terminal outcome");
                    check(new ResultStore(f.root.resolve("results")).listRuns().isEmpty(), "attempt excluded from history");
                    check(java.util.Arrays.equals(bytes, Files.readAllBytes(original)), "failed run leaves original submission intact");
                    if (scenario.equals("settings") || scenario.equals("unsafe-results") || scenario.equals("cancel")) {
                        check(!reportFolder.startsWith(f.root), "unvalidated output uses private temporary fallback");
                    } else {
                        check(reportFolder.startsWith(f.root.resolve("results/.attempts")), "validated attempts use separate storage");
                    }
                    if (scenario.equals("execution")) {
                        boolean hasWorkerContext = false;
                        for (var e : report.entries()) {
                            if (e.student().equals("student")
                                && e.tester().equals("Q1aTester") && e.detail().contains("fixture infrastructure failure")) {
                                hasWorkerContext = true;
                                break;
                            }
                        }
                        check(hasWorkerContext,
                                "failed worker context retained");
                    }
                } finally { if (!reportFolder.startsWith(f.root)) { FileTree.deleteRecursively(reportFolder); } }
            }
        }
        cancelledProcessEvidence();
        postPublicationCallbackFailure();
        cancellationPollingFailure();
        postPublicationStorageWarning();
        System.out.println("PipelineAttemptDiagnosticsTest: " + checks + " checks passed.");
    }

    /** A persistence warning produces a separate successful-attempt report, never changed grades or snapshots. */
    private static void postPublicationStorageWarning() throws Exception {
        for (boolean failingListener : new boolean[] {false, true}) {
            try (PipelineFixture fixture = new PipelineFixture()) {
                fixture.student("student");
                ResultStore store = new ResultStore(fixture.root.resolve("results"));
                IOException cleanupWarning = new IOException("fixture committed publication cleanup failure");
                AtomicReference<Path> operationalReport = new AtomicReference<>();
                Map<Path, byte[]> publishedBytes = new HashMap<>();
                RunPersistence persistence = new RunPersistence() {
                    @Override public Path save(GradingRun run, Path arrangement) throws IOException {
                        return store.save(run, arrangement);
                    }
                    @Override public Path save(GradingRun run, Path arrangement, RunDiagnostics diagnostics,
                            Consumer<IOException> warning) throws IOException {
                        Path saved = store.save(run, arrangement, diagnostics);
                        {
                            var files = FileTree.walk(saved);
                            for (Path file : files) {
                if (!Files.isRegularFile(file)) { continue; }
                                publishedBytes.put(file, Files.readAllBytes(file));
                            }
                        }
                        warning.accept(cleanupWarning);
                        return saved;
                    }
                };
                var result = new GradingPipeline(fixture.config, null, PipelineFixture::passed, persistence)
                        .run(new PipelineListener() {
                            @Override public void warn(String code, String message) {
                                if (failingListener && code.equals("PUBLICATION_CLEANUP_WARNING")) {
                                    throw new IllegalStateException("fixture warning UI failure");
                                }
                            }
                            @Override public void diagnosticsSaved(Path folder) { operationalReport.set(folder); }
                        });
                check(store.load(result.savedTo()).equals(result.run()), "late storage warning preserves successful grading");
                check(store.listRuns().equals(java.util.List.of(result.savedTo())), "late warning does not create a second graded run");
                check(store.loadDiagnostics(result.savedTo()).equals(result.diagnostics()), "returned and published diagnostic snapshots stay identical");
                boolean hasNoLateWarning = true;
                for (var e : result.diagnostics().entries()) {
                    if (e.code().equals("PUBLICATION_CLEANUP_WARNING")) {
                        hasNoLateWarning = false;
                        break;
                    }
                }
                check(hasNoLateWarning,
                        "late warning cannot be inserted into already-published snapshot");
                check(operationalReport.get().startsWith(store.root().resolve(".attempts")), "late warning saved outside graded run directory");
                var linked = DiagnosticsIO.read(operationalReport.get());
                check(linked.outcome() == RunDiagnostics.Outcome.COMPLETED && linked.runId().equals(result.run().runId()),
                        "operational report retains committed outcome and saved-run identity");
                check(linked.attemptId().equals(result.diagnostics().attemptId()), "operational report retains the same attempt identity");
                long publicationWarnings = 0;
                for (var e : linked.entries()) {
                    if (e.code().equals("PUBLICATION_CLEANUP_WARNING")
                        && e.detail().contains(cleanupWarning.toString())) {
                        publicationWarnings++;
                    }
                }
                check(publicationWarnings == 1, "actual publication warning recorded once");
                boolean hasListenerFailure = false;
                for (var e : linked.entries()) {
                    if (e.code().equals("LISTENER_FAILURE")) {
                        hasListenerFailure = true;
                        break;
                    }
                }
                check(hasListenerFailure == failingListener,
                        "a broken warning UI is also retained without failing grading");
                for (var before : publishedBytes.entrySet()) {
                    check(Arrays.equals(before.getValue(), Files.readAllBytes(before.getKey())),
                            "late report leaves published bytes untouched: " + before.getKey().getFileName());
                }
            }
        }
    }

    /** Broken cancellation polling is recorded once, preserves primary errors and keeps token cancellation usable. */
    private static void cancellationPollingFailure() throws Exception {
        for (String scenario : new String[] {"success", "primary-failure", "token-cancel"}) {
            try (PipelineFixture fixture = new PipelineFixture()) {
                fixture.student("student");
                AtomicInteger polls = new AtomicInteger();
                AtomicReference<Path> folder = new AtomicReference<>();
                RunControl control = new RunControl();
                IllegalStateException primary = new IllegalStateException("original worker failure");
                PipelineListener listener = new PipelineListener() {
                    @Override public boolean isCancelled() {
                        polls.incrementAndGet();
                        throw new IllegalStateException("broken cancellation polling");
                    }
                    @Override public void stage(PipelineStage stage) {
                        if (scenario.equals("token-cancel") && stage == PipelineStage.ARRANGING) { control.requestCancellation(); }
                    }
                    @Override public void diagnosticsSaved(Path path) { folder.set(path); }
                };
                try {
                    var result = new GradingPipeline(fixture.config, null, (user, question, tester) -> {
                        if (scenario.equals("primary-failure")) { throw primary; }
                        return PipelineFixture.passed(user, question, tester);
                    }, null).run(listener, control);
                    check(scenario.equals("success"), "only the successful scenario returns a graded run");
                    check(new ResultStore(result.settings().resultsDir()).load(result.savedTo()).equals(result.run()),
                            "polling failure does not prevent publishing valid grades");
                } catch (PipelineException failure) {
                    check(scenario.equals("primary-failure"), "infrastructure error is not reclassified by polling failure");
                    Throwable cause = failure;
                    while (cause != primary && cause.getCause() != null) { cause = cause.getCause(); }
                    check(cause == primary, "original failure object remains in the causal chain");
                } catch (CancellationException expected) {
                    check(scenario.equals("token-cancel"), "RunControl cancellation works after polling is disabled");
                } finally { Thread.interrupted(); }
                check(polls.get() == 1, "failing cancellation callback is never invoked again");
                var diagnostics = DiagnosticsIO.read(folder.get());
                long pollingFailures = 0;
                for (var e : diagnostics.entries()) {
                    if (e.code().equals("LISTENER_FAILURE")
                        && e.detail().contains("cancellation polling")) {
                        pollingFailures++;
                    }
                }
                check(pollingFailures == 1, "exactly one polling failure is retained");
                check(diagnostics.outcome() == (scenario.equals("success") ? RunDiagnostics.Outcome.COMPLETED
                        : scenario.equals("token-cancel") ? RunDiagnostics.Outcome.CANCELLED : RunDiagnostics.Outcome.FAILED),
                        "attempt outcome reflects grading rather than listener failure");
                if (!scenario.equals("success")) {
                    check(new ResultStore(fixture.root.resolve("results")).listRuns().isEmpty(), "failed/cancelled attempt publishes no grades");
                }
            }
        }
    }

    private static void cancelledProcessEvidence() throws Exception {
        try (PipelineFixture f = new PipelineFixture()) {
            f.student("student");
            RunControl control = new RunControl();
            CountDownLatch started = new CountDownLatch(1);
            AtomicReference<Path> folder = new AtomicReference<>();
            TestExecutor executor = new TestExecutor() {
                @Override public ExecutionResult execute(String user, Path question, Path tester) { throw new AssertionError("observer overload required"); }
                @Override public ExecutionResult execute(String user, Path question, Path tester, Consumer<ProcessEvidence> observer) {
                    started.countDown();
                    try { new CountDownLatch(1).await(); throw new AssertionError("worker did not cancel"); }
                    catch (InterruptedException expected) {
                        observer.accept(new ProcessEvidence("EXECUTION", "CANCELLED", -1, 42, false, false,
                                "partial stdout", "partial stderr"));
                        Thread.currentThread().interrupt();
                        throw new CancellationException("fixture interrupted");
                    }
                }
            };
            var owner = Executors.newSingleThreadExecutor();
            try {
                var future = owner.submit(() -> new GradingPipeline(f.config, null, executor, null).run(new PipelineListener() {
                    @Override public void diagnosticsSaved(Path path) { folder.set(path); }
                }, control));
                check(started.await(5, TimeUnit.SECONDS), "worker started");
                check(control.requestCancellation(), "cancellation accepted");
                try { future.get(10, TimeUnit.SECONDS); throw new AssertionError("cancelled attempt succeeded"); }
                catch (ExecutionException expected) { check(expected.getCause() instanceof CancellationException, "cancel exception preserved"); }
                var report = DiagnosticsIO.read(folder.get());
                Optional<DiagnosticEntry> cancelledEntry = Optional.empty();
                for (var e : report.entries()) {
                    if (e.code().equals("EXECUTION_CANCELLED")) {
                        cancelledEntry = Optional.of(e);
                        break;
                    }
                }
                var evidence = cancelledEntry.orElseThrow();
                check(evidence.evidence().get("stderr").equals("partial stderr"), "interrupted process evidence survived");
                check(report.outcome() == RunDiagnostics.Outcome.CANCELLED, "report finalized after interrupted worker stopped");
            } finally { owner.shutdownNow(); owner.awaitTermination(5, TimeUnit.SECONDS); }
        }
    }

    private static void postPublicationCallbackFailure() throws Exception {
        try (PipelineFixture f = new PipelineFixture()) {
            f.student("student");
            AtomicReference<Path> operationalReport = new AtomicReference<>();
            var result = new GradingPipeline(f.config, null, PipelineFixture::passed, null).run(new PipelineListener() {
                @Override public void stage(PipelineStage stage) {
                    if (stage == PipelineStage.COMPLETED) { throw new IllegalStateException("fixture callback failure after publication"); }
                }
                @Override public void diagnosticsSaved(Path path) { operationalReport.set(path); }
            });
            ResultStore store = new ResultStore(result.settings().resultsDir());
            check(store.load(result.savedTo()).equals(result.run()), "published grades remain successful");
            check(store.loadDiagnostics(result.savedTo()).equals(result.diagnostics()), "published diagnostic snapshot unchanged");
            check(!operationalReport.get().equals(result.savedTo()), "late warning saved in linked attempt report");
            var report = DiagnosticsIO.read(operationalReport.get());
            check(report.runId().equals(result.run().runId()) && report.outcome() == RunDiagnostics.Outcome.COMPLETED,
                    "late warning retains committed outcome and link");
            boolean hasLateCallbackError = false;
            for (var e : report.entries()) {
                if (e.code().equals("LISTENER_FAILURE")) {
                    hasLateCallbackError = true;
                    break;
                }
            }
            check(hasLateCallbackError, "late callback error recorded");
        }
    }

    private static void check(boolean condition, String message) { PipelineFixture.require(condition, message); checks++; }
}

package pipeline;

import filesystem.FileTree;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** AI-assisted with Codex: coordinated gates cover cancellation races without timing-based sleeps. */
public final class PipelineCancellationTest {
    private static int checks;
    public static void main(String[] args) throws Exception {
        try (PipelineFixture f = new PipelineFixture()) {
            f.student("student.example.2025");
            AtomicInteger saves = new AtomicInteger();
            RunPersistence persistence = (run, report) -> { saves.incrementAndGet(); return Path.of("20261013-100000"); };
            RunControl before = new RunControl();
            check(before.requestCancellation(), "pre-start cancel accepted");
            cancelled(() -> new GradingPipeline(f.config, null, PipelineFixture::passed, persistence).run(PipelineListener.NONE, before));
            check(!Files.exists(f.root.resolve("work")), "pre-cancel created workspace");
            check(!before.requestCancellation(), "finished token accepted cancellation");

            RunControl preparing = new RunControl();
            cancelled(() -> new GradingPipeline(f.config, null, PipelineFixture::passed, persistence).run(new PipelineListener() {
                @Override public void stage(PipelineStage stage) { if (stage == PipelineStage.PREPARING) { preparing.requestCancellation(); } }
            }, preparing));
            check(!Files.exists(f.root.resolve("work")), "preparing cancellation arranged files");

            RunControl arranging = new RunControl();
            cancelled(() -> new GradingPipeline(f.config, null, PipelineFixture::passed, persistence).run(new PipelineListener() {
                @Override public void stage(PipelineStage stage) { if (stage == PipelineStage.ARRANGING) { arranging.requestCancellation(); } }
            }, arranging));

            AtomicBoolean compatibilityCancel = new AtomicBoolean();
            cancelled(() -> new GradingPipeline(f.config, null, PipelineFixture::passed, persistence).run(new PipelineListener() {
                @Override public void graded(grading.StudentResult result, int done, int total) { compatibilityCancel.set(true); }
                @Override public boolean isCancelled() { return compatibilityCancel.get(); }
            }));
            check(saves.get() == 0, "final tester cancellation reached persistence");

            RunControl active = new RunControl();
            CountDownLatch entered = new CountDownLatch(1);
            AtomicInteger running = new AtomicInteger();
            AtomicReference<Path> questionPath = new AtomicReference<>();
            List<PipelineStage> stages = new ArrayList<>();
            var owner = Executors.newSingleThreadExecutor();
            try {
                var task = owner.submit(() -> new GradingPipeline(f.config, null, (user, question, tester) -> {
                    questionPath.set(question);
                    running.incrementAndGet();
                    entered.countDown();
                    try {
                        new CountDownLatch(1).await();
                        throw new AssertionError("blocking tester completed without interruption");
                    } catch (InterruptedException expected) {
                        Thread.currentThread().interrupt();
                        PipelineFixture.require(Files.isRegularFile(question.resolve("Q1a.java")), "workspace deleted while worker owns it");
                        throw new CancellationException("cancelled tester");
                    } finally { running.decrementAndGet(); }
                }, persistence).run(new PipelineListener() {
                    @Override public void stage(PipelineStage stage) { stages.add(stage); }
                }, active));
                check(entered.await(5, TimeUnit.SECONDS), "tester did not start");
                check(active.requestCancellation(), "active cancellation refused");
                try { task.get(5, TimeUnit.SECONDS); throw new AssertionError("cancelled batch succeeded"); }
                catch (ExecutionException expected) { check(expected.getCause() instanceof CancellationException, "wrong cancellation outcome"); }
                check(running.get() == 0, "cancel reported before worker stopped");
                check(!Files.exists(questionPath.get()), "cancelled workspace not cleaned");
                check(stages.get(stages.size() - 1) == PipelineStage.CANCELLED
                        && stages.stream().filter(PipelineStage::terminal).count() == 1, "cancel terminal event wrong");
            } finally { owner.shutdownNow(); owner.awaitTermination(5, TimeUnit.SECONDS); }
            check(saves.get() == 0, "active cancellation saved a run");

            RunControl saving = new RunControl();
            AtomicBoolean rejected = new AtomicBoolean();
            var result = new GradingPipeline(f.config, null, PipelineFixture::passed, persistence).run(new PipelineListener() {
                @Override public void stage(PipelineStage stage) {
                    if (stage == PipelineStage.SAVING) {
                        PipelineFixture.require(saving.isSaving(), "save event emitted before cancellation gate closed");
                        rejected.set(!saving.requestCancellation());
                    }
                }
            }, saving);
            check(rejected.get() && saves.get() == 1, "save boundary accepted cancellation or skipped publication");
            check(result.run().students().size() == 1 && !saving.requestCancellation(), "completed result unavailable");
            check(!Thread.currentThread().isInterrupted(), "refused cancellation interrupted saving thread");
            new GradingPipeline(f.config, null, PipelineFixture::passed, persistence).run(PipelineListener.NONE);
            check(saves.get() == 2, "run after cancellation did not complete");
        }
        uncooperativeWorkerRetainsInputs();
        System.out.println("PipelineCancellationTest: " + checks + " checks passed.");
    }

    private static void uncooperativeWorkerRetainsInputs() throws Exception {
        Path testerScratch = null;
        try (PipelineFixture f = new PipelineFixture()) {
            f.student("student.example.2025");
            Path testerZip = PipelineFixture.zip(f.root.resolve("testers.zip"), "Q1aTester.java",
                    Files.readString(f.testers.resolve("Q1aTester.java")));
            RunControl control = new RunControl();
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch stopped = new CountDownLatch(1);
            AtomicReference<Path> testerPath = new AtomicReference<>();
            AtomicReference<Path> questionPath = new AtomicReference<>();
            var owner = Executors.newSingleThreadExecutor();
            try {
                var task = owner.submit(() -> new GradingPipeline(f.config, testerZip, (user, question, tester) -> {
                    testerPath.set(tester); questionPath.set(question); entered.countDown();
                    try {
                        boolean released = false;
                        while (!released) {
                            try { release.await(); released = true; }
                            catch (InterruptedException ignored) { /* Deliberately emulate a faulty module. */ }
                        }
                        return PipelineFixture.passed(user, question, tester);
                    } finally { stopped.countDown(); }
                }, (run, report) -> { throw new AssertionError("unstopped worker published results"); })
                        .run(PipelineListener.NONE, control));
                check(entered.await(5, TimeUnit.SECONDS), "faulty worker did not start");
                testerScratch = testerPath.get().getParent().getParent();
                check(control.requestCancellation(), "faulty worker cancellation refused");
                try { task.get(15, TimeUnit.SECONDS); throw new AssertionError("unstopped worker reported cancellation complete"); }
                catch (ExecutionException expected) {
                    check(expected.getCause() instanceof PipelineException
                            && expected.getCause().getMessage().contains("workers did not stop"), "unstopped worker failure missing");
                }
                check(Files.isRegularFile(testerPath.get()), "active tester scratch was deleted");
                check(Files.isRegularFile(questionPath.get().resolve("Q1a.java")), "active arranged files were deleted");
            } finally {
                release.countDown();
                PipelineFixture.require(stopped.await(5, TimeUnit.SECONDS), "test worker did not stop after release");
                owner.shutdownNow(); owner.awaitTermination(5, TimeUnit.SECONDS);
            }
        } finally {
            if (testerScratch != null) { FileTree.deleteRecursively(testerScratch); }
        }
    }

    private static void cancelled(Attempt attempt) throws Exception {
        try { attempt.run(); throw new AssertionError("cancelled run succeeded"); }
        catch (CancellationException expected) { checks++; }
        finally { Thread.interrupted(); }
    }
    private static void check(boolean ok, String message) { PipelineFixture.require(ok, message); checks++; }
    @FunctionalInterface private interface Attempt { void run() throws Exception; }
}

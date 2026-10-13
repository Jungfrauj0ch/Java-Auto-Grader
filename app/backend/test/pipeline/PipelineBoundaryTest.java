package pipeline;

import grading.ResultStore;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicInteger;

/** AI-assisted with Codex: integration through real arrangement and controllable module boundaries. */
public final class PipelineBoundaryTest {
    public static void main(String[] args) throws Exception {
        try (PipelineFixture fixture = new PipelineFixture()) {
            fixture.student("student.example.2025");
            AtomicInteger executions = new AtomicInteger();
            AtomicInteger saves = new AtomicInteger();
            GradingPipeline pipeline = new GradingPipeline(fixture.config, null, (user, question, tester) -> {
                PipelineFixture.require(Files.isRegularFile(question.resolve("Q1a.java")), "arrangement before execution");
                executions.incrementAndGet();
                return PipelineFixture.passed(user, question, tester);
            }, (run, report) -> {
                PipelineFixture.require(Files.isRegularFile(report), "arrangement diagnostic ready at save");
                saves.incrementAndGet();
                return new ResultStore(fixture.root.resolve("results")).save(run);
            });
            var result = pipeline.run(PipelineListener.NONE);
            PipelineFixture.require(executions.get() == 1 && saves.get() == 1, "execute/save once");
            PipelineFixture.require(result.run().students().get(0).total() == 1, "existing marking rules used");
            PipelineFixture.require(result.settings().equals(pipeline.settings()), "settings snapshot returned");
            PipelineFixture.require(new ResultStore(fixture.root.resolve("results")).load(result.savedTo())
                    .equals(result.run()), "returned and reopened identities/results agree");
            try {
                new GradingPipeline(fixture.config, null, PipelineFixture::passed, (run, report) -> {
                    throw new IOException("injected storage failure");
                }).run(PipelineListener.NONE);
                throw new AssertionError("save failure reported success");
            } catch (IOException expected) {
                PipelineFixture.require(expected.getMessage().contains("injected storage failure"), "save cause retained");
            }
        }
        System.out.println("PipelineBoundaryTest: 7 checks passed.");
    }
}

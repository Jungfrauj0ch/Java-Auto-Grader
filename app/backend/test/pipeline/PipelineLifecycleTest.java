package pipeline;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import model.ExecutionResult;
import model.ExecutionStatus;

/** AI-assisted with Codex: failure classification and progress remain truthful across parallel students. */
public final class PipelineLifecycleTest {
    public static void main(String[] args) throws Exception {
        int checks = 0;
        try (PipelineFixture f = new PipelineFixture()) {
            f.student("good.example.2025"); f.student("compile.example.2025"); f.student("timeout.example.2025");
            List<PipelineStage> stages = new ArrayList<>();
            List<Integer> progress = new ArrayList<>();
            var students = new HashSet<String>();
            PipelineListener listener = new PipelineListener() {
                PipelineStage current;
                @Override public void stage(PipelineStage stage) { current = stage; stages.add(stage); }
                @Override public void progress(int done, int total, String message) {
                    if (current == PipelineStage.TESTING) { progress.add(done); }
                }
                @Override public void graded(grading.StudentResult result, int done, int total) {
                    PipelineFixture.require(students.add(result.username()), "duplicate student callback");
                    PipelineFixture.require(done == students.size() && total == 3, "student counters out of order");
                }
            };
            var result = new GradingPipeline(f.config, null, (user, question, tester) -> {
                if (user.startsWith("compile")) {
                    return new ExecutionResult(user, "Q1aTester", ExecutionStatus.COMPILE_ERROR, -1, "", "", "Q1a.java: error", 1, false);
                }
                if (user.startsWith("timeout")) {
                    return new ExecutionResult(user, "Q1aTester", ExecutionStatus.TIMEOUT, -1, "Test 1: sample\nPassed\n", "", "", 1000, false);
                }
                return PipelineFixture.passed(user, question, tester);
            }, (run, report) -> Path.of("20261013-100000")).run(listener);
            PipelineFixture.require(stages.equals(List.of(PipelineStage.PREPARING, PipelineStage.ARRANGING,
                    PipelineStage.TESTING, PipelineStage.SAVING, PipelineStage.COMPLETED)), "unexpected lifecycle: " + stages); checks++;
            PipelineFixture.require(progress.equals(List.of(1, 2, 3)), "parallel progress regressed: " + progress); checks++;
            PipelineFixture.require(students.size() == 3 && result.run().students().size() == 3, "bad student aborted batch"); checks++;
            PipelineFixture.require(result.run().student("compile.example.2025").orElseThrow().total() == 0, "compile failure marking changed"); checks++;
            PipelineFixture.require(result.run().student("timeout.example.2025").orElseThrow().total() == 1, "partial timeout credit changed"); checks++;
        }
        try (PipelineFixture f = new PipelineFixture()) {
            f.student("student.example.2025");
            for (boolean saving : List.of(false, true)) {
                List<PipelineStage> stages = new ArrayList<>();
                try {
                    new GradingPipeline(f.config, null, (user, question, tester) -> {
                        if (!saving) { throw new IllegalStateException("executor infrastructure failed"); }
                        return PipelineFixture.passed(user, question, tester);
                    }, (run, report) -> { throw new IOException("storage failed"); }).run(new PipelineListener() {
                        @Override public void stage(PipelineStage stage) { stages.add(stage); }
                    });
                    throw new AssertionError("infrastructure failure became success");
                } catch (PipelineException expected) {
                    PipelineFixture.require(expected.stage() == (saving ? PipelineStage.SAVING : PipelineStage.TESTING), "wrong failed stage"); checks++;
                    PipelineFixture.require(expected.getCause() != null && expected.getMessage().contains("failed"), "missing failure cause"); checks++;
                    PipelineFixture.require(stages.get(stages.size() - 1) == PipelineStage.FAILED
                            && stages.stream().filter(PipelineStage::terminal).count() == 1, "wrong terminal outcome"); checks++;
                }
            }
        }
        System.out.println("PipelineLifecycleTest: " + checks + " checks passed.");
    }
}

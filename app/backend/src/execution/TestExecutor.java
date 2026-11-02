package execution;

import java.util.*;
import java.nio.file.Path;
import java.util.function.Consumer;

import model.*;
import marking.TesterInfo;

/*
 * Compiles one tester against one student's question folder and runs it.
 * Implementations must never throw for problems caused by student code: a
 * compile error, crash or infinite loop is reported through the returned
 * model.ExecutionResult so the rest of the batch keeps going.
 */
public interface TestExecutor {

    /*
     * username: student the folder belongs to
     * questionDir: arranged question folder, e.g. output/arranged/amy.tan.2025/Q1
     * testerFile: tester source, e.g. data/Tester-Files/Q1aTester.java
     * java.util.concurrent.CancellationException: if the caller interrupts the operation;
     *         this is cancellation of the batch, not a student result
     */
    model.ExecutionResult execute(String username, Path questionDir, Path testerFile);

    /*
     * Observes process evidence before the aggregate result is returned. Implementations that can
     * capture interrupted phases may override this method; existing executors remain functional.
     */
    // Allow executors to report diagnostics without changing their execution contract.
    default model.ExecutionResult execute(String username, Path questionDir, Path testerFile,
            Consumer<ProcessEvidence> observer) {
        Objects.requireNonNull(observer, "observer");
        model.ExecutionResult result = execute(username, questionDir, testerFile);
        for (ProcessEvidence evidence : result.evidence()) {
            observer.accept(evidence);
        }
        return result;
    }

    /** Carries the discovered answer dependencies to executors that need them. */
    default model.ExecutionResult executeTester(String username, Path questionDir, TesterInfo tester,
            Collection<String> questionAnswers,
            Consumer<ProcessEvidence> observer) {
        return execute(username, questionDir, tester.testerFile(), observer);
    }
}

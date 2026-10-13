package execution;

import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Consumer;

import model.ExecutionResult;
import model.ProcessEvidence;

/**
 * Compiles one tester against one student's question folder and runs it.
 * Implementations must never throw for problems caused by student code: a
 * compile error, crash or infinite loop is reported through the returned
 * {@link ExecutionResult} so the rest of the batch keeps going.
 */
public interface TestExecutor {

    /**
     * @param username    student the folder belongs to
     * @param questionDir arranged question folder, e.g. {@code output/arranged/amy.tan.2025/Q1}
     * @param testerFile  tester source, e.g. {@code data/Tester-Files/Q1aTester.java}
     * @throws java.util.concurrent.CancellationException if the caller interrupts the operation;
     *         this is cancellation of the batch, not a student result
     */
    ExecutionResult execute(String username, Path questionDir, Path testerFile);

    /**
     * Observes process evidence before the aggregate result is returned. Implementations that can
     * capture interrupted phases may override this method; existing executors remain functional.
     */
    // AI-assisted with Codex: preserve lambda/test-executor compatibility while exposing diagnostics.
    default ExecutionResult execute(String username, Path questionDir, Path testerFile,
            Consumer<ProcessEvidence> observer) {
        Objects.requireNonNull(observer, "observer");
        ExecutionResult result = execute(username, questionDir, testerFile);
        result.evidence().forEach(observer);
        return result;
    }
}

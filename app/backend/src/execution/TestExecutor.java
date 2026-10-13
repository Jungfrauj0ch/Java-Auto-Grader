package execution;

import java.nio.file.Path;

import model.ExecutionResult;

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
}

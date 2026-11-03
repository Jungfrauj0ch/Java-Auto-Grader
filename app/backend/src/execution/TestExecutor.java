package execution;

import java.util.*;
import java.nio.file.Path;

import model.*;
import marking.TesterInfo;

/*
 * Compiles one tester against one student's question folder and runs it.
 * Implementations must never throw for problems caused by student code: a
 * compile error, crash or infinite loop is reported through the returned
 * ExecutionResult so the rest of the batch keeps going.
 */
public interface TestExecutor {

    /*
     * username: student the folder belongs to
     * questionDir: arranged question folder, e.g. output/arranged/amy.tan.2025/Q1
     * testerFile: tester source, e.g. data/Tester-Files/Q1aTester.java
     * java.util.concurrent.CancellationException: if the caller interrupts the operation;
     *         this is cancellation of the batch, not a student result
     */
    ExecutionResult execute(String username, Path questionDir, Path testerFile);

    /** Carries the discovered answer dependencies to executors that need them. */
    default ExecutionResult executeTester(String username, Path questionDir, TesterInfo tester,
            Collection<String> questionAnswers) {
        return execute(username, questionDir, tester.testerFile());
    }
}

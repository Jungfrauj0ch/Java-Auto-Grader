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

    /**
     * Executes the discovered tester against one student's arranged question folder.
     * The question's answer filenames prevent official reference answers replacing student work.
     *
     * @throws java.util.concurrent.CancellationException when the grading thread is interrupted
     */
    ExecutionResult executeTester(String username, Path questionDir, TesterInfo tester,
            Collection<String> questionAnswers);
}

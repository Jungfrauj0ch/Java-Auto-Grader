package grader;

import grading.GradingRun;
import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Consumer;
import report.diagnostics.RunDiagnostics;

/** Saves completed grading results. */
@FunctionalInterface
public interface RunPersistence {
    /** Returns the completed run directory; throws if publication failed. */
    Path save(GradingRun run, Path arrangementReport) throws IOException;

    /** Stores that support diagnostics can override this method to save them with the run. */
    default Path save(GradingRun run, Path arrangementReport, RunDiagnostics diagnostics) throws IOException {
        return save(run, arrangementReport);
    }

    /** Reports cleanup errors after a successful save through postCommitWarning. */
    default Path save(GradingRun run, Path arrangementReport, RunDiagnostics diagnostics,
            Consumer<IOException> postCommitWarning) throws IOException {
        return save(run, arrangementReport, diagnostics);
    }
}

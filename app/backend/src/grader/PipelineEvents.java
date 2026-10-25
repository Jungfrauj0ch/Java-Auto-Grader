package grader;

import grading.StudentResult;
import java.nio.file.Path;
import report.diagnostics.DiagnosticEntry.Severity;

final class PipelineEvents implements PipelineListener {
    private final PipelineListener target;
    private final RunControl control;
    private final DiagnosticCollector diagnostics;
    private PipelineStage stage = PipelineStage.PREPARING;
    private boolean terminal;
    private int progress;
    private int graded;
    private int callbackFailures;
    private boolean cancellationPollingFailed;

    PipelineEvents(PipelineListener target, RunControl control, DiagnosticCollector diagnostics) {
        this.target = target;
        this.control = control;
        this.diagnostics = diagnostics;
    }

    synchronized PipelineStage currentStage() {
        return stage;
    }

    synchronized int callbackFailures() {
        return callbackFailures;
    }

    @Override
    public synchronized void stage(PipelineStage value) {
        if (terminal) {
            return;
        }
        stage = value;
        progress = 0;
        terminal = value.terminal();
        diagnostics.message(value.name(), "STAGE_" + value.name(), Severity.INFO, value.displayName());
        try {
            target.stage(value);
        } catch (RuntimeException failure) {
            recordCallbackFailure(failure);
        }
    }

    @Override
    public synchronized void progress(int done, int total, String message) {
        if (terminal || done <= progress) {
            return;
        }
        progress = done;
        try {
            target.progress(done, total, message);
        } catch (RuntimeException failure) {
            recordCallbackFailure(failure);
        }
    }

    @Override
    public synchronized void graded(StudentResult result, int done, int total) {
        if (terminal) {
            return;
        }
        int count = ++graded;
        try {
            target.graded(result, count, total);
        } catch (RuntimeException failure) {
            recordCallbackFailure(failure);
        }
    }

    @Override
    public synchronized void log(String message) {
        if (terminal) {
            return;
        }
        diagnostics.message(stage.name(), "RUN_LOG", Severity.INFO, message);
        try {
            target.log(message);
        } catch (RuntimeException failure) {
            recordCallbackFailure(failure);
        }
    }

    @Override
    public synchronized void warn(String message) {
        warn("RUN_WARNING", message);
    }

    @Override
    public synchronized void warn(String code, String message) {
        if (terminal) {
            return;
        }
        diagnostics.message(stage.name(), code, Severity.WARNING, message);
        try {
            target.warn(code, message);
        } catch (RuntimeException failure) {
            recordCallbackFailure(failure);
        }
    }

    @Override
    public synchronized void diagnosticsSaved(Path folder) {
        try {
            target.diagnosticsSaved(folder);
        } catch (RuntimeException failure) {
            recordCallbackFailure(failure);
        }
    }

    private void recordCallbackFailure(RuntimeException failure) {
        callbackFailures++;
        diagnostics.message(stage.name(), "LISTENER_FAILURE", Severity.WARNING,
                "A progress/report callback failed: " + failure);
    }

    // Listener failures must not hide grading errors or disable cancellation.
    @Override
    public synchronized boolean isCancelled() {
        if (control.isCancellationRequested()) {
            return true;
        }
        if (cancellationPollingFailed) {
            return false;
        }
        try {
            return target.isCancelled();
        } catch (RuntimeException failure) {
            cancellationPollingFailed = true;
            callbackFailures++;
            diagnostics.message(stage.name(), "LISTENER_FAILURE", Severity.WARNING,
                    "The cancellation polling callback failed; using the run cancellation token: " + failure);
            return control.isCancellationRequested();
        }
    }
}

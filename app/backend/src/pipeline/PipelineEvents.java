package pipeline;

import grading.StudentResult;

/** AI-assisted with Codex: serialize worker callbacks and close the event stream at its terminal stage. */
final class PipelineEvents implements PipelineListener {
    private final PipelineListener target;
    private final RunControl control;
    private PipelineStage stage = PipelineStage.PREPARING;
    private boolean terminal;
    private int progress;
    private int graded;

    PipelineEvents(PipelineListener target, RunControl control) { this.target = target; this.control = control; }
    synchronized PipelineStage currentStage() { return stage; }
    @Override public synchronized void stage(PipelineStage value) {
        if (terminal) { return; }
        stage = value;
        progress = 0;
        terminal = value.terminal();
        target.stage(value);
    }
    @Override public synchronized void progress(int done, int total, String message) {
        if (!terminal && done > progress) { progress = done; target.progress(done, total, message); }
    }
    @Override public synchronized void graded(StudentResult result, int done, int total) {
        if (!terminal) { target.graded(result, ++graded, total); }
    }
    @Override public synchronized void log(String message) { if (!terminal) { target.log(message); } }
    @Override public synchronized void warn(String message) { if (!terminal) { target.warn(message); } }
    @Override public boolean isCancelled() { return control.isCancellationRequested() || target.isCancelled(); }
}

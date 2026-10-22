package ui.web;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

import grading.MarkMath;
import grading.StudentResult;
import pipeline.PipelineException;
import pipeline.PipelineListener;
import pipeline.PipelineStage;
import pipeline.RunControl;

/**
 * Grading runs started from the browser.
 *
 * <ul>
 *   <li>One job at a time, on a dedicated single-thread executor: never on an HTTP thread, because
 *       cancelling interrupts the thread that runs the pipeline.</li>
 *   <li>Each job has its own {@link RunControl} (they are single-use).</li>
 *   <li>Progress arrives on grader worker threads; the listener only records it in memory (the
 *       last {@value #MAX_EVENTS} events, numbered) and never blocks on I/O.</li>
 *   <li>The last {@value #HISTORY} jobs are kept; when a job ends the run catalogue is refreshed.</li>
 * </ul>
 * Jobs always grade the configured submissions with the configured testers: nothing from a
 * request chooses what is graded or where results go.
 */
final class GradingJobs {

    static final int HISTORY = 10;
    static final int MAX_EVENTS = 500;
    private static final int MAX_TEXT = 1000;

    /** Runs one grading pass and returns the saved run id. */
    @FunctionalInterface
    interface Runner {
        String run(PipelineListener listener, RunControl control) throws IOException;
    }

    enum State {
        QUEUED, RUNNING, SUCCEEDED, FAILED, CANCELLED;

        boolean terminal() {
            return this == SUCCEEDED || this == FAILED || this == CANCELLED;
        }
    }

    /** What a cancel request achieved. */
    enum CancelResult { REQUESTED, SAVING, FINISHED }

    /** One progress event; {@code seq} increases by one per event within a job. */
    record Event(long seq, String type, String text) {
    }

    /** A consistent copy of a job's state. */
    record View(String id, State state, String stage, int done, int total, String message, String startedBy,
            Instant startedAt, Instant finishedAt, String runId, String error) {
    }

    /** A job and its event buffer. Its fields are guarded by the job itself. */
    static final class Job {
        private final String id;
        private final String startedBy;
        private final Instant startedAt;
        private final RunControl control = new RunControl();
        private final Deque<Event> events = new ArrayDeque<>();
        private State state = State.QUEUED;
        private String stage = "Queued";
        private int done;
        private int total;
        private String message = "";
        private Instant finishedAt;
        private String runId;
        private String error;
        private long seq;

        Job(String id, String startedBy, Instant startedAt) {
            this.id = id;
            this.startedBy = startedBy;
            this.startedAt = startedAt;
        }

        String id() {
            return id;
        }

        synchronized View view() {
            return new View(id, state, stage, done, total, message, startedBy, startedAt, finishedAt, runId, error);
        }

        synchronized boolean terminal() {
            return state.terminal();
        }

        /** Events numbered above {@code after}, oldest first. */
        synchronized List<Event> eventsAfter(long after) {
            List<Event> list = new ArrayList<>();
            for (Event event : events) {
                if (event.seq() > after) {
                    list.add(event);
                }
            }
            return list;
        }

        synchronized long lastSeq() {
            return seq;
        }

        synchronized void event(String type, String text) {
            events.addLast(new Event(++seq, type, HttpIO.printable(text, MAX_TEXT)));
            while (events.size() > MAX_EVENTS) {
                events.removeFirst();
            }
        }

        /** Moves a queued job to RUNNING; false when it was cancelled before it started. */
        synchronized boolean begin() {
            if (control.isCancellationRequested()) {
                return false;
            }
            state = State.RUNNING;
            stage = "Starting";
            return true;
        }

        synchronized void finish(State outcome, String savedRunId, String failure, Instant at) {
            state = outcome;
            runId = savedRunId;
            error = failure;
            finishedAt = at;
            stage = switch (outcome) {
                case SUCCEEDED -> PipelineStage.COMPLETED.displayName();
                case CANCELLED -> PipelineStage.CANCELLED.displayName();
                default -> PipelineStage.FAILED.displayName();
            };
        }

        /** Records progress; called from grader threads (already serialised by the pipeline). */
        PipelineListener listener() {
            return new PipelineListener() {
                @Override
                public void stage(PipelineStage value) {
                    synchronized (Job.this) {
                        stage = value.displayName();
                        done = 0;
                        total = 0;
                        message = "";
                    }
                    event("stage", value.displayName());
                }

                @Override
                public void progress(int doneSteps, int totalSteps, String text) {
                    synchronized (Job.this) {
                        done = doneSteps;
                        total = totalSteps;
                        message = HttpIO.printable(text, MAX_TEXT);
                    }
                    event("progress", doneSteps + "/" + totalSteps + " " + text);
                }

                @Override
                public void log(String text) {
                    event("log", text);
                }

                @Override
                public void warn(String text) {
                    event("warn", text);
                }

                @Override
                public void warn(String code, String text) {
                    event("warn", code + ": " + text);
                }

                @Override
                public void graded(StudentResult result, int doneStudents, int totalStudents) {
                    synchronized (Job.this) {
                        done = doneStudents;
                        total = totalStudents;
                        message = HttpIO.printable(result.username(), MAX_TEXT);
                    }
                    event("graded", result.username() + " " + MarkMath.format(result.total()) + "/"
                            + MarkMath.format(result.maxTotal()));
                }

                @Override
                public void diagnosticsSaved(Path folder) {
                    Path name = folder.getFileName();
                    event("log", "Diagnostics saved (" + (name == null ? "results folder" : name.toString()) + ")");
                }

                @Override
                public boolean isCancelled() {
                    return control.isCancellationRequested();
                }
            };
        }
    }

    private final Runner runner;
    private final RunCatalog catalog;
    private final Clock clock;
    private final Consumer<View> onFinish;
    private final ExecutorService executor;

    // guarded by this
    private final Deque<Job> history = new ArrayDeque<>();
    private Job current;
    private int counter;

    /**
     * @param onFinish told about every job that ends (for the audit log); must not block
     */
    GradingJobs(Runner runner, RunCatalog catalog, Clock clock, Consumer<View> onFinish) {
        this.runner = runner;
        this.catalog = catalog;
        this.clock = clock;
        this.onFinish = onFinish;
        this.executor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "web-grading");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** Queues a job; a 409 when one is already queued or running. */
    synchronized Job submit(String username) {
        if (current != null && !current.terminal()) {
            throw ApiException.conflict("A grading job is already running. Wait for it to finish or cancel it.");
        }
        Job job = new Job("job-" + (++counter), username, clock.instant());
        try {
            executor.execute(() -> run(job));
        } catch (RejectedExecutionException e) {
            throw ApiException.conflict("The server is shutting down; grading cannot start.");
        }
        current = job;
        history.addFirst(job);
        while (history.size() > HISTORY) {
            history.removeLast();
        }
        return job;
    }

    synchronized Optional<Job> find(String id) {
        return history.stream().filter(j -> j.id().equals(id)).findFirst();
    }

    /** The job that is queued or running, if any. */
    synchronized Optional<Job> active() {
        return current == null || current.terminal() ? Optional.empty() : Optional.of(current);
    }

    /** Recent jobs, newest first. */
    synchronized List<Job> recent() {
        return List.copyOf(history);
    }

    CancelResult cancel(Job job) {
        if (job.terminal()) {
            return CancelResult.FINISHED;
        }
        if (job.control.requestCancellation()) {
            job.event("log", "Cancellation requested");
            return CancelResult.REQUESTED;
        }
        return job.control.isSaving() ? CancelResult.SAVING : CancelResult.FINISHED;
    }

    /** Asks a running job to stop and refuses new ones. */
    void shutdown() {
        Optional<Job> running = active();
        running.ifPresent(job -> job.control.requestCancellation());
        executor.shutdownNow();
    }

    private void run(Job job) {
        State outcome = State.FAILED;
        String runId = null;
        String failure = null;
        try {
            if (!job.begin()) {
                outcome = State.CANCELLED;
                job.event("stage", PipelineStage.CANCELLED.displayName());
                return;
            }
            runId = runner.run(job.listener(), job.control);
            outcome = State.SUCCEEDED;
        } catch (CancellationException e) {
            outcome = State.CANCELLED;
        } catch (PipelineException e) {
            // the message already names the stage, e.g. "Running testers failed: ..."
            failure = HttpIO.printable(e.getMessage(), MAX_TEXT);
        } catch (IOException e) {
            failure = HttpIO.printable(e.getMessage(), MAX_TEXT);
        } catch (RuntimeException e) {
            failure = "Grading stopped unexpectedly; see the server console for details.";
            System.err.println("Grading job " + job.id() + " failed:");
            e.printStackTrace();
        } catch (Error e) {
            failure = "Grading stopped unexpectedly; see the server console for details.";
            throw e;
        } finally {
            // A cancellation interrupts this thread; clear it so the executor thread can be reused.
            Thread.interrupted();
            job.finish(outcome, runId, failure, clock.instant());
            if (failure != null) {
                job.event("warn", failure);
            }
            catalog.invalidate();
            try {
                onFinish.accept(job.view());
            } catch (RuntimeException e) {
                System.err.println("Could not record the end of grading job " + job.id() + ": " + e);
            }
        }
    }
}

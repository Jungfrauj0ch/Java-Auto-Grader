package model;

/*
 * How a single tester run ended. Produced by the execution stage and consumed
 * by the grading engine, which decides what each status is worth.
 */
public enum ExecutionStatus {
    COMPLETED,
    COMPILE_ERROR,
    TIMEOUT,
    RUNTIME_ERROR,
    MISSING_SOURCE,
    NOT_RUN
}

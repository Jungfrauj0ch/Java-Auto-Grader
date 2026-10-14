package model;

/**
 * How a single tester run ended. Produced by the execution stage and consumed
 * by the grading engine, which decides what each status is worth.
 */
public enum ExecutionStatus {
    COMPLETED("Tester ran to completion"),
    COMPILE_ERROR("Student code did not compile against the tester"),
    TIMEOUT("Tester was stopped after exceeding the time limit"),
    RUNTIME_ERROR("Tester crashed or exited abnormally"),
    MISSING_SOURCE("Question folder or required source file is missing"),
    NOT_RUN("Tester was not run");

    private final String description;

    ExecutionStatus(String description) {
        this.description = description;
    }

    public String description() {
        return description;
    }
}

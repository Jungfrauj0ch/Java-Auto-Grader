/**
 * Execution + timeout stage (module 4).
 *
 * <p>{@link execution.TestExecutor} is the contract the rest of the pipeline relies on.
 * {@link execution.ProcessTestExecutor} compiles and runs testers in a temporary working directory,
 * using a separate JVM with a timeout and an output limit.
 */
package execution;

/*
 * Execution + timeout stage (module 4).
 *
 * execution.TestExecutor is the contract the rest of the pipeline relies on.
 * execution.ProcessTestExecutor compiles and runs testers in a temporary working directory,
 * using a separate JVM with a timeout and an output limit.
 */
package execution;

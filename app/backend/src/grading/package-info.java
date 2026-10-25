/*
 * Marking rules and results (module 5): turns tester output into marks.
 * The grader package coordinates when these calculations run.
 *
 *
 *   - grading.TesterInfoReader reads each tester to learn its test count and maximum marks.
 *   - grading.MarkingScheme groups testers into questions and holds weights, penalties and
 *       the partial-credit policy from the config.
 *   - grading.TesterOutputParser reads a tester's output into test cases and its reported score.
 *   - grading.GradingEngine applies the marking rules and produces a grading.StudentResult.
 *   - grading.ResultStore saves and reloads whole runs as CSV.
 *
 *
 * Input is model.ExecutionResult from the execution stage; output feeds analytics, reports,
 * and the Javelit web frontend.
 */
package grading;

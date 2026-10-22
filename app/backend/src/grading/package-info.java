/**
 * Grading engine (module 5): turns tester runs into marks.
 *
 * <ul>
 *   <li>{@link grading.TesterInfoReader} reads each tester to learn its test count and maximum marks.</li>
 *   <li>{@link grading.MarkingScheme} groups testers into questions and holds weights, penalties and
 *       the partial-credit policy from the config.</li>
 *   <li>{@link grading.TesterOutputParser} reads a tester's output into test cases and its reported score.</li>
 *   <li>{@link grading.GradingEngine} applies the marking rules and produces a {@link grading.StudentResult}.</li>
 *   <li>{@link grading.ResultStore} saves and reloads whole runs as CSV.</li>
 * </ul>
 *
 * Input is {@link model.ExecutionResult} from the execution stage; output feeds analytics, reports,
 * the command-line interface and the Javelit web frontend.
 */
package grading;

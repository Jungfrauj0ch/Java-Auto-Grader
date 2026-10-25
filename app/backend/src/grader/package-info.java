/**
 * Coordinates a grading run from uploaded files to saved results.
 *
 * {@link grader.PreparedInputs} validates and prepares the input files.
 * {@link grader.GradingPipeline} runs the execution, marking, and saving steps.
 * {@link grader.UploadedGradingJob} connects Javelit uploads to that workflow.
 * Mark calculations belong to the grading package.
 */
package grader;

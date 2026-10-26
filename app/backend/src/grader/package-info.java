/*
 * Coordinates a grading run from uploaded files to saved results.
 *
 * grader.PreparedInputs validates and prepares the input files.
 * grader.GradingPipeline runs the execution, marking, and saving steps.
 * grader.UploadedGradingJob connects Javelit uploads to that workflow.
 * Mark calculations belong to the grading package.
 */
package grader;

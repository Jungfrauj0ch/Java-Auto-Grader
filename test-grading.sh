#!/bin/sh
# Compiles sources plus app/backend/test and runs grading, controller and export checks.
cd "$(dirname "$0")" || exit 1

OUT=output/test-classes
rm -rf "$OUT" && mkdir -p "$OUT"
find app/backend/src app/backend/test -name "*.java" | sed 's/.*/"&"/' > test-sources.txt
javac --release 17 -encoding UTF-8 -d "$OUT" @test-sources.txt || { rm -f test-sources.txt; echo "Test compilation failed."; exit 1; }
rm -f test-sources.txt
# AI-assisted with Codex: each test has its own JVM; stop on the first failure.
for test in ui.javelit.BackendRunnerTest ui.javelit.ReportDownloadsTest ui.javelit.AiReportViewTest ui.javelit.SubmissionUploadsTest marking.GradingSelfTest plagiarism.PlagiarismSelfTest validation.ArrangementSelfTest marking.ResultStoreIntegrityTest marking.ResultStorePublicationTest \
    marking.ResultStoreDiagnosticsTest execution.ExecutionConfigTest execution.ProcessExecutionTest \
    execution.ExecutionEvidenceTest grader.PipelineBoundaryTest \
    grader.PipelinePreflightTest grader.PipelineWorkspaceTest grader.PipelineLifecycleTest \
    grader.PipelineCancellationTest grader.PipelineWorkflowTest grader.PipelineDiagnosticsCaptureTest \
    grader.AttemptReportsTest grader.PipelineAttemptDiagnosticsTest csv.CsvCodecTest \
    report.diagnostics.DiagnosticsModelTest report.diagnostics.DiagnosticsIOTest \
    report.scoresheet.ScoresheetTemplateTest report.scoresheet.ScoresheetReconciliationTest \
    report.scoresheet.ScoresheetWriterTest report.scoresheet.ScoresheetWorkflowTest ui.cli.ScoresheetCliTest \
    ui.cli.LaunchArgumentsTest ui.cli.LaunchOptionsTest ui.cli.DiagnosticsCliTest \
    ai.AiSettingsTest ai.AiFactsTest ai.AiReviewTest ai.GroqProviderTest ui.cli.AiReviewCliTest \
    auth.AuthServiceTest rbac.SectionDirectoryTest rbac.UserDirectoryTest rbac.AccessPolicyTest \
    ui.web.JsonTest ui.web.WebServerTest ui.cli.ServeCliTest
do
    java -cp "$OUT" "$test" || exit "$?"
done

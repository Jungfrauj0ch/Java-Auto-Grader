#!/bin/sh
# Compiles sources plus app/backend/test and runs grading, controller and export checks.
cd "$(dirname "$0")" || exit 1

OUT=output/test-classes
rm -rf "$OUT" && mkdir -p "$OUT"
find app/backend/src app/backend/test -name "*.java" | sed 's/.*/"&"/' > test-sources.txt
javac --release 17 -encoding UTF-8 -d "$OUT" @test-sources.txt || { rm -f test-sources.txt; echo "Test compilation failed."; exit 1; }
rm -f test-sources.txt
# AI-assisted with Codex: each test has its own JVM; stop on the first failure.
for test in grading.GradingSelfTest validation.ArrangementSelfTest grading.ResultStoreIntegrityTest grading.ResultStorePublicationTest \
    grading.ResultStoreDiagnosticsTest execution.ExecutionConfigTest execution.ProcessExecutionTest \
    execution.ExecutionEvidenceTest pipeline.PipelineBoundaryTest \
    pipeline.PipelinePreflightTest pipeline.PipelineWorkspaceTest pipeline.PipelineLifecycleTest \
    pipeline.PipelineCancellationTest pipeline.PipelineWorkflowTest pipeline.PipelineDiagnosticsCaptureTest \
    pipeline.AttemptReportsTest pipeline.PipelineAttemptDiagnosticsTest csv.CsvCodecTest \
    report.diagnostics.DiagnosticsModelTest report.diagnostics.DiagnosticsIOTest \
    report.scoresheet.ScoresheetTemplateTest report.scoresheet.ScoresheetReconciliationTest \
    report.scoresheet.ScoresheetWriterTest report.scoresheet.ScoresheetWorkflowTest ui.cli.ScoresheetCliTest \
    ui.cli.LaunchArgumentsTest ui.cli.LaunchOptionsTest ui.cli.DiagnosticsCliTest ui.gui.DiagnosticsViewModelTest \
    ai.AiReviewTest ai.OpenAiProviderTest ui.cli.AiReviewCliTest \
    auth.AuthServiceTest rbac.SectionDirectoryTest rbac.UserDirectoryTest rbac.AccessPolicyTest \
    ui.web.JsonTest ui.web.WebServerTest ui.cli.ServeCliTest ui.gui.GuiAccessTest
do
    java -cp "$OUT" "$test" || exit "$?"
done

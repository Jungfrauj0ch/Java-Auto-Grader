@echo off
rem Compiles the sources plus app\backend\test and runs grading, controller and export checks.
setlocal EnableDelayedExpansion
cd /d "%~dp0"

set "OUT=output\test-classes"
if exist "%OUT%" rmdir /s /q "%OUT%"
mkdir "%OUT%"
if exist test-sources.txt del test-sources.txt

for /r "app\backend\src" %%f in (*.java) do (
    set "source=%%f"
    set "source=!source:\=/!"
    echo "!source!">>test-sources.txt
)
for /r "app\backend\test" %%f in (*.java) do (
    set "source=%%f"
    set "source=!source:\=/!"
    echo "!source!">>test-sources.txt
)

javac --release 17 -encoding UTF-8 -d "%OUT%" @test-sources.txt
set "status=%errorlevel%"
del test-sources.txt
if not "%status%"=="0" (
    echo Test compilation failed.
    exit /b %status%
)

rem AI-assisted with Codex: every test entry point runs in its own JVM and propagates failures.
for %%t in (ui.javelit.BackendRunnerTest ui.javelit.ReportDownloadsTest ui.javelit.AiReportViewTest ui.javelit.SubmissionUploadsTest marking.GradingSelfTest plagiarism.PlagiarismSelfTest validation.ArrangementSelfTest marking.ResultStoreIntegrityTest marking.ResultStorePublicationTest marking.ResultStoreDiagnosticsTest execution.ExecutionConfigTest execution.ProcessExecutionTest execution.ExecutionEvidenceTest grader.PipelineBoundaryTest grader.PipelinePreflightTest grader.PipelineWorkspaceTest grader.PipelineLifecycleTest grader.PipelineCancellationTest grader.PipelineWorkflowTest grader.PipelineDiagnosticsCaptureTest grader.AttemptReportsTest grader.PipelineAttemptDiagnosticsTest csv.CsvCodecTest report.diagnostics.DiagnosticsModelTest report.diagnostics.DiagnosticsIOTest report.scoresheet.ScoresheetTemplateTest report.scoresheet.ScoresheetReconciliationTest report.scoresheet.ScoresheetWriterTest report.scoresheet.ScoresheetWorkflowTest ui.cli.ScoresheetCliTest ui.cli.LaunchArgumentsTest ui.cli.LaunchOptionsTest ui.cli.DiagnosticsCliTest ai.AiSettingsTest ai.AiFactsTest ai.AiReviewTest ai.GroqProviderTest ui.cli.AiReviewCliTest auth.AuthServiceTest rbac.SectionDirectoryTest rbac.UserDirectoryTest rbac.AccessPolicyTest ui.web.JsonTest ui.web.WebServerTest ui.cli.ServeCliTest) do (
    java -cp "%OUT%" %%t
    if errorlevel 1 exit /b 1
)
exit /b 0

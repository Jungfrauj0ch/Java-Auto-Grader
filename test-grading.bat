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
for %%t in (grading.GradingSelfTest grading.ResultStoreIntegrityTest grading.ResultStorePublicationTest execution.ExecutionConfigTest execution.ProcessExecutionTest pipeline.PipelineBoundaryTest pipeline.PipelinePreflightTest pipeline.PipelineWorkspaceTest pipeline.PipelineLifecycleTest pipeline.PipelineCancellationTest pipeline.PipelineWorkflowTest csv.CsvCodecTest report.scoresheet.ScoresheetTemplateTest report.scoresheet.ScoresheetReconciliationTest report.scoresheet.ScoresheetWriterTest report.scoresheet.ScoresheetWorkflowTest ui.cli.ScoresheetCliTest ui.cli.LaunchArgumentsTest ui.cli.LaunchOptionsTest) do (
    java -cp "%OUT%" %%t
    if errorlevel 1 exit /b 1
)
exit /b 0

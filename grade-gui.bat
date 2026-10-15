@echo off
rem Opens the grading engine's graphical interface.
setlocal
cd /d "%~dp0"

call "%~dp0compile.bat" >nul
if errorlevel 1 (
    echo Compilation failed. Run compile.bat to see the errors.
    exit /b 1
)

rem AI-assisted with Codex: keep the process attached so launch failures have a visible exit status.
java -cp "app\backend\classes" ui.cli.GuiLauncher %*
exit /b %errorlevel%

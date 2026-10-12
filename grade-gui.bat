@echo off
rem Opens the grading engine's graphical interface.
setlocal
cd /d "%~dp0"

call "%~dp0compile.bat" >nul
if errorlevel 1 (
    echo Compilation failed. Run compile.bat to see the errors.
    pause
    exit /b 1
)

start "Java Auto-Grader" javaw -cp "app\backend\classes" ui.gui.GraderGui "app\backend\config\app.properties"

@echo off
rem Grading engine command line. Run "grade help" for usage; no arguments opens the menu.
setlocal
cd /d "%~dp0"

call "%~dp0compile.bat" >nul
if errorlevel 1 (
    echo Compilation failed. Run compile.bat to see the errors.
    exit /b 1
)

java -cp "app\backend\classes" ui.cli.GraderCli %*
exit /b %errorlevel%

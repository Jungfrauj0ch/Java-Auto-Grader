@echo off
rem Grading engine command line. Run "grade help" for usage; no arguments opens the menu.
setlocal
cd /d "%~dp0"

call "%~dp0compile.bat" >nul
if errorlevel 1 (
    echo Compilation failed. Run compile.bat to see the errors.
    exit /b 1
)

set "APP_CLASSES=app\backend\classes"
if exist "src\frontend\App.java" set "APP_CLASSES=classes"
java -cp "%APP_CLASSES%" ui.cli.GraderCli %*
exit /b %errorlevel%

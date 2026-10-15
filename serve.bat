@echo off
rem Starts the local web dashboard. Accepts --port N, --host ADDRESS and --config FILE; "serve --help" lists all options.
setlocal
cd /d "%~dp0"

call "%~dp0compile.bat" >nul
if errorlevel 1 (
    echo Compilation failed. Run compile.bat to see the errors.
    exit /b 1
)

echo Starting the web dashboard; its address is printed below once it is ready.
java -cp "app\backend\classes" ui.cli.ServeLauncher %*
exit /b %errorlevel%

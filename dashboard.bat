
@echo off
setlocal
cd /d "%~dp0"

if not exist "javelit.jar" (
    echo Could not find javelit.jar in the project folder.
    echo Download Javelit or add it to this folder, then try again.
    pause
    exit /b 1
)

call compile.bat
if errorlevel 1 exit /b %errorlevel%

echo Starting JavaGrade dashboard...
java -jar "javelit.jar" run "app/frontend/App.java"
set "status=%errorlevel%"

pause
exit /b %status%

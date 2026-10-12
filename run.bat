@echo off
setlocal
cd /d "%~dp0"

call compile.bat
if errorlevel 1 exit /b %errorlevel%

set "config=%~1"
if "%config%"=="" set "config=app\backend\config\app.properties"

java -cp "app\backend\classes" Main "%config%"
exit /b %errorlevel%
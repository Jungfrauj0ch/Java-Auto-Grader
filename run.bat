@echo off
setlocal
cd /d "%~dp0"

call compile.bat
if errorlevel 1 exit /b %errorlevel%

java -cp "app\backend\classes" autograder.Main "app\backend\config\app.properties"
exit /b %errorlevel%
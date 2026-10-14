@echo off
setlocal
cd /d "%~dp0"

call "%~dp0compile.bat"
if errorlevel 1 exit /b %errorlevel%

rem AI-assisted with Codex: Main supports batch defaults, a legacy config path, and modern CLI options.
java -cp "app\backend\classes" Main %*
exit /b %errorlevel%

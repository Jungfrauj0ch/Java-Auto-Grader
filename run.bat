@echo off
cd /d "%~dp0"
java -cp "classes;lib/*" grader.App %*
exit /b %errorlevel%
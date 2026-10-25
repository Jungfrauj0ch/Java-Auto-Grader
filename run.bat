@echo off
setlocal
cd /d "%~dp0"

call "%~dp0compile.bat"
if errorlevel 1 exit /b %errorlevel%

rem Start the Javelit web interface.
java -jar "javelit.jar" run "app/frontend/App.java" %*
exit /b %errorlevel%

@echo off
rem Compatibility alias: use the same Javelit application and options as run.bat.
call "%~dp0run.bat" %*
exit /b %errorlevel%

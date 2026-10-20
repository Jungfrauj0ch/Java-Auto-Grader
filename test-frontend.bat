@echo off
setlocal
cd /d "%~dp0"
if not exist javelit.jar (
    echo javelit.jar is required. See README.md for installation.
    exit /b 1
)
if not exist output\frontend-test-classes mkdir output\frontend-test-classes
javac -encoding UTF-8 -cp javelit.jar -d output\frontend-test-classes app\frontend\App.java app\frontend\test\FrontendStateTest.java
if errorlevel 1 exit /b 1
java -cp "javelit.jar;output\frontend-test-classes" FrontendStateTest
exit /b %errorlevel%

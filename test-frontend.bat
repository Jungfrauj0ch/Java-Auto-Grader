@echo off
setlocal
cd /d "%~dp0"
if not exist javelit.jar (
    echo javelit.jar is required. See README.md for installation.
    exit /b 1
)
call compile.bat
if errorlevel 1 exit /b 1
if not exist output\frontend-test-classes mkdir output\frontend-test-classes
javac -encoding UTF-8 -cp "javelit.jar;app\backend\classes" -d output\frontend-test-classes app\frontend\App.java app\frontend\test\FrontendStateTest.java app\frontend\test\FrontendScoresheetTest.java app\frontend\test\PerformanceDashboardTest.java
if errorlevel 1 exit /b 1
java -cp "javelit.jar;app\backend\classes;output\frontend-test-classes" FrontendStateTest
if errorlevel 1 exit /b 1
java -cp "javelit.jar;app\backend\classes;output\frontend-test-classes" FrontendScoresheetTest
if errorlevel 1 exit /b 1
java -cp "javelit.jar;app\backend\classes;output\frontend-test-classes" PerformanceDashboardTest
exit /b %errorlevel%

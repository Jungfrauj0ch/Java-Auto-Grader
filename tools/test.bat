@echo off
rem Runs every automated test: each backend suite in app\backend\test, then the frontend checks.
rem Developer tool only; using the program needs just compile.bat and run.bat.
setlocal EnableDelayedExpansion
cd /d "%~dp0.."

set "OUT=output\test-classes"
if exist "%OUT%" rmdir /s /q "%OUT%"
mkdir "%OUT%"
if exist test-sources.txt del test-sources.txt
for /r "app\backend\src" %%f in (*.java) do (
    set "source=%%f"
    echo "!source:\=/!">>test-sources.txt
)
for /r "app\backend\test" %%f in (*.java) do (
    set "source=%%f"
    echo "!source:\=/!">>test-sources.txt
)
javac --release 17 -encoding UTF-8 -d "%OUT%" @test-sources.txt
set "status=%errorlevel%"
del test-sources.txt
if not "%status%"=="0" (
    echo Test compilation failed.
    exit /b %status%
)

rem Every *Test class is an entry point; each runs in its own JVM and the first failure stops the run.
set "TEST_ROOT=%CD%\app\backend\test\"
for /r "app\backend\test" %%f in (*Test.java) do (
    set "test=%%~dpnf"
    set "test=!test:%TEST_ROOT%=!"
    java -cp "%OUT%" !test:\=.!
    if errorlevel 1 exit /b 1
)

call "%~dp0..\compile.bat" >nul
if errorlevel 1 (
    echo Compilation failed. Run compile.bat to see the errors.
    exit /b 1
)
set "FRONTEND_OUT=output\frontend-test-classes"
set "FRONTEND_CP=lib\javelit.jar;app\backend\classes"
if not exist "%FRONTEND_OUT%" mkdir "%FRONTEND_OUT%"
javac -encoding UTF-8 -cp "%FRONTEND_CP%" -d "%FRONTEND_OUT%" app\frontend\App.java app\frontend\test\*.java
if errorlevel 1 exit /b 1
for %%f in (app\frontend\test\*Test.java) do (
    java -cp "%FRONTEND_CP%;%FRONTEND_OUT%" %%~nf
    if errorlevel 1 exit /b 1
)
echo All tests passed.
exit /b 0

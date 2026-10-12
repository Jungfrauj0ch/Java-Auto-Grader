@echo off
rem Compiles the sources plus app\backend\test and runs the grading engine self-test.
setlocal EnableDelayedExpansion
cd /d "%~dp0"

set "OUT=output\test-classes"
if exist "%OUT%" rmdir /s /q "%OUT%"
mkdir "%OUT%"
if exist test-sources.txt del test-sources.txt

for /r "app\backend\src" %%f in (*.java) do (
    set "source=%%f"
    set "source=!source:\=/!"
    echo "!source!">>test-sources.txt
)
for /r "app\backend\test" %%f in (*.java) do (
    set "source=%%f"
    set "source=!source:\=/!"
    echo "!source!">>test-sources.txt
)

javac --release 17 -encoding UTF-8 -d "%OUT%" @test-sources.txt
set "status=%errorlevel%"
del test-sources.txt
if not "%status%"=="0" (
    echo Test compilation failed.
    exit /b %status%
)

java -cp "%OUT%" grading.GradingSelfTest
exit /b %errorlevel%

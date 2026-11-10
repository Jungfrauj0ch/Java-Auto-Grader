@echo off
rem Runs the automated tests in app\backend\test.
rem   tools\test.bat          unit tests, then end-to-end tests
rem   tools\test.bat unit     unit tests only
rem   tools\test.bat e2e      end-to-end tests only
setlocal enabledelayedexpansion
cd /d "%~dp0.."

set MODE=%1
if "%MODE%"=="" set MODE=all
set OUT=output\test-classes
if exist "%OUT%" rmdir /s /q "%OUT%"
mkdir "%OUT%"

if exist test-sources.txt del test-sources.txt
for /r app\backend\src %%f in (*.java) do echo "%%f">> test-sources.txt
for /r app\backend\test %%f in (*.java) do echo "%%f">> test-sources.txt
javac --release 17 -encoding UTF-8 -d "%OUT%" @test-sources.txt
if errorlevel 1 (
    del test-sources.txt
    echo Test compilation failed.
    exit /b 1
)
del test-sources.txt

set FAILED=0
set TESTROOT=%CD%\app\backend\test\
for /r app\backend\test %%f in (*Test.java) do (
    set "REL=%%f"
    set "REL=!REL:%TESTROOT%=!"
    set "CLS=!REL:.java=!"
    set "CLS=!CLS:\=.!"
    set "KIND=unit"
    if "!CLS:~0,4!"=="e2e." set "KIND=e2e"
    set RUN=0
    if "%MODE%"=="all" set RUN=1
    if "%MODE%"=="!KIND!" set RUN=1
    if !RUN!==1 (
        java -cp "%OUT%" !CLS!
        if errorlevel 1 set FAILED=1
    )
)

if %FAILED%==1 (
    echo Some tests failed.
    exit /b 1
)
echo All tests passed.

@echo off
rem Compiles the backend into app\backend\classes; run.bat calls this before starting the app.
rem In the submission ZIP (src\frontend\App.java present) it compiles src into classes instead.
setlocal EnableDelayedExpansion
cd /d "%~dp0"

set "SRC_DIR=app\backend\src"
set "CLASSES_DIR=app\backend\classes"
set "RELEASE=17"
if exist "src\frontend\App.java" (
    set "SRC_DIR=src"
    set "CLASSES_DIR=classes"
    set "RELEASE=21"
)
rem Start from an empty folder so classes of deleted or renamed sources never linger.
if exist "%CLASSES_DIR%" rmdir /s /q "%CLASSES_DIR%"
mkdir "%CLASSES_DIR%"
if exist sources.txt del sources.txt

for /r "%SRC_DIR%" %%f in (*.java) do (
    set "source=%%f"
    set "source=!source:\=/!"
    echo "!source!">>sources.txt
)
javac --release %RELEASE% -encoding UTF-8 -cp "lib\javelit.jar" -d "%CLASSES_DIR%" @sources.txt
set "status=%errorlevel%"

del sources.txt
if "%status%"=="0" (echo Compilation successful.) else (echo Compilation failed.)
exit /b %status%

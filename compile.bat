@echo off
setlocal EnableDelayedExpansion
cd /d "%~dp0"

rem The release ZIP uses src/classes/lib; the working repository keeps its team layout.
set "SRC_DIR=app\backend\src"
set "CLASSES_DIR=app\backend\classes"
set "RELEASE=17"
set "LIBRARY_CP=."
if exist "src\frontend\App.java" (
    set "SRC_DIR=src"
    set "CLASSES_DIR=classes"
    set "RELEASE=21"
    set "LIBRARY_CP=lib\javelit.jar"
)
if not exist "%CLASSES_DIR%" mkdir "%CLASSES_DIR%"
if exist sources.txt del sources.txt

for /r "%SRC_DIR%" %%f in (*.java) do (
    set "source=%%f"
    set "source=!source:\=/!"
    echo "!source!">>sources.txt
)
javac --release %RELEASE% -encoding UTF-8 -cp "%LIBRARY_CP%" -d "%CLASSES_DIR%" @sources.txt
set "status=%errorlevel%"

del sources.txt
if "%status%"=="0" (echo Compilation successful.) else (echo Compilation failed.)
exit /b %status%

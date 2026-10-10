@echo off
setlocal EnableDelayedExpansion
cd /d "%~dp0"

if not exist "app\backend\classes" mkdir "app\backend\classes"
if exist sources.txt del sources.txt

for /r "app\backend\src" %%f in (*.java) do (
    set "source=%%f"
    set "source=!source:\=/!"
    echo "!source!">>sources.txt
)
for /r "app\backend\config" %%f in (*.java) do (
    set "source=%%f"
    set "source=!source:\=/!"
    echo "!source!">>sources.txt
)

javac --release 17 -encoding UTF-8 -d "app\backend\classes" @sources.txt
set "status=%errorlevel%"

del sources.txt
if "%status%"=="0" (echo Compilation successful.) else (echo Compilation failed.)
exit /b %status%

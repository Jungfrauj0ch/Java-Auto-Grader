@echo off
setlocal enabledelayedexpansion
cd /d "%~dp0"
if not exist classes mkdir classes
if exist sources.txt del sources.txt

for /r src %%f in (*.java) do (
    set "p=%%f"
    echo "!p:\=/!">> sources.txt
)

javac --release 17 -encoding UTF-8 -d classes -cp "lib/*" @sources.txt
set status=%errorlevel%

del sources.txt
if %status% equ 0 (echo Compilation successful.) else (echo Compilation failed.)
exit /b %status%
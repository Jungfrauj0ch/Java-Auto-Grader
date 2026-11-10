@echo off
rem Compiles the backend, then opens the Javelit app in the browser (http://localhost:8080).
setlocal
cd /d "%~dp0"

rem Both Java and javac must be from a JDK 21 or newer for Javelit.
where java >nul 2>&1
if errorlevel 1 goto unsupportedJava
where javac >nul 2>&1
if errorlevel 1 goto unsupportedJava
set "JAVA_VERSION="
set "JAVAC_VERSION="
for /f "tokens=3" %%v in ('java -version 2^>^&1 ^| findstr /i "version"') do set "JAVA_VERSION=%%~v"
for /f "tokens=2" %%v in ('javac -version 2^>^&1') do set "JAVAC_VERSION=%%v"
if not defined JAVA_VERSION goto unsupportedJava
if not defined JAVAC_VERSION goto unsupportedJava
for /f "tokens=1 delims=.-" %%v in ("%JAVA_VERSION%") do set "JAVA_MAJOR=%%v"
for /f "tokens=1 delims=.-" %%v in ("%JAVAC_VERSION%") do set "JAVAC_MAJOR=%%v"
if %JAVA_MAJOR% LSS 21 goto unsupportedJava
if %JAVAC_MAJOR% LSS 21 goto unsupportedJava

set "APP_SOURCE=app/frontend/App.java"
set "APP_CLASSES=app/backend/classes"
set "JAVELIT_JAR=lib/javelit.jar"
if exist "src\frontend\App.java" (
    set "APP_SOURCE=src/frontend/App.java"
    set "APP_CLASSES=classes"
)
if not exist "%JAVELIT_JAR%" (
    echo Javelit is missing: %JAVELIT_JAR%. Restore the bundled library before launching.
    exit /b 1
)

call "%~dp0compile.bat"
if errorlevel 1 exit /b %errorlevel%

rem Javelit fails with "wrong name: App" unless it starts from the folder's exact spelling on disk
rem (a terminal may report c:\ for C:\), so switch to that spelling first.
for /f "delims=" %%P in ('java -cp "%APP_CLASSES%" filesystem.FileTree 2^>nul') do cd /d "%%P"

rem Page-wide CSS (wider column, tighter spacing) kept next to App.java.
set "HEADERS_OPTION="
for %%d in ("%APP_SOURCE%") do if exist "%%~dpdcompact-head.html" set "HEADERS_OPTION=--headers-file="%%~dpdcompact-head.html""

rem Start the Javelit web interface.
java -Dautograder.classes="%APP_CLASSES%" -jar "%JAVELIT_JAR%" run -cp="%APP_CLASSES%" %HEADERS_OPTION% "%APP_SOURCE%" %*
exit /b %errorlevel%

:unsupportedJava
echo Javelit requires JDK 21 or newer. Put that JDK's java and javac on PATH, then run again.
exit /b 1

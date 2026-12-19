@echo off
rem GitLink GUI launcher for Windows.
rem Finds a Java 17+ runtime (PATH, JAVA_HOME or the runtimes downloaded by the official / PCL / HMCL
rem Minecraft launchers) and starts GitLink.jar. This file is plain ASCII on purpose: cmd.exe
rem mis-decodes UTF-8 text inside batch files on some systems, which breaks the script.
setlocal EnableExtensions
cd /d "%~dp0"

rem Re-run in a minimized console so no black window stays on screen while the GUI is open.
if defined GITLINK_MINIMIZED goto configured
set "GITLINK_MINIMIZED=1"
start "GitLink" /min "%ComSpec%" /c ""%~f0" %*"
exit /b 0

:configured
title GitLink
set "JAR=GitLink.jar"
if exist "%JAR%" goto bundled
echo [GitLink] %JAR% was not found next to this script. Unzip the whole package and try again.
pause
exit /b 1

:bundled
rem 1) the Java runtime shipped inside the package (runtime\), when present - nothing else is needed
if exist "%~dp0runtime\bin\java.exe" set "JAVA_EXE=%~dp0runtime\bin\javaw.exe"
if defined JAVA_EXE if not exist "%JAVA_EXE%" set "JAVA_EXE=%~dp0runtime\bin\java.exe"
if defined JAVA_EXE goto launch

:findjava
set "JAVA_EXE="
set "PROBE_DEPTH=0"
rem 2) JAVA_HOME and java on PATH
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" call :probe "%JAVA_HOME%\bin\java.exe"
for /f "delims=" %%P in ('where java 2^>nul') do if not defined JAVA_EXE call :probe "%%~fP"
rem 3) Java runtimes shipped with the Minecraft launchers (official / PCL / HMCL)
if defined APPDATA call :probe_tree "%APPDATA%\.minecraft\runtime"
if defined APPDATA call :probe_tree "%APPDATA%\.minecraft\javas"
if defined LOCALAPPDATA call :probe_tree "%LOCALAPPDATA%\Packages\Microsoft.4297127D64EC6_8wekyb3d8bbwe\LocalCache\Local\runtime"
if defined JAVA_EXE goto launch
echo [GitLink] No Java 17 or newer was found on this computer.
echo           Start Minecraft once (any version from 1.18 on) so the launcher downloads Java,
echo           or install Java from https://adoptium.net - then run this script again.
pause
exit /b 1

:launch
echo Starting GitLink with: %JAVA_EXE%
start "GitLink" /wait "%JAVA_EXE%" -jar "%JAR%" %*
if errorlevel 1 goto failed
exit /b 0

:failed
echo [GitLink] GitLink exited with an error (code %errorlevel%).
if defined APPDATA echo           Details were written to %APPDATA%\GitLink\error.log
pause
exit /b 1

rem ---- helpers -------------------------------------------------------------------------

rem %1 = a directory that contains Java runtimes somewhere below it.
:probe_tree
if "%~1"=="" exit /b 0
if not exist "%~1\" exit /b 0
call :probe_dir "%~1"
exit /b 0

rem %1 = a directory. Checks bin\java.exe and java.exe here, then one level of sub folders (bounded depth).
:probe_dir
if not exist "%~1\" exit /b 0
if exist "%~1\bin\java.exe" call :probe "%~1\bin\java.exe"
if not defined JAVA_EXE if exist "%~1\java.exe" call :probe "%~1\java.exe"
if not defined JAVA_EXE if %PROBE_DEPTH% LSS 3 for /d %%A in ("%~1\*") do if not defined JAVA_EXE call :probe_sub "%%~fA"
exit /b 0

:probe_sub
set /a PROBE_DEPTH+=1 >nul
call :probe_dir "%~1"
set /a PROBE_DEPTH-=1 >nul
exit /b 0

rem %1 = java.exe. Sets JAVA_EXE (javaw.exe next to it when present) when its major version is >= 17.
rem The Microsoft Store stub in WindowsApps is skipped: running it opens the Store instead of Java.
:probe
set "PROBE_DIR=%~dp1"
if not "%PROBE_DIR:WindowsApps=%"=="%PROBE_DIR%" exit /b 0
set "PROBE_VERSION="
rem Run java.exe by name from its own folder: a quoted path inside for /f breaks on spaces.
pushd "%PROBE_DIR%"
for /f "tokens=3" %%A in ('java.exe -version 2^>^&1') do if not defined PROBE_VERSION set "PROBE_VERSION=%%~A"
popd
if not defined PROBE_VERSION exit /b 0
set "PROBE_MAJOR=%PROBE_VERSION:.= %"
call :accept %PROBE_MAJOR% "%~1"
exit /b 0

rem %1 = first version component, %2 = second (for 1.8 style versions), %3 = java.exe
:accept
set "PROBE_MAJOR=%~1"
if "%PROBE_MAJOR%"=="1" if not "%~2"=="" set "PROBE_MAJOR=%~2"
if %PROBE_MAJOR% LSS 17 exit /b 0
set "JAVA_EXE=%~dp3javaw.exe"
if not exist "%~dp3javaw.exe" set "JAVA_EXE=%~3"
exit /b 0

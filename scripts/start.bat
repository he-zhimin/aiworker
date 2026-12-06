@echo off
setlocal EnableDelayedExpansion
title AIWorker Start

REM ============================================================
REM  AIWorker launcher (backend Spring Boot + frontend Vite)
REM
REM  Usage (flags may be combined in any order):
REM    scripts\start.bat                 start using the existing JAR
REM    scripts\start.bat build           mvn package first, then start
REM    scripts\start.bat restart         stop old processes first, then start
REM    scripts\start.bat restart build   stop + build + start
REM
REM  Without "restart" a port that is already listening is left alone,
REM  the old process is NOT killed.
REM
REM  Startup must go through this script: the working directory is forced
REM  to the repo root, because the backend writes to ./logs and ./data
REM  (H2 file DB) using relative paths.
REM
REM  Keep this file ASCII-only and CRLF-terminated. cmd re-reads a batch
REM  file by byte offset, so switching the code page (chcp) while the file
REM  contains multi-byte characters can truncate a line at a 512-byte
REM  block boundary.
REM ============================================================

REM Toolchain and ports come from the environment; the defaults below are only
REM fallbacks. Set AIWORKER_JAVA_HOME (or JAVA_HOME) to a JDK 21 install.
set "JDK21=%AIWORKER_JAVA_HOME%"
if not defined JDK21 set "JDK21=%JAVA_HOME%"
set "JAVA_EXE="
if defined JDK21 set "JAVA_EXE=%JDK21%\bin\java.exe"

set "BACKEND_PORT=%AIWORKER_BACKEND_PORT%"
if not defined BACKEND_PORT set "BACKEND_PORT=18088"
set "FRONTEND_PORT=%AIWORKER_FRONTEND_PORT%"
if not defined FRONTEND_PORT set "FRONTEND_PORT=5173"

for %%i in ("%~dp0..") do set "PROJECT_DIR=%%~fi"
set "UI_DIR=%PROJECT_DIR%\aiworker-ui"

set "DO_BUILD=0"
set "DO_RESTART=0"
for %%a in (%*) do (
    if /i "%%~a"=="build"   set "DO_BUILD=1"
    if /i "%%~a"=="--build" set "DO_BUILD=1"
    if /i "%%~a"=="restart" set "DO_RESTART=1"
)

echo ==========================================
echo          AIWorker start
echo ==========================================

if not defined JAVA_EXE (
    echo [ERROR] Set AIWORKER_JAVA_HOME ^(or JAVA_HOME^) to a JDK 21 install.
    goto :done
)
if not exist "%JAVA_EXE%" (
    echo [ERROR] JDK 21 not found: "%JAVA_EXE%"
    echo         Set AIWORKER_JAVA_HOME ^(or JAVA_HOME^) to a JDK 21 install.
    goto :done
)

if "%DO_RESTART%"=="1" goto :restart

:decide
if "%DO_BUILD%"=="1" goto :build
call :resolve_jar
if not defined JAR (
    echo [INFO] JAR not found, building first...
    goto :build
)
goto :run_backend

REM ------------------------------------------------------------
REM  restart: stop old processes, wait for the ports to be released
REM ------------------------------------------------------------
:restart
echo [restart] stopping the running processes...
call "%PROJECT_DIR%\scripts\stop.bat"
call :wait_port_free %BACKEND_PORT% 15
call :wait_port_free %FRONTEND_PORT% 15
echo.
goto :decide

REM ------------------------------------------------------------
REM  build
REM ------------------------------------------------------------
:build
echo [build] mvn package -DskipTests with JDK 21...
set "JAVA_HOME=%JDK21%"
set "PATH=%JDK21%\bin;%PATH%"
pushd "%PROJECT_DIR%"
REM "clean" is required: with stale classes left in target/ the incremental
REM compiler skips aiworker-plugin-api and aiworker-server then fails to
REM resolve com.aiworker.plugin.api.*
call mvn -q -DskipTests -pl aiworker-server -am clean package
set "BUILD_RC=!errorlevel!"
popd
if not "!BUILD_RC!"=="0" (
    echo [ERROR] build failed, exit code !BUILD_RC!
    goto :done
)
call :resolve_jar
if not defined JAR (
    echo [ERROR] build finished but no aiworker-server-*.jar under target
    goto :done
)
echo [build] done

REM ------------------------------------------------------------
REM  backend
REM ------------------------------------------------------------
:run_backend
call :is_listening %BACKEND_PORT%
if "!LISTENING!"=="1" (
    echo [backend] port %BACKEND_PORT% already listening, skipped
) else (
    echo [backend] starting with JDK 21...
    start "AIWorker-Backend" /D "%PROJECT_DIR%" "%JAVA_EXE%" -jar "%JAR%"
    call :wait_port %BACKEND_PORT% 90
    if "!LISTENING!"=="1" (
        call :find_pid %BACKEND_PORT%
        echo !PID!>"%PROJECT_DIR%\backend.pid"
        echo [backend] ready  http://localhost:%BACKEND_PORT%   PID !PID!
    ) else (
        echo [backend] timed out, check the logs under "%PROJECT_DIR%\logs"
    )
)

REM ------------------------------------------------------------
REM  frontend
REM ------------------------------------------------------------
:run_frontend
call :is_listening %FRONTEND_PORT%
if "!LISTENING!"=="1" (
    echo [frontend] port %FRONTEND_PORT% already listening, skipped
) else (
    if not exist "%UI_DIR%\node_modules" (
        echo [frontend] node_modules missing, running npm install...
        pushd "%UI_DIR%"
        call npm install
        popd
    )
    echo [frontend] starting Vite dev server...
    start "AIWorker-Frontend" /D "%UI_DIR%" cmd /c npm run dev
    call :wait_port %FRONTEND_PORT% 45
    if "!LISTENING!"=="1" (
        call :find_pid %FRONTEND_PORT%
        echo !PID!>"%PROJECT_DIR%\frontend.pid"
        echo [frontend] ready  http://localhost:%FRONTEND_PORT%   PID !PID!
    ) else (
        echo [frontend] timed out, check the AIWorker-Frontend window
    )
)

echo.
echo ==========================================
echo   done. open http://localhost:%FRONTEND_PORT%
echo ==========================================

:done
echo.
pause >nul
exit /b 0

REM ============================================================
REM  Subroutines
REM ============================================================

REM  resolve_jar   sets JAR to the newest aiworker-server-*.jar
:resolve_jar
set "JAR="
for /f "delims=" %%j in ('dir /b /o-d "%PROJECT_DIR%\aiworker-server\target\aiworker-server-*.jar" 2^>nul') do if not defined JAR set "JAR=%PROJECT_DIR%\aiworker-server\target\%%j"
exit /b 0

REM  is_listening  PORT   sets LISTENING to 0 or 1
:is_listening
set "LISTENING=0"
for /f "tokens=*" %%x in ('netstat -ano ^| findstr ":%~1 " ^| findstr "LISTENING"') do set "LISTENING=1"
exit /b 0

REM  find_pid  PORT   sets PID
:find_pid
set "PID="
for /f "tokens=5" %%p in ('netstat -ano ^| findstr ":%~1 " ^| findstr "LISTENING"') do set "PID=%%p"
exit /b 0

REM  wait_port_free  PORT  MAX_TRIES   poll every 2s until the port is free
:wait_port_free
set /a "FREE_N=0"
:wait_port_free_loop
call :is_listening %~1
if "!LISTENING!"=="0" exit /b 0
set /a "FREE_N+=1"
if !FREE_N! geq %~2 exit /b 1
"%SystemRoot%\System32\ping.exe" -n 3 127.0.0.1 >nul 2>&1
goto :wait_port_free_loop

REM  wait_port  PORT  MAX_TRIES   poll every 2s until the port listens
:wait_port
set /a "WAIT_N=0"
:wait_port_loop
call :is_listening %~1
if "!LISTENING!"=="1" exit /b 0
set /a "WAIT_N+=1"
if !WAIT_N! geq %~2 exit /b 1
REM Use ping instead of timeout: cmd resolves %SystemRoot% absolutely so
REM Git Bash's GNU timeout cannot shadow it, and ping does not read stdin,
REM so it still waits when stdin is redirected.
"%SystemRoot%\System32\ping.exe" -n 3 127.0.0.1 >nul 2>&1
goto :wait_port_loop

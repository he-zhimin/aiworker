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
REM    scripts\start.bat nopause         do not wait for a key at the end
REM
REM  Backend/frontend output is written to logs\aiworker-*.log; previous logs
REM  are archived under logs\archive so a crash is not lost on restart.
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
REM A machine-local JDK path may also be written to <project>\logs\.java-home;
REM AIWORKER_JAVA_HOME still wins. That file is ignored by git.
for %%i in ("%~dp0..") do set "PROJECT_DIR=%%~fi"
set "UI_DIR=%PROJECT_DIR%\aiworker-ui"
set "SERVER_DIR=%PROJECT_DIR%\aiworker-server"
set "LOG_DIR=%PROJECT_DIR%\logs"
set "ARCHIVE_DIR=%LOG_DIR%\archive"
set "JAVA_HOME_FILE=%LOG_DIR%\.java-home"

REM Pin the H2 URL to the real data directory so every launcher agrees.
REM H2 resolves "./data/aiworker" against the JVM working directory; without
REM this, running from the repo root reads an empty <repo>\data DB instead of
REM <repo>\aiworker-server\data where existing data lives. Forward slashes are
REM required inside the JDBC URL.
set "DATA_DIR=%SERVER_DIR%\data"
if not defined AIWORKER_DB_URL set "AIWORKER_DB_URL=jdbc:h2:file:%DATA_DIR:\=/%/aiworker;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE"

set "JDK21=%AIWORKER_JAVA_HOME%"
if not defined JDK21 if exist "%JAVA_HOME_FILE%" for /f "usebackq delims=" %%j in ("%JAVA_HOME_FILE%") do set "JDK21=%%~j"
if not defined JDK21 set "JDK21=%JAVA_HOME%"
set "JAVA_EXE="
if defined JDK21 set "JAVA_EXE=%JDK21%\bin\java.exe"

set "BACKEND_PORT=%AIWORKER_BACKEND_PORT%"
if not defined BACKEND_PORT set "BACKEND_PORT=18088"
set "FRONTEND_PORT=%AIWORKER_FRONTEND_PORT%"
if not defined FRONTEND_PORT set "FRONTEND_PORT=5173"

set "DO_BUILD=0"
set "DO_RESTART=0"
set "DO_PAUSE=1"
for %%a in (%*) do (
    if /i "%%~a"=="build"   set "DO_BUILD=1"
    if /i "%%~a"=="--build" set "DO_BUILD=1"
    if /i "%%~a"=="restart" set "DO_RESTART=1"
    if /i "%%~a"=="nopause" set "DO_PAUSE=0"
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
"%JAVA_EXE%" -version 2>&1 | findstr /R /C:"version.*21\." >nul 2>&1
if errorlevel 1 (
    echo [ERROR] JDK 21 required, but "%JAVA_EXE%" is not Java 21.
    echo         Set AIWORKER_JAVA_HOME, or write a JDK 21 path to:
    echo         "%JAVA_HOME_FILE%"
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
REM Portable node bootstrap: ACP / MCP agents are spawned as `npx ...`
REM children of the JVM. A JVM started from a desktop/IDE shell may not
REM inherit the user's node PATH, and non-default install dirs (for example
REM C:\tools\nodejs\<ver>) are absent from ProcessPathHelper's candidate
REM list, so npx is unreachable and every delegation dies with "ACP process
REM exited before responding". Resolve THIS machine's node dir dynamically
REM and prepend it, so the fix follows node wherever it is installed --
REM nothing machine-specific is committed. Must stay ASCII-only (see header).
for /f "usebackq delims=" %%d in (`powershell -NoProfile -Command "$n=(Get-Command node -ErrorAction SilentlyContinue).Source; if(-not $n){$n=Join-Path $env:ProgramFiles 'nodejs\node.exe'}; if(Test-Path $n){Split-Path -Parent $n}"`) do set "NODE_BIN_DIR=%%d"
if defined NODE_BIN_DIR set "PATH=%NODE_BIN_DIR%;%PATH%"
if defined NODE_BIN_DIR echo [backend] node dir prepended to PATH: %NODE_BIN_DIR%
call :is_listening %BACKEND_PORT%
if "!LISTENING!"=="1" (
    echo [backend] port %BACKEND_PORT% already listening, skipped
) else (
    echo [backend] starting with JDK 21...
    call :archive_logs backend
    powershell -NoProfile -Command "Start-Process -FilePath '%JAVA_EXE%' -ArgumentList @('-XX:ErrorFile=%LOG_DIR%\hs_err_pid%%p.log','-XX:+HeapDumpOnOutOfMemoryError','-XX:HeapDumpPath=%LOG_DIR%','-jar','%JAR%') -WorkingDirectory '%PROJECT_DIR%' -RedirectStandardOutput '%LOG_DIR%\aiworker-backend.log' -RedirectStandardError '%LOG_DIR%\aiworker-backend.err.log' -WindowStyle Hidden"
    call :wait_port %BACKEND_PORT% 90
    if "!LISTENING!"=="1" (
        call :find_pid %BACKEND_PORT%
        echo !PID!>"%PROJECT_DIR%\backend.pid"
        call :wait_health %BACKEND_PORT% 90
        if "!HEALTH_OK!"=="1" (
            echo [backend] ready  http://localhost:%BACKEND_PORT%   PID !PID!   health=UP
        ) else (
            echo [backend] port is listening but health check failed; see "%LOG_DIR%\aiworker-backend.log"
        )
    ) else (
        echo [backend] timed out, check the logs under "%LOG_DIR%"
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
    call :archive_logs frontend
    REM Network-mapped drives do not support fs.watch; Vite must poll.
    set "CHOKIDAR_USEPOLLING=true"
    if defined AIWORKER_NPM_CACHE set "npm_config_cache=%AIWORKER_NPM_CACHE%"
    REM Launch Vite directly with node: a cmd.exe/npm.cmd shim spawned from a
    REM UNC or mapped drive exits immediately (empty logs, no listener). node.exe
    REM survives the parent shell exit and keeps the caller's NODE_OPTIONS shims.
    powershell -NoProfile -Command "$node=(Get-Command node -ErrorAction SilentlyContinue).Source; if(-not $node){$node=Join-Path $env:ProgramFiles 'nodejs\node.exe'}; Start-Process -FilePath $node -ArgumentList @('%UI_DIR%\node_modules\vite\bin\vite.js') -WorkingDirectory '%UI_DIR%' -RedirectStandardOutput '%LOG_DIR%\aiworker-frontend.log' -RedirectStandardError '%LOG_DIR%\aiworker-frontend.err.log' -WindowStyle Hidden"
    call :wait_port %FRONTEND_PORT% 45
    if "!LISTENING!"=="1" (
        call :find_pid %FRONTEND_PORT%
        echo !PID!>"%PROJECT_DIR%\frontend.pid"
        echo [frontend] ready  http://localhost:%FRONTEND_PORT%   PID !PID!
    ) else (
        echo [frontend] timed out, check "%LOG_DIR%\aiworker-frontend.log"
    )
)

echo.
echo ==========================================
echo   done. open http://localhost:%FRONTEND_PORT%
echo ==========================================

:done
echo.
if "%DO_PAUSE%"=="1" pause >nul
exit /b 0

REM ============================================================
REM  Subroutines
REM ============================================================

REM  archive_logs  SERVICE   move previous logs for one service into logs\archive
:archive_logs
if not exist "%LOG_DIR%" mkdir "%LOG_DIR%" >nul 2>&1
if not exist "%ARCHIVE_DIR%" mkdir "%ARCHIVE_DIR%" >nul 2>&1
set "STAMP="
for /f "usebackq delims=" %%t in (`powershell -NoProfile -Command "Get-Date -Format yyyyMMdd-HHmmss"`) do set "STAMP=%%t"
if not defined STAMP set "STAMP=manual"
for %%f in ("%LOG_DIR%\aiworker-%~1.log" "%LOG_DIR%\aiworker-%~1.err.log") do (
    if exist "%%~f" move /y "%%~f" "%ARCHIVE_DIR%\%%~nf-!STAMP!.log" >nul 2>&1
)
exit /b 0

REM  wait_health  PORT  MAX_TRIES   poll /actuator/health every 2s
:wait_health
set "HEALTH_OK=0"
powershell -NoProfile -Command "$deadline=(Get-Date).AddSeconds((%~2)*2); while ((Get-Date) -lt $deadline) { try { $r=Invoke-WebRequest -Uri 'http://localhost:%~1/actuator/health' -UseBasicParsing -TimeoutSec 2; if ($r.StatusCode -eq 200) { exit 0 } } catch {}; Start-Sleep -Seconds 2 }; exit 1" >nul 2>&1
if !errorlevel! equ 0 set "HEALTH_OK=1"
exit /b 0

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

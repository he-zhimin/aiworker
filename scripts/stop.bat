@echo off
setlocal EnableDelayedExpansion
title AIWorker Stop

REM ============================================================
REM  AIWorker stop script (backend + frontend)
REM
REM  Only ends the processes of THIS project, matched precisely by PID
REM  file, listening port, or java command line. It never kills every
REM  java.exe / node.exe by image name.
REM
REM  Keep this file ASCII-only and CRLF-terminated. cmd re-reads a batch
REM  file by byte offset, so switching the code page (chcp) while the file
REM  contains multi-byte characters can truncate a line at a 512-byte
REM  block boundary.
REM ============================================================

set "BACKEND_PORT=%AIWORKER_BACKEND_PORT%"
if not defined BACKEND_PORT set "BACKEND_PORT=18088"
set "FRONTEND_PORT=%AIWORKER_FRONTEND_PORT%"
if not defined FRONTEND_PORT set "FRONTEND_PORT=5173"
set "JAR_PATTERN=aiworker-server-*.jar"

for %%i in ("%~dp0..") do set "PROJECT_DIR=%%~fi"

echo ==========================================
echo          AIWorker stop
echo ==========================================

echo.
echo [backend] port %BACKEND_PORT%
call :stop_pid_file "%PROJECT_DIR%\backend.pid" graceful
call :stop_port %BACKEND_PORT% graceful
call :stop_by_jar

echo.
echo [frontend] port %FRONTEND_PORT%
call :stop_pid_file "%PROJECT_DIR%\frontend.pid"
call :stop_port %FRONTEND_PORT%

del "%PROJECT_DIR%\backend.pid"  >nul 2>&1
del "%PROJECT_DIR%\frontend.pid" >nul 2>&1

echo.
echo ==========================================
echo   all stopped
echo ==========================================
"%SystemRoot%\System32\ping.exe" -n 4 127.0.0.1 >nul 2>&1
exit /b 0

REM ============================================================
REM  Subroutines
REM ============================================================

REM  stop_pid_file  PID_FILE   end the process recorded in the PID file
:stop_pid_file
if not exist "%~1" (
    echo   - no PID file, skipped
    exit /b 0
)
set "PF_PID="
for /f "usebackq tokens=1" %%p in ("%~1") do set "PF_PID=%%p"
if not defined PF_PID (
    echo   - PID file is empty, skipped
    exit /b 0
)
tasklist /FI "PID eq !PF_PID!" /FO CSV /NH 2>nul | findstr /C:"java.exe" /C:"node.exe" >nul 2>&1
if !errorlevel! neq 0 (
    echo   - PID !PF_PID! is gone, skipped
    exit /b 0
)
REM A stale PID can be reused by an unrelated process; only kill when the
REM command line still points at this project.
set "PF_CMD="
for /f "usebackq delims=" %%c in (`powershell -NoProfile -Command "(Get-CimInstance Win32_Process -Filter 'ProcessId=!PF_PID!' -ErrorAction SilentlyContinue).CommandLine"`) do set "PF_CMD=%%c"
echo !PF_CMD! | findstr /I /C:"%PROJECT_DIR%" >nul 2>&1
if !errorlevel! neq 0 (
    echo   - PID !PF_PID! is not this project, skipped
    exit /b 0
)
if /i "%~2"=="graceful" (
    call :kill_graceful !PF_PID!
    echo   - ended PID !PF_PID!  [from PID file, graceful]
) else (
    taskkill /F /T /PID !PF_PID! >nul 2>&1
    if !errorlevel! equ 0 (
        echo   - ended PID !PF_PID!  [from PID file]
    ) else (
        echo   - failed to end PID !PF_PID!
    )
)
exit /b 0

REM  stop_port  PORT   end whatever is listening on the port
:stop_port
set "SP_HIT=0"
for /f "tokens=5" %%p in ('netstat -ano ^| findstr ":%~1 " ^| findstr "LISTENING"') do (
    set "SP_HIT=1"
    if /i "%~2"=="graceful" (
        call :kill_graceful %%p
        echo   - ended PID %%p  [graceful]
    ) else (
        taskkill /F /T /PID %%p >nul 2>&1
        if !errorlevel! equ 0 (
            echo   - ended PID %%p
        ) else (
            echo   - failed to end PID %%p
        )
    )
)
if "!SP_HIT!"=="0" echo   - nothing listening on port %~1, skipped
exit /b 0

REM  kill_graceful  PID   let the JVM run its shutdown hooks, then force-kill
:kill_graceful
set "KG_PID=%~1"
if not defined KG_PID exit /b 0
taskkill /PID !KG_PID! >nul 2>&1
set /a "KG_N=0"
:kill_graceful_wait
tasklist /FI "PID eq !KG_PID!" /FO CSV /NH 2>nul | findstr /C:"!KG_PID!" >nul 2>&1
if !errorlevel! neq 0 exit /b 0
set /a "KG_N+=1"
if !KG_N! geq 10 (
    taskkill /F /T /PID !KG_PID! >nul 2>&1
    exit /b 0
)
"%SystemRoot%\System32\ping.exe" -n 2 127.0.0.1 >nul 2>&1
goto :kill_graceful_wait

REM  stop_by_jar   fallback: end java processes whose command line has our JAR
:stop_by_jar
powershell -NoProfile -Command "$p = Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | Where-Object { $_.CommandLine -like '*%JAR_PATTERN%*' }; if ($p) { $p | ForEach-Object { Stop-Process -Id $_.ProcessId -Force; Write-Host ('  - ended PID ' + $_.ProcessId + '  [JAR fallback]') } }" 2>nul
exit /b 0

@echo off
REM Restart both AIWorker services without the final pause.
REM Extra flags such as "build" are passed through to start.bat.
call "%~dp0start.bat" restart nopause %*

@echo off
cd /d "%~dp0"
call npm.cmd run build:installer
set "result=%errorlevel%"
pause
exit /b %result%

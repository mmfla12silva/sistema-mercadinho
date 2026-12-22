@echo off
cd /d "%~dp0"
call npm.cmd run setup
set "result=%errorlevel%"
pause
exit /b %result%

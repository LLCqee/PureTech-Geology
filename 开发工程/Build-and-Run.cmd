@echo off
setlocal
chcp 65001 >nul

set "task=buildAndRunClient"
if /I "%~1"=="--build-only" set "task=build"

powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File "%~dp0开发.ps1" -Task %task% -Offline
set "result=%errorlevel%"
if not "%result%"=="0" if /I not "%~1"=="--build-only" pause
exit /b %result%

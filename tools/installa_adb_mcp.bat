@echo off
setlocal
title Installazione server MCP adb-plancia
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0setup_adb_mcp.ps1"
set "RC=%ERRORLEVEL%"
echo.
echo Codice di uscita: %RC%
pause
exit /b %RC%

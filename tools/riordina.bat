@echo off
cd /d "%~dp0.."
if not exist logs mkdir logs
if not exist tools\vecchi mkdir tools\vecchi
for %%F in (*.log) do move /y "%%F" logs\ >nul
if exist foto_2026-12-27 move foto_2026-12-27 logs\ >nul
if exist aggiornamento_v2 move aggiornamento_v2 tools\ >nul
for %%F in (copia_apk.bat elimina_atoto.bat ripara_config.bat ripara_config.py ripristina_debloat.bat usb_diag.bat adb_mcp.py.*.bak) do if exist "%%F" move /y "%%F" tools\vecchi\ >nul
echo.
dir /b
echo.
echo Riordino finito. Chiudi.
pause

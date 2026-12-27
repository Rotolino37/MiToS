@echo off
cd /d "%~dp0"
set "LOG=%~dp0..\logs\usb_diag.log"
set "PSQ=Get-PnpDevice -PresentOnly | Where-Object {$_.InstanceId -like 'USB*' -or $_.Class -eq 'AndroidUsbDeviceClass'} | Sort-Object InstanceId | ForEach-Object { '{0} | {1} | {2} | {3}' -f $_.Status, $_.Class, $_.FriendlyName, $_.InstanceId }"

echo Lascia il cavo collegato alla radio, poi premi un tasto.
pause >nul
echo ==== COLLEGATO ==== > "%LOG%"
powershell -NoProfile -Command "%PSQ%" >> "%LOG%" 2>&1
adb devices -l >> "%LOG%" 2>&1

echo.
echo Ora SCOLLEGA il cavo dal portatile, aspetta 5 secondi, poi premi un tasto.
pause >nul
echo ==== SCOLLEGATO ==== >> "%LOG%"
powershell -NoProfile -Command "%PSQ%" >> "%LOG%" 2>&1

echo.
echo Ora RICOLLEGA il cavo, aspetta 10 secondi, poi premi un tasto.
pause >nul
echo ==== RICOLLEGATO ==== >> "%LOG%"
powershell -NoProfile -Command "%PSQ%" >> "%LOG%" 2>&1
adb devices -l >> "%LOG%" 2>&1

echo ==== FINE ==== >> "%LOG%"
echo.
echo Fatto. Chiudi e scrivi "fatto" a Claude.
pause

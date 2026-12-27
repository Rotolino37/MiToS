@echo off
cd /d "%~dp0"
powershell -NoProfile -Command "$roots=@((Join-Path (Get-Location) 'apk')); $roots += Get-CimInstance Win32_LogicalDisk -Filter 'DriveType=2' | ForEach-Object { $_.DeviceID + '\' }; $f = $roots | ForEach-Object { Get-ChildItem -Path $_ -Filter 'atoto*.apk' -File -Recurse -Depth 2 -ErrorAction SilentlyContinue }; if (-not $f) { 'NESSUN FILE ATOTO' } else { $f | ForEach-Object { 'Elimino ' + $_.FullName; Remove-Item -LiteralPath $_.FullName -Force } }" > "%~dp0elimina_atoto.log" 2>&1
type "%~dp0elimina_atoto.log"
echo.
pause

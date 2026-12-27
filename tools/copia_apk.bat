@echo off
cd /d "%~dp0"
if not exist "%~dp0apk" mkdir "%~dp0apk"
powershell -NoProfile -Command "$dest=Join-Path (Get-Location) 'apk'; $f = Get-PSDrive -PSProvider FileSystem | Where-Object { $_.Name -ne 'C' } | ForEach-Object { Get-ChildItem -Path $_.Root -Filter *.apk -File -Recurse -Depth 2 -ErrorAction SilentlyContinue }; if (-not $f) { 'NESSUN APK TROVATO' } else { $f | Copy-Item -Destination $dest -Force; $f | ForEach-Object { '{0} | {1} byte' -f $_.Name, $_.Length } }" > "%~dp0copia_apk.log" 2>&1
type "%~dp0copia_apk.log"
echo.
echo Fatto. Chiudi.
pause

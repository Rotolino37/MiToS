@echo off
setlocal
title Plancia - scarica mappe
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -Command "$t=Get-Content -LiteralPath '%~f0' -Raw; $i=$t.LastIndexOf('#INIZIO#'); Invoke-Expression $t.Substring($i)"
echo.
pause
exit /b
#INIZIO#
$ErrorActionPreference='Stop'
[Net.ServicePointManager]::SecurityProtocol='Tls12'
try{
if(-not(Test-Path 'pmtiles.exe')){
  Write-Host 'Scarico lo strumento ufficiale pmtiles da GitHub (protomaps/go-pmtiles)...'
  $r=Invoke-RestMethod 'https://api.github.com/repos/protomaps/go-pmtiles/releases/latest' -Headers @{'User-Agent'='plancia'}
  $a=$r.assets | Where-Object {$_.name -match 'Windows_x86_64\.zip$'} | Select-Object -First 1
  Invoke-WebRequest $a.browser_download_url -OutFile 'pmtiles.zip' -UseBasicParsing
  Expand-Archive 'pmtiles.zip' '.' -Force; Remove-Item 'pmtiles.zip'
}
$src=$null
foreach($g in 1..6){
  $u='https://build.protomaps.com/'+(Get-Date).ToUniversalTime().AddDays(-$g).ToString('yyyyMMdd')+'.pmtiles'
  try{ $q=[Net.WebRequest]::Create($u);$q.Method='HEAD';$q.GetResponse().Close();$src=$u;break }catch{}
}
if(-not $src){throw 'Nessuna mappa mondiale raggiungibile: controlla la connessione'}
Write-Host ('Origine: '+$src)
$M=@(@('Prova_Treviso_Venezia','11.90,45.35,12.70,45.85'),@('Italia','6.60,35.40,18.60,47.10'),@('Slovenia','13.35,45.40,16.65,46.90'),@('Croazia','13.40,42.35,19.50,46.60'),@('Svizzera','5.90,45.80,10.55,47.85'))
Write-Host ''
for($n=0;$n -lt $M.Count;$n++){Write-Host ('  '+($n+1)+'  '+$M[$n][0])}
$k=[int](Read-Host 'Quale mappa (numero)')-1
if($k -lt 0 -or $k -ge $M.Count){throw 'Scelta non valida'}
$z=if((Read-Host 'Dettaglio: C completo, R ridotto (circa meta spazio)') -match '^[rR]'){14}else{15}
$out=$M[$k][0]+'.pmtiles'
Write-Host 'Calcolo la dimensione, senza scaricare...'
& .\pmtiles.exe extract $src $out ('--bbox='+$M[$k][1]) ('--maxzoom='+$z) --dry-run
if((Read-Host 'Scarico davvero? (s/n)') -notmatch '^[sS]'){Write-Host 'Annullato';return}
& .\pmtiles.exe extract $src $out ('--bbox='+$M[$k][1]) ('--maxzoom='+$z)
if($LASTEXITCODE -ne 0){throw 'Estrazione non riuscita'}
Write-Host ('Fatto: '+(Resolve-Path $out)+'. Copialo sulla SD o sulla chiavetta e caricalo da Impostazioni, Mappe offline.')
}catch{Write-Host ('Errore: '+$_.Exception.Message) -ForegroundColor Red}

@echo off
setlocal
title MiToS - mappe su chiavetta
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -Command "$t=Get-Content -LiteralPath '%~f0' -Raw; $i=$t.LastIndexOf('#INIZIO#'); Invoke-Expression $t.Substring($i)"
echo.
if not defined MITOS_SOLO_CONTROLLO pause
exit /b
#INIZIO#
$ErrorActionPreference='Stop'
[Net.ServicePointManager]::SecurityProtocol='Tls12'
$ProgressPreference='SilentlyContinue'
$U='https://github.com/Rotolino37/MiToS/releases/download/mappe/'
function Leggi-Indice{ $w=New-Object Net.WebClient; $w.Encoding=[Text.Encoding]::UTF8; $w.Headers['User-Agent']='mitos'; $w.DownloadString($U+'mappe.json') }
function Elenco($o){
  $l=@()
  if($o.rete){$l+=[pscustomobject]@{nome='Strade principali';f=$o.rete}}
  foreach($m in $o.mappe){ if($m.id -ne 'veneto'){ if($m.strade){$l+=[pscustomobject]@{nome="$($m.nome), strade";f=$m.strade}}; $l+=[pscustomobject]@{nome="$($m.nome), mappa";f=$m} } }
  $l
}
function Impronta($p){ (Get-FileHash -LiteralPath $p -Algorithm SHA256).Hash.ToLower() }
function Prendi($f,$dir){
  $d=Join-Path $dir $f.file; $p="$d.parte"
  if((Test-Path $d) -and (Get-Item $d).Length -eq $f.byte){ if((Impronta $d) -eq $f.sha256){return 'gia presente'}; Remove-Item $d }
  foreach($i in 1..8){
    & curl.exe -L --fail --silent --show-error --retry 5 --retry-delay 3 -C - -o $p $f.url
    if((Test-Path $p) -and (Get-Item $p).Length -ge $f.byte){break}
    if($i -eq 8){throw "Scaricamento non riuscito: $($f.file)"}
    Start-Sleep ($i*3)
  }
  if((Impronta $p) -ne $f.sha256){Remove-Item $p; throw "File rovinato: $($f.file). Rilancia lo script."}
  Move-Item $p $d -Force; 'fatto'
}
if($env:MITOS_SOLO_CONTROLLO){Write-Host 'Script leggibile';return}
try{
  $j=Leggi-Indice; $l=@(Elenco ($j|ConvertFrom-Json)); $tot=($l|ForEach-Object{$_.f.byte}|Measure-Object -Sum).Sum
  Write-Host 'Mappe di Italia, Slovenia, Croazia e Svizzera per MiToS' -ForegroundColor Cyan
  Write-Host ('Spazio necessario: {0:N1} GB' -f ($tot/1e9))
  $v=@(Get-CimInstance Win32_LogicalDisk | Where-Object {$_.DriveType -eq 2 -and $_.Size})
  if($v.Count -eq 0){throw 'Nessuna chiavetta trovata: inseriscila e rilancia lo script.'}
  $k=0
  if($v.Count -gt 1){
    for($i=0;$i -lt $v.Count;$i++){Write-Host ('  {0}  {1} {2}  {3:N1} GB liberi' -f ($i+1),$v[$i].DeviceID,$v[$i].VolumeName,($v[$i].FreeSpace/1e9))}
    $k=[int](Read-Host 'Quale chiavetta (numero)')-1; if($k -lt 0 -or $k -ge $v.Count){throw 'Scelta non valida'}
  }
  $dir="$($v[$k].DeviceID)\MiToS\mappe"; New-Item -ItemType Directory -Force $dir | Out-Null
  $gia=(Get-ChildItem $dir -File | Measure-Object Length -Sum).Sum
  if($v[$k].FreeSpace+$gia -lt $tot+50MB){throw ('Spazio insufficiente su {0}: servono {1:N1} GB' -f $v[$k].DeviceID,($tot/1e9))}
  Write-Host "Copio in $dir. Se si interrompe, rilancia: riprende da dove era."; Write-Host ''
  $n=0
  foreach($x in $l){$n++; Write-Host ('  {0,2}/{1}  {2,-32} {3,6:N0} MB  ' -f $n,$l.Count,$x.nome,($x.f.byte/1e6)) -NoNewline; Write-Host (Prendi $x.f $dir)}
  [IO.File]::WriteAllText((Join-Path $dir 'mappe.json'),$j,(New-Object Text.UTF8Encoding $false))
  Write-Host ''; Write-Host 'Finito. Rimuovi la chiavetta in modo sicuro e inseriscila nella radio con MiToS aperto: la copia parte da sola.' -ForegroundColor Green
}catch{ Write-Host ''; Write-Host ('Errore: '+$_.Exception.Message) -ForegroundColor Red }

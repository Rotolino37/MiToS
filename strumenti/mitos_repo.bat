@echo off
setlocal
title MiToS - repository
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -Command "$t=Get-Content -LiteralPath '%~f0' -Raw; $i=$t.LastIndexOf('#INIZIO#'); Invoke-Expression $t.Substring($i)"
echo.
if not defined MITOS_SOLO_CONTROLLO pause
exit /b
#INIZIO#
$ErrorActionPreference='Stop'
[Net.ServicePointManager]::SecurityProtocol='Tls12'
$ProgressPreference='SilentlyContinue'
$R='Rotolino37/MiToS'
$QUI=(Get-Location).Path
$DATI=Join-Path $QUI 'mitos_repo'
New-Item -ItemType Directory -Force $DATI | Out-Null
function Riprova($b){ foreach($i in 1..4){ try{ return (& $b) }catch{ if($i -eq 4){throw}; Start-Sleep ($i*3) } } }
function Scarica-Strumento($repo,$modello,$exe){
  $r=Riprova {Invoke-RestMethod "https://api.github.com/repos/$repo/releases/latest" -Headers @{'User-Agent'='mitos'}}
  $a=$r.assets | Where-Object {$_.name -match $modello} | Select-Object -First 1
  $z=Join-Path $DATI 'strumento.zip'; $t=Join-Path $DATI 'strumento'
  Riprova {Invoke-WebRequest $a.browser_download_url -OutFile $z -UseBasicParsing}
  if($a.digest -and $a.digest -ne ('sha256:'+(Get-FileHash $z -Algorithm SHA256).Hash.ToLower())){throw "Impronta non corretta: $($a.name)"}
  if(Test-Path $t){Remove-Item $t -Recurse -Force}
  Expand-Archive $z $t -Force
  Copy-Item (Get-ChildItem $t -Recurse -Filter $exe | Select-Object -First 1).FullName (Join-Path $DATI $exe) -Force
  Remove-Item $z,$t -Recurse -Force
}
function Gh{
  $e=$ErrorActionPreference;$ErrorActionPreference='Continue'
  try{ & $script:GH @args }finally{$ErrorActionPreference=$e}
  if($LASTEXITCODE -ne 0){throw "Comando non riuscito: gh $($args[0]) $($args[1])"}
}
function Prepara{
  $c=Get-Command gh.exe -ErrorAction SilentlyContinue
  if($c){$script:GH=$c.Source}else{
    $script:GH=Join-Path $DATI 'gh.exe'
    if(-not(Test-Path $script:GH)){Write-Host 'Scarico lo strumento ufficiale di GitHub (cli/cli)...';Scarica-Strumento 'cli/cli' 'windows_amd64\.zip$' 'gh.exe'}
  }
  $ErrorActionPreference='Continue'; & $script:GH auth status --hostname github.com *> $null; $ok=$LASTEXITCODE -eq 0; $ErrorActionPreference='Stop'
  if(-not $ok){
    Write-Host ''
    Write-Host 'Accesso a GitHub: si apre il browser, copia il codice mostrato qui sotto.' -ForegroundColor Yellow
    Gh auth login --hostname github.com --git-protocol https --web
  }
}
function Pmtiles{
  $p=Join-Path $DATI 'pmtiles.exe'
  if(-not(Test-Path $p)){Write-Host 'Scarico lo strumento ufficiale pmtiles...';Scarica-Strumento 'protomaps/go-pmtiles' 'Windows_x86_64\.zip$' 'pmtiles.exe'}
  $p
}
function Aree{ Riprova {Invoke-RestMethod "https://raw.githubusercontent.com/$R/main/mappe/elenco.json" -Headers @{'User-Agent'='mitos'}} }
function Indice{
  try{ $w=New-Object Net.WebClient; $w.Encoding=[Text.Encoding]::UTF8; $w.Headers['User-Agent']='mitos'; $w.DownloadString("https://github.com/$R/releases/download/mappe/mappe.json") | ConvertFrom-Json }catch{ $null }
}
function Scegli-Area($testo){
  $a=(Aree).PSObject.Properties | Sort-Object {$_.Value.ordine}
  Write-Host ''; $i=0; foreach($x in $a){$i++; Write-Host ('  {0}  {1}' -f $i,$x.Value.nome)}
  $k=[int](Read-Host $testo)-1
  if($k -lt 0 -or $k -ge @($a).Count){throw 'Scelta non valida'}
  @($a)[$k].Name
}
function Stato{
  Write-Host ''; Write-Host 'Release' -ForegroundColor Cyan; Gh release list -R $R -L 8
  $m=Indice; if($m){Write-Host ''; Write-Host 'Mappe' -ForegroundColor Cyan; foreach($x in $m.mappe){Write-Host ('  {0,-22} {1,6:N0} MB   dati {2}' -f $x.nome,($x.byte/1e6),$x.data)}}
  Write-Host ''; Write-Host 'Ultime lavorazioni' -ForegroundColor Cyan; Gh run list -R $R -L 6
}
function Mappe-Cloud{
  Write-Host 'Il ritaglio avviene sui server di GitHub: qui non si scarica nulla.'
  $q=Read-Host 'T tutte le aree, S una sola'
  $a= if($q -match '^[sS]'){Scegli-Area 'Quale area (numero)'}else{'tutte'}
  Gh workflow run mappe.yml -R $R -f "aree=$a"
  Write-Host 'Avviato. Tutte le aree richiedono circa mezz''ora: controlla con la voce Stato.' -ForegroundColor Green
}
function Mappa-Locale{
  $a=Scegli-Area 'Quale area (numero)'
  if($a -in 'svizzera','italia-nord'){Write-Host 'Attenzione: ritagliata qui, questa mappa contiene le postazioni velox in Svizzera, vietate anche solo in memoria. Per quest''area usa la voce 2.' -ForegroundColor Yellow;return}
  $p=Pmtiles; $src=$null
  foreach($g in 0..6){$d=(Get-Date).ToUniversalTime().AddDays(-$g).ToString('yyyyMMdd');$u="https://build.protomaps.com/$d.pmtiles"
    try{$q=[Net.WebRequest]::Create($u);$q.Method='HEAD';$q.GetResponse().Close();$src=$u;break}catch{}}
  if(-not $src){throw 'Nessuna mappa mondiale raggiungibile'}
  $geo=Join-Path $DATI "$a.geojson"; Riprova {Invoke-WebRequest "https://raw.githubusercontent.com/$R/main/mappe/aree/$a.geojson" -OutFile $geo -UseBasicParsing}
  $out=Join-Path $DATI "$a-$d.pmtiles"
  $ErrorActionPreference='Continue'; & $p extract $src $out "--region=$geo" --maxzoom=15; $c=$LASTEXITCODE; $ErrorActionPreference='Stop'
  if($c -ne 0){throw 'Ritaglio non riuscito'}
  Write-Host "Fatto: $out" -ForegroundColor Green
}
function Carica-Mappa{
  $f=@(Get-ChildItem $DATI -Filter '*.pmtiles' | Where-Object {$_.Name -match '^[a-z-]+-\d{8}\.pmtiles$' -and $_.Name -notmatch '^(svizzera|italia-nord)-'})
  if($f.Count -eq 0){Write-Host 'Nessuna mappa ritagliata qui: usa prima la voce 3.';return}
  for($i=0;$i -lt $f.Count;$i++){Write-Host ('  {0}  {1}  {2:N0} MB' -f ($i+1),$f[$i].Name,($f[$i].Length/1e6))}
  $k=[int](Read-Host 'Quale file (numero)')-1; if($k -lt 0 -or $k -ge $f.Count){throw 'Scelta non valida'}
  $x=$f[$k]; if($x.Length -ge 2GB){throw 'File oltre 2 GiB: GitHub non lo accetta'}
  $id=$x.Name -replace '-\d{8}\.pmtiles$',''; $data=$x.Name -replace '^.*-(\d{8})\.pmtiles$','$1'
  $m=Indice; if(-not $m){throw 'Indice delle mappe non leggibile'}
  $b=New-Object byte[] 127; $s=[IO.File]::OpenRead($x.FullName); try{[void]$s.Read($b,0,127)}finally{$s.Close()}
  if([Text.Encoding]::ASCII.GetString($b,0,7) -ne 'PMTiles'){throw 'Non e'' un file PMTiles'}
  $q=@(102,106,110,114 | ForEach-Object {[math]::Round([BitConverter]::ToInt32($b,$_)/1e7,4)})
  $nome=(Aree).$id.nome; $vecchio=($m.mappe | Where-Object {$_.id -eq $id}).file
  $voce=[pscustomobject]@{id=$id;nome=$nome;file=$x.Name;data=$data;byte=$x.Length;sha256=(Get-FileHash $x.FullName -Algorithm SHA256).Hash.ToLower();zoom=[int]$b[101];riquadro=$q;url="https://github.com/$R/releases/download/mappe/$($x.Name)"}
  $l=@(); $messo=$false; foreach($o in $m.mappe){if($o.id -eq $id){$l+=$voce;$messo=$true}else{$l+=$o}}; if(-not $messo){$l+=$voce}
  $m.mappe=$l; $j=Join-Path $DATI 'mappe.json'
  [IO.File]::WriteAllText($j,($m | ConvertTo-Json -Depth 6),(New-Object Text.UTF8Encoding $false))
  Write-Host 'Carico...'; Gh release upload mappe $x.FullName -R $R --clobber; Gh release upload mappe $j -R $R --clobber
  if($vecchio -and $vecchio -ne $x.Name){Gh release delete-asset mappe $vecchio -R $R -y}
  Write-Host 'Mappa pubblicata.' -ForegroundColor Green
}
function Scarica-Mappa{
  $m=Indice; if(-not $m){throw 'Nessuna mappa pubblicata'}
  $l=@($m.mappe); for($i=0;$i -lt $l.Count;$i++){Write-Host ('  {0}  {1}  {2:N0} MB' -f ($i+1),$l[$i].nome,($l[$i].byte/1e6))}
  $k=[int](Read-Host 'Quale mappa (numero)')-1; if($k -lt 0 -or $k -ge $l.Count){throw 'Scelta non valida'}
  Gh release download mappe -R $R -p $l[$k].file -D $DATI --clobber
  $p=Join-Path $DATI $l[$k].file
  if((Get-FileHash $p -Algorithm SHA256).Hash.ToLower() -ne $l[$k].sha256){Remove-Item $p;throw 'Impronta non corretta: file eliminato'}
  Write-Host "Fatto: $p" -ForegroundColor Green; Write-Host 'Da chiavetta: copialo nella memoria interna della radio, cartella MiToS\mappe.'
}
function Pubblica{
  $v=Riprova {Invoke-RestMethod "https://raw.githubusercontent.com/$R/main/versione.json" -Headers @{'User-Agent'='mitos'}}
  Write-Host "Versione nella repo: $($v.nome), contenuti $($v.contenuti), app $($v.nativo)"
  if((Read-Host 'La radio la scarichera'' da sola. Pubblico? (s/n)') -notmatch '^[sS]'){Write-Host 'Annullato';return}
  Gh workflow run rilascio.yml -R $R -f "note=$(Read-Host 'Novita'' in una riga (facoltativo)')"
  Write-Host 'Avviato: circa 5 minuti. Controlla con la voce Stato.' -ForegroundColor Green
}
function Firma{
  $d=$null; foreach($c in 'C:\Plancia_ADB\firma',(Join-Path $QUI 'firma'),$QUI){if(Test-Path (Join-Path $c 'mitos.p12')){$d=$c;break}}
  if(-not $d){throw 'Non trovo mitos.p12 in C:\Plancia_ADB\firma'}
  Write-Host "Chiave: $d"; Write-Host 'La copio nei segreti della repo: servono a GitHub per firmare le versioni, nessuno puo'' rileggerli.'
  if((Read-Host 'Procedo? (s/n)') -notmatch '^[sS]'){Write-Host 'Annullato';return}
  Gh secret set CHIAVE_P12 -R $R --body ([Convert]::ToBase64String([IO.File]::ReadAllBytes((Join-Path $d 'mitos.p12'))))
  Gh secret set CHIAVE_PASSWORD -R $R --body ([IO.File]::ReadAllText((Join-Path $d 'password.txt')).Trim())
  Write-Host 'Firma pronta. Conserva una copia della cartella firma altrove: senza, gli aggiornamenti dell''app non si installano piu''.' -ForegroundColor Green
}
function Scarica-Apk{
  Gh release download -R $R -p '*-con-Veneto.apk' -D $DATI --clobber
  Write-Host "Fatto: cartella $DATI" -ForegroundColor Green
}
if($env:MITOS_SOLO_CONTROLLO){Write-Host 'Script leggibile';return}
try{Prepara}catch{Write-Host ('Errore: '+$_.Exception.Message) -ForegroundColor Red;return}
while($true){
  Write-Host ''; Write-Host "MiToS, repository $R" -ForegroundColor Cyan
  Write-Host '  1  Stato: versioni, mappe, lavorazioni'
  Write-Host '  2  Aggiorna le mappe su GitHub (consigliato)'
  Write-Host '  3  Ritaglia una mappa su questo PC'
  Write-Host '  4  Carica su GitHub una mappa ritagliata qui'
  Write-Host '  5  Scarica una mappa pronta'
  Write-Host '  6  Pubblica la versione nuova di MiToS'
  Write-Host '  7  Prepara la firma (una volta sola)'
  Write-Host '  8  Scarica l''APK completo'
  Write-Host '  0  Esci'
  $s=Read-Host 'Scelta'
  try{ switch($s){'1'{Stato}'2'{Mappe-Cloud}'3'{Mappa-Locale}'4'{Carica-Mappa}'5'{Scarica-Mappa}'6'{Pubblica}'7'{Firma}'8'{Scarica-Apk}'0'{return}default{Write-Host 'Scelta non valida'}} }
  catch{ Write-Host ('Errore: '+$_.Exception.Message) -ForegroundColor Red }
}

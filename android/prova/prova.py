"""Collaudo su emulatore: installa, guida la WebView via DevTools, cattura schermate.
Uso: prova.py CARTELLA_APK CARTELLA_ESITO LIVELLO_API"""
import math, json, os, re, subprocess, sys, threading, time, urllib.request
import websocket  # websocket-client

APK, OUT, API = sys.argv[1], sys.argv[2], int(sys.argv[3])
P = "it.mitos.auto"
NATIVO = json.load(open("versione.json"))["nativo"]
os.makedirs(OUT, exist_ok=True)
esiti = []
MODERNO = API >= 30  # la WebView delle immagini vecchie non capisce la pagina: lì si prova solo la parte nativa


def sh(c, t=120, bene=True):
    r = subprocess.run(c, shell=True, capture_output=True, text=True, timeout=t)
    if r.returncode and bene:
        print("  !", c, r.stdout[-400:], r.stderr[-400:])
    return (r.stdout + r.stderr).strip()


def adb(c, **k): return sh("adb " + c, **k)
def shell(c, **k): return adb("shell " + json.dumps(c), **k)


def ok(nome, vero, extra=""):
    esiti.append(bool(vero)); print(("OK      " if vero else "ERRORE  ") + nome, extra, flush=True)


def foto(n):
    with open(f"{OUT}/{API}-{n}.png", "wb") as f:
        f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)


def motivo():
    """Se il collaudo si interrompe, dice perché l'app si è chiusa."""
    print(shell(f"dumpsys activity exit-info {P} | head -30", bene=False)); print(adb("logcat -b crash -d -t 80", bene=False), flush=True)


def attendi(f, t=30, passo=.5):
    fine = time.time() + t
    while time.time() < fine:
        try:
            v = f()
            if v: return v
        except Exception:
            pass
        time.sleep(passo)
    return None


def js(expr, t=15):
    """Valuta nella pagina davanti."""
    pid = (shell(f"pidof {P}", bene=False).split() or [None])[0]
    if not pid: raise RuntimeError("MiToS non è in esecuzione")
    adb(f"forward tcp:9333 localabstract:webview_devtools_remote_{pid}")
    pag = [p for p in json.load(urllib.request.urlopen("http://127.0.0.1:9333/json", timeout=5)) if "mitos.invalid" in p.get("url", "")]
    w = websocket.create_connection(pag[0]["webSocketDebuggerUrl"], timeout=t, suppress_origin=True)
    try:
        w.send(json.dumps({"id": 1, "method": "Runtime.evaluate", "params": {"expression": f"Promise.resolve((0,eval)({json.dumps(expr)}))", "returnByValue": True, "awaitPromise": True}}))
        while True:
            r = json.loads(w.recv())
            if r.get("id") == 1:
                if "error" in r: raise RuntimeError(str(r["error"]))
                q = r["result"]
                if "exceptionDetails" in q: raise RuntimeError(json.dumps(q["exceptionDetails"])[:500])
                return q["result"].get("value")
    finally:
        w.close()


def nat(f, *a):
    v = js(f"MiToSNativo.{f}({','.join(json.dumps(x) for x in a)})")
    try: return json.loads(v)
    except (TypeError, ValueError): return v


def segnale(mod, cod, v, s=""): shell(f"am broadcast -n com.syu.ms/app.Cambia --ei mod {mod} --ei cod {cod} --ei v {v}" + (f" --es s {s}" if s else ""))
segno = 0
def nuove():
    """Righe del finto com.syu.ms dopo l'ultimo segno: svuotare il registro di Android non è affidabile."""
    l = adb("logcat -d -s FintoSyu").splitlines(); k = [i for i, r in enumerate(l) if f"SEGNO {segno}." in r]
    return l[k[-1] + 1:] if k else l
def pulito():
    global segno
    time.sleep(.5); segno += 1; shell(f"log -t FintoSyu 'SEGNO {segno}.'"); attendi(lambda: any(f"SEGNO {segno}." in r for r in adb("logcat -d -s FintoSyu").splitlines()), 5)
def comandi(m): return [r for r in nuove() if f"COMANDO {m}." in r]


def tocca_testo(modello):
    shell("uiautomator dump /sdcard/u.xml"); x = shell("cat /sdcard/u.xml")
    m = re.search(r'text="(?:' + modello + r')"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', x)
    if not m: return False
    a = list(map(int, m.groups())); shell(f"input tap {(a[0]+a[2])//2} {(a[1]+a[3])//2}"); return True


def avvia():
    # senza -W: se Android sta ancora chiudendo l'app precedente, l'attesa non finirebbe più
    for _ in range(3):
        shell(f"am start -n {P}/.MainActivity")
        if attendi(lambda: js("typeof MiToSNativo") == "object", 25): break
    return attendi(lambda: js("typeof MiToSNativo") == "object", 60)


def pubblica(cn, an, contenuti, apk, nome):
    """Mette un aggiornamento finto nella release di prova."""
    env = {**os.environ, "CN": str(cn), "AN": str(an), "NOME": nome}
    base = "https://github.com/Rotolino37/MiToS/releases/download/prova"
    with open(f"{APK}/aggiornamento.json", "w") as f:
        subprocess.run(["android/indice.sh", contenuti, apk, base], check=True, stdout=f, env=env)
    for t in range(3):
        if subprocess.run(["gh", "release", "upload", "prova", contenuti, apk, f"{APK}/aggiornamento.json", "--clobber"]).returncode == 0: break
        time.sleep(5)
    attendi(lambda: json.load(urllib.request.urlopen(base + f"/aggiornamento.json?t={time.time()}"))["contenuti"]["n"] == cn, 60, 3)


sys.excepthook = lambda a, b, c: (sys.__excepthook__(a, b, c), motivo())


# ---------- preparazione ----------
adb("wait-for-device")
shell("wm size 1280x720"); shell("wm density 160"); shell("settings put system font_scale 1.25")
shell("settings put secure immersive_mode_confirmations confirmed"); shell("svc power stayon true")
print("Android", shell("getprop ro.build.version.release"), "WebView", re.findall(r"Current WebView package.*", shell("dumpsys webviewupdate"))[:1])
sic = "--bypass-low-target-sdk-block " if API >= 34 else ""
print(adb(f"install {sic}{APK}/finto.apk"), adb(f"install {sic}{APK}/finta_radio.apk"), adb(f"install {sic}{APK}/finto_carlink.apk"), adb(f"install {sic}{APK}/prova1.apk"))
segnale(7, 1, 0)
shell(f"am start -W -n {P}/.MainActivity"); time.sleep(4)
ok("chiede posizione e memoria", "ermission" in shell("dumpsys activity top | grep -i 'ACTIVITY.*ermission'") or "GrantPermissions" in shell("dumpsys activity activities"))
foto("permessi")
shell(f"am force-stop {P}")
for p in ("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE"): shell(f"pm grant {P} android.permission.{p}")

# come sulla radio: può coprire lo schermo. Su Android recente serve anche a tornare davanti da solo
shell(f"appops set {P} SYSTEM_ALERT_WINDOW allow")
# MiToS può fare da launcher: per ora resta quello di Android, così il tasto Home porta davvero a un'altra app
altro = [x.strip() for x in shell("cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME").splitlines() if "/" in x and P not in x and "settings" not in x]
print("launcher di Android:", altro, shell(f"cmd package set-home-activity {altro[0]}"))

# ---------- avvio e mappa ----------
ok("avvio", avvia())
if MODERNO: time.sleep(2); tocca_testo('OK')  # avviso di Android 14 per le app nate per versioni vecchie
ok("mappa copiata nella memoria interna", attendi(lambda: any(m["id"] == "veneto" for m in nat("mappe")["locali"]), 60), shell("ls -l /sdcard/MiToS/mappe"))
ok("strade aperte", attendi(lambda: len(nat("strade")["l"]) == 1, 60), str(nat("strade"))[:200])
def chiedi(ev, f, *a): return js(f"new Promise(function(r){{var o=window.nat;window.nat=function(e,d){{if(e==='{ev}'&&!d.altri){{window.nat=o;r(JSON.stringify(d))}}else if(o)o(e,d)}};MiToSNativo.{f}({','.join(json.dumps(x) for x in a)})}})", 40)
r = json.loads(chiedi("trovati", "cerca", 9001, "via roma 12", 71673524, 47935280, 5)); ok("ricerca senza rete", r["l"] and "Via Roma" in r["l"][0]["n"], str(r)[:200])
r = json.loads(chiedi("trovati", "cerca", 9003, "via rmoa 12 treviso", 71673524, 47935280, 5)); ok("ricerca con un errore di battitura", r["l"] and "Roma" in r["l"][0]["n"] and r["l"][0]["c"] == "Treviso", str(r)[:200])
r = json.loads(chiedi("trovati", "cerca", 9004, "v.le monfenera 9999 tv", 71673524, 47935280, 5)); ok("civico che non esiste: resta la via", r["l"] and r["l"][0].get("nc") == "9999", str(r)[:200])
r = json.loads(chiedi("trovati", "cerca", 9005, "via roma n. 10 int. 3 treviso", 71673524, 47935280, 5)); ok("numero e interno scritti per esteso", r["l"] and r["l"][0]["n"] == "Via Roma 10", str(r)[:200])
tempi = {}
for m in ("safe", "fast", "short"):
    r = json.loads(chiedi("percorsi", "percorsi", 9006, '[71673524,47935280,71414227,47990703,"Via Roma 12"]', -1, m, False, False, False, False)); ok("tipo di percorso " + m, r["l"] and r["l"][0]["modo"] == m and len({q["modo"] for q in r["l"]}) == len(r["l"]) and "pari" in r["l"][0], f'{[(q["modo"], q["pari"], round(q["m"] / 1000), round(q["s"] / 60)) for q in r["l"]]} {r["ms"]} ms')
    tempi[m] = r["l"][0]["s"] if r["l"] else 0
    if m == "safe": oltre = r["l"][0].get("piu", 0) if r["l"] else -1
ok("il più sicuro dura al massimo il 50% in più", 0 < tempi["safe"] <= max(tempi["fast"] * 1.5, tempi["fast"] + 180) + 2, str(tempi))
ok("oltre il 20% in più lo dice", oltre == (round((tempi["safe"] / tempi["fast"] - 1) * 100) if tempi["safe"] > max(tempi["fast"] * 1.2, tempi["fast"] + 60) else 0), f"{oltre} {tempi}")
r = json.loads(chiedi("percorsi", "percorsi", 9002, "[71673524,47935280,71414227,47990703]", -1, "fast", False, False, False, False)); ok("percorso Treviso-Vicenza senza rete", r["l"] and 60000 < r["l"][0]["m"] < 100000, f'{len(r["l"])} proposte, {r["l"][0]["m"]/1000:.0f} km, {r["ms"]} ms' if r["l"] else str(r))
r = nat("strada", 71674446, 47930561, -1, 0); ok("strada e limite", r and "Roma" in r["nm"], str(r)[:160])
ok("lettura della mappa a pezzi", js("fetch('/mappe/'+JSON.parse(MiToSNativo.mappe()).locali[0].file+'?da=0&n=7').then(r=>r.text())") == "PMTiles")
ok("percorsi fuori cartella rifiutati", js("Promise.all(['/mappe/..%2F..%2Fx.pmtiles?da=0&n=5','/..%2F..%2Fshared_prefs%2Fcontenuti.xml'].map(u=>fetch(u).then(r=>r.status))).then(s=>s.join())") == "404,404")
if MODERNO:
    time.sleep(5); foto("home")
    ok("pagina senza errori", js("NAT&&!DEMO&&LOGS.filter(l=>l.lv==='E').length===0"), js("LOGS.filter(l=>l.lv==='E').map(l=>l.msg).join(' | ')"))
    ok("caratteri non ingranditi dal sistema", js("getComputedStyle(document.querySelector('#date')).fontSize") == "24px")

# ---------- segnali dell'auto ----------
ok("collegato a com.syu.ms", attendi(lambda: nat("segnali")["stato"] == "Collegato", 20), str(nat("segnali")))
segnale(7, 1, 1); segnale(7, 5, 1); segnale(0, 12, 1); segnale(7, 100, 64)
v = attendi(lambda: (lambda x: x if len(x) >= 4 and x.get("canbus.100") == [64] else None)(nat("segnali")["valori"]), 10)
ok("porta, bagagliaio, retromarcia, autonomia ricevuti", v and v["canbus.1"] == [1] and v["main.12"] == [1], str(v))
if MODERNO:
    ok("porte nella pagina", attendi(lambda: js("S.doors.l&&S.doors.trunk"), 8)); time.sleep(2); foto("porte")
ok("comandi al CANbus rifiutati", nat("comando", 7, 111, "[1]", "") is False and nat("comando", 0, 40, "[1]", "") is False and not comandi(7))
nat("comando", 1, 13, "[1,9830]", ""); ok("comando alla radio FM", attendi(lambda: any("1.13 [1, 9830]" in r for r in comandi(1)), 6))
segnale(2, 7, 0, "Telefono"); segnale(2, 9, 2)
if MODERNO:
    ok("telefono collegato nella pagina", attendi(lambda: js("S.bt&&btName()") == "Telefono", 8))
    ok("CarPlay non parte da solo", (segnale(0, 166, 1), attendi(lambda: any("0.166 [0]" in r for r in comandi(0)), 8))[1])
    segnale(2, 8, 0, "Prova_0000000100"); segnale(2, 9, 4); ok("chiamata in arrivo con la maschera di MiToS", attendi(lambda: js("!document.querySelector('#call').hidden&&document.querySelector('#cName').textContent") == "Prova", 8)); foto("chiamata")
    js("document.querySelector('#cActs [data-c=ans]').click()"); ok("risposta inviata", attendi(lambda: any(" 2.9 " in r for r in comandi(2)), 6))
    segnale(2, 9, 2); ok("chiamata chiusa", attendi(lambda: js("document.querySelector('#call').hidden"), 8))
ok("numeri di telefono fuori dal registro e dallo stato", "0000000100" not in shell("cat /sdcard/MiToS/log/*.log") and "0000000100" not in str(nat("info")))
segnale(7, 1, 0); segnale(7, 5, 0); segnale(0, 12, 0)

# ---------- audio: radio in MiToS e in sottofondo ----------
ultimo = lambda m: (comandi(m) or [""])[-1]
finte = lambda t: [r for r in nuove() if "RADIO " + t in r]
pulito(); nat("comando", 0, 0, "[1]", ""); js("MiToSNativo.radioPronta()")
davanti0 = lambda: shell("dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity'")
ok("schermata della radio aperta e MiToS di nuovo davanti", attendi(lambda: finte("schermata"), 10) and (time.sleep(3) or attendi(lambda: P in davanti0(), 10)), str(finte("")))
pulito(); js("MiToSNativo.radioPronta()"); time.sleep(3); ok("la seconda volta non si riapre", not finte("schermata"), str(finte("")))
shell("am start -a android.settings.SETTINGS"); time.sleep(3); pulito(); segnale(0, 0, 0)
ok("radio ripresa con un'altra app davanti", attendi(lambda: "0.0 [1]" in ultimo(0), 8), ultimo(0)[-60:])
pulito(); segnale(0, 0, 10); time.sleep(4); ok("un'app con audio proprio non viene disturbata", not comandi(0))
pulito(); ok("ritorno", avvia()); ok("al ritorno la radio riprende", attendi(lambda: any("0.0 [1]" in r for r in comandi(0)), 10), ultimo(0)[-60:])
time.sleep(1); pulito(); nat("apri", "com.syu.carlink"); time.sleep(2); MODERNO and tocca_testo("OK"); ok("CarPlay ferma la radio", attendi(lambda: any("0.0 [0]" in r for r in comandi(0)), 8))
segnale(0, 0, 10); time.sleep(1); pulito(); segnale(0, 0, 0); time.sleep(4); ok("con CarPlay davanti nessun comando", not comandi(0), str(comandi(0))); avvia()
nat("comando", 0, 0, "[0]", ""); pulito(); segnale(0, 0, 0); time.sleep(4); ok("spenta a mano resta spenta", not [r for r in comandi(0) if "0.0 [1]" in r])
pulito(); segnale(4, 2, 12); segnale(4, 2, 13); segnale(4, 25, 1); ok("finestra originale del volume nascosta", attendi(lambda: any("4.0 [-7]" in r for r in comandi(4)), 8))
# cursore di MiToS sopra le altre app: 640x88, in alto al centro. Con Car Link finto: le Impostazioni di Android recente nascondono ogni finestra sovrapposta
cursore = lambda: "MiToS volume" in shell("dumpsys window windows")
time.sleep(2.5); shell("am start -n com.syu.carlink/.Finta"); time.sleep(3); pulito(); segnale(4, 2, 14); ok("cursore del volume sopra un'altra app", attendi(cursore, 8, .2)); time.sleep(3); segnale(4, 2, 16); attendi(cursore, 8, .1); foto("volume-sopra")
time.sleep(3)
# il cursore resta 2,5 secondi: su un emulatore lento il tocco può arrivare quando è già sparito
comandato = lambda: any(re.search(r"4\.0 \[\d+\]", r) for r in comandi(4))
for n in (17, 18, 19):
    segnale(4, 2, n); attendi(cursore, 8, .1); shell("input tap 600 56")
    if attendi(comandato, 4): break
ok("e comanda il volume", comandato(), f"volume {n} " + str(comandi(4))[-160:])
ok("e poi sparisce", attendi(lambda: not cursore(), 10))
pulito(); segnale(4, 25, 0); segnale(4, 25, 1); ok("finestra originale nascosta anche lì", attendi(lambda: any("4.0 [-7]" in r for r in comandi(4)), 8)); time.sleep(4)
segnale(0, 0, 10); segnale(4, 2, 20); time.sleep(.6); ok("nessun cursore al cambio di sorgente", not cursore()); avvia(); time.sleep(1); ok("con MiToS davanti nessun cursore sopra", not cursore())
if MODERNO:
    time.sleep(3); segnale(0, 0, 1); segnale(4, 2, 21); time.sleep(1); ok("nemmeno nella pagina", js("document.querySelector('#vol').hidden&&VOL.v===21"), js("JSON.stringify([VOL.v,VOL.src])")); nat("comando", 0, 0, "[0]", ""); time.sleep(3)
ok("proprietà di sistema fuori dalla portata della pagina", nat("comando", 0, 161, "", '["a","b"]') is False)
if MODERNO:
    segnale(4, 2, 15); ok("volume con la maschera di MiToS", attendi(lambda: js("!document.querySelector('#vol').hidden&&VOL.v===15"), 6)); foto("volume")
    ok("nessuna app riaperta all'accensione", (segnale(0, 165, 1), attendi(lambda: any("0.165 [0]" in r for r in comandi(0)), 10))[1])
    segnale(2, 9, 5); attendi(lambda: js("!!document.querySelector('#cActs [data-c=mute]')"), 8); js("document.querySelector('#cActs [data-c=mute]').click()")
    ok("muto col comando giusto", attendi(lambda: any(" 2.42 " in r for r in comandi(2)), 6)); segnale(2, 42, 1)
    ok("muto confermato dalla radio", attendi(lambda: js("document.querySelector('#cActs [data-c=mute]').getAttribute('aria-pressed')") == "true", 6)); segnale(2, 42, 0); segnale(2, 9, 2)

# ---------- microfono ----------
pulito(); js("MiToSNativo.microfonoLivello(9)"); js("MiToSNativo.microfonoLivello(4)"); time.sleep(1); js("MiToSNativo.microfonoLivello(3)"); ok("livello del microfono, 3 al massimo", attendi(lambda: any("0.161 null [persist.audio.mic.senstivity, 3]" in r for r in comandi(0)), 6) and not any(re.search("senstivity, [49]", r) for r in comandi(0)), str(comandi(0))[-200:])

# ---------- Bluetooth: ricollegamento da solo ----------
rico = lambda: [r for r in comandi(2) if "2.24 " in r and "AA:BB:CC:DD:EE:0F" in r]
segnale(0, 50, 1); segnale(2, 6, 0, "AA:BB:CC:DD:EE:0F"); segnale(2, 7, 0, "Telefono"); segnale(2, 9, 2); time.sleep(1); nat("comando", 0, 0, "[3]", ""); segnale(2, 13, 1); time.sleep(1)
shell("am start -a android.settings.SETTINGS"); time.sleep(2); pulito(); segnale(2, 9, 0); ok("telefono perso: ricollegato da solo, anche con un'altra app davanti", attendi(rico, 40), str(comandi(2))[-200:])
pulito(); segnale(2, 9, 2); ok("e la musica riprende", attendi(lambda: any("2.27 " in r for r in comandi(2)), 12), str(comandi(2))[-200:]); time.sleep(1); pulito(); time.sleep(12); ok("collegato: nessun altro tentativo", not rico()); avvia()
if MODERNO:
    segnale(2, 5, 0, "Altro_11:22:33:44:55:66"); segnale(2, 9, 0); js("tab='dev';go('phone')"); ok("telefoni abbinati con indirizzo separato da due punti", attendi(lambda: js("[...document.querySelectorAll('[data-bt2=col]')].map(b=>b.dataset.mc).sort().join()") == "112233445566,AABBCCDDEE0F", 8), js("JSON.stringify(BTS.pairs)")); foto("dispositivi")
    pulito(); js("document.querySelector('[data-bt2=col][data-mc=\"112233445566\"]').click()"); ok("collega con l'indirizzo della radio", attendi(lambda: any("[11:22:33:44:55:66]" in r for r in comandi(2)), 6)); js("go('home')"); segnale(2, 9, 2); time.sleep(1)
nat("comando", 2, 13, "[1]", ""); time.sleep(1); pulito(); segnale(2, 9, 0); time.sleep(14); ok("scollegato a mano: resta scollegato", not rico(), str(rico())[-160:])
segnale(2, 9, 2); time.sleep(1); nat("ricollega", False); pulito(); segnale(2, 9, 0); time.sleep(12); ok("ricollegamento spento: nessun tentativo", not rico()); nat("ricollega", True); segnale(2, 9, 2); nat("comando", 0, 0, "[0]", "")
# all'accensione la radio dice "Bluetooth spento" per un attimo: i tentativi devono ripartire, anche con un'altra app davanti
segnale(2, 31, 1); shell("am start -a android.settings.SETTINGS"); time.sleep(2); segnale(2, 9, 0); segnale(2, 31, 0); pulito(); time.sleep(12); ok("Bluetooth spento: nessun tentativo", not rico()); segnale(2, 31, 1); ok("Bluetooth riacceso: ricollegato da solo", attendi(rico, 32), str(comandi(2))[-200:])
cplink = lambda n: shell(f"su 0 setprop sys.carlink.type {n}")
segnale(2, 9, 2); time.sleep(1); cplink(1)
if shell("getprop sys.carlink.type") == "1":
    pulito(); segnale(2, 9, 0); time.sleep(26); ok("con CarPlay attivo nessun tentativo", not rico(), str(rico())[-160:]); cplink(0); ok("dopo CarPlay ci riprova", attendi(rico, 45), str(comandi(2))[-200:])
else: ok("proprietà di Car Link simulata", False)
segnale(2, 9, 2); avvia()
# musica messa in pausa poco dopo l'accensione: una caduta del Bluetooth non la fa ripartire
segnale(0, 50, 1); time.sleep(1); nat("comando", 0, 0, "[3]", ""); segnale(2, 13, 1); time.sleep(1); segnale(0, 50, 0); time.sleep(6); segnale(0, 0, 0); segnale(0, 50, 1); segnale(2, 9, 2); segnale(0, 0, 3); segnale(2, 13, 1); time.sleep(2); segnale(2, 13, 0); time.sleep(8)
pulito(); segnale(2, 9, 0); time.sleep(1); segnale(2, 9, 2); time.sleep(8); ok("in pausa dopo l'accensione: resta in pausa", not any("2.27 " in r for r in comandi(2)), str(comandi(2))[-200:]); nat("comando", 0, 0, "[0]", ""); avvia()

# ---------- tasto dell'assistente e Siri ----------
tasti = lambda: len(re.findall(r"\[Tasti\] main\.133 = 576", (js("MiToSNativo.info()"), shell("cat /sdcard/MiToS/log/*.log"))[1]))
time.sleep(3); n0 = tasti(); segnale(0, 133, 576); time.sleep(2); segnale(0, 133, 576); ok("tasto al volante ricevuto a ogni pressione", attendi(lambda: tasti() == n0 + 2, 12, 1), f"{n0} {tasti()}")
shell("am start -a android.settings.SETTINGS"); time.sleep(2); avvia(); time.sleep(4); ok("tornando in MiToS il tasto non si ripete", tasti() == n0 + 2, f"{n0} {tasti()}")
ok("Siri senza telefono: motivo chiaro, nessun errore", bool(js("MiToSNativo.siri()")) and shell(f"pidof {P}") != "", js("MiToSNativo.siri()")); ok("lato dell'audio non noto", js("MiToSNativo.audioChiamata()") in (-1, 0))
if MODERNO:
    js("sub='tvol';go('set','tel');sub='tvol';setPane()"); time.sleep(2.5); segnale(0, 133, 576); segnale(0, 77, 5); ok("prova tasti al volante", attendi(lambda: js("TASTI.map(q=>q.d.da+' '+q.d.n).sort().join()") == "main.133 576,main.77 5", 8), js("JSON.stringify(TASTI)")); foto("tasti"); js("go('home')")
    segnale(2, 9, 5); attendi(lambda: js("!!document.querySelector('#cActs [data-c=cell]')"), 8); js("document.querySelector('#cActs [data-c=cell]').click()"); time.sleep(1); foto("audio-chiamata"); pulito(); js("document.querySelector('#cAud [data-au=\"0\"]').click()")
    ok("audio della chiamata spostato", attendi(lambda: any("2.14 [2]" in r for r in comandi(2)), 6), str(comandi(2))[-160:]); segnale(2, 9, 2)

# ---------- bilanciamento, loudness, preimpostazioni ----------
ok("valori fuori scala rifiutati", not any(nat("comando", 4, c, v, "") for c, v in ((2, "[9]"), (3, "[17,8]"), (3, "[8]"), (5, "[2]"), (4, "[1]"), (6, "[1,1]"))))
pulito(); nat("comando", 4, 2, "[3]", ""); nat("comando", 4, 3, "[6,9]", ""); nat("comando", 4, 5, "[1]", "")
ok("preimpostazione, bilanciamento e loudness", attendi(lambda: (lambda x: x.get("sound.10") == [3] and x.get("sound.8") == [6, 9] and x.get("sound.11") == [1])(nat("segnali")["valori"]), 8), str(comandi(4)))
if MODERNO:
    js("go('set','aud')"); time.sleep(1); js("document.querySelector('[data-ne=\"chip:2\"]').click()")
    ok("confermato nella pagina", attendi(lambda: js("SUO.ok[10]===1&&SUO[10][0]===2"), 6)); js("document.querySelector('#sPane').scrollTop=9999"); foto("audio-chip"); js("go('home')")

# ---------- contatti preferiti e app nascoste ----------
if MODERNO:
    segnale(2, 6, 0, "AABBCCDDEEFF"); segnale(2, 22, 0, "Uno_0000000200"); segnale(2, 22, 0, "Due_0000000300"); attendi(lambda: js("BK.length===2"), 8)
    js("tab='book';go('phone');bkL='U';phonePane();document.querySelector('[data-fav=\"0000000200\"]').click()"); ok("preferito salvato per il telefono", js("JSON.stringify(store.get('telfav'))") == '{"AABBCCDDEEFF":[["Uno","0000000200"]]}'); foto("rubrica")
    js("document.querySelector('[data-cerca=\"1\"]').click();for(const k of 'du')document.querySelector('#bkk [data-k='+k+']').click()"); ok("ricerca in rubrica", js("[...document.querySelectorAll('#bkr .row b,#bkr .row .g>span:first-child')].map(e=>e.textContent).join()") == "Due" and js("num") == "", js("document.querySelector('#bkr').textContent")); foto("rubrica-cerca")
    js("nscSet('com.android.settings',true);nscSet('tool:fuel',true)"); time.sleep(8); shell(f"am force-stop {P}"); segnale(2, 22, 0, ""); avvia(); attendi(lambda: js("!introAttiva()&&document.querySelector('#off').hidden"), 40)
    ok("preferito presente dopo un riavvio", attendi(lambda: js("tab='fav',go('phone'),fav().map(q=>q[0]).join()") == "Uno", 10)); foto("preferiti")
    js("go('apps')"); time.sleep(1); ok("app nascoste anche dopo un riavvio", js("!document.querySelector('[data-mio=\"tool:fuel\"]')&&!!document.querySelector('[data-mio=\"go:set\"]')")); foto("app"); js("NSC.clear();store.set('appno',[]);go('home')")
    ok("preferiti fuori dal registro", "0000000200" not in shell("cat /sdcard/MiToS/log/*.log"))

# ---------- rubrica e ultime chiamate salvate, chiamata sopra le altre app ----------
avvia(); nomi = lambda: [q[0] for q in nat("rubrica")]
segnale(2, 9, 0); segnale(2, 7, 0, "Prova"); segnale(2, 6, 0, "AABBCCDDEE11"); segnale(2, 9, 2); nat("comando", 2, 26, "", "")
segnale(2, 29, 2); segnale(2, 22, 0, "Uno_0000000200"); segnale(2, 22, 0, "Due_0000000300"); segnale(2, 22, 0, "Tre_0000000400"); segnale(2, 29, 1); ok("rubrica scaricata", attendi(lambda: nomi() == ["Due", "Tre", "Uno"], 8), str(nomi())); time.sleep(4)
nat("comando", 2, 26, "", ""); segnale(2, 29, 2); segnale(2, 22, 0, "Uno_0000000200"); segnale(2, 22, 0, "Tre_0000000400"); segnale(2, 29, 1); ok("contatto cancellato sul telefono: tolto anche qui", attendi(lambda: nomi() == ["Tre", "Uno"], 10), str(nomi()))
segnale(2, 29, 2); segnale(2, 22, 0, "Uno_0000000200"); segnale(2, 29, 1); time.sleep(5); ok("scaricamento non chiesto o a metà: non si toglie nulla", nomi() == ["Tre", "Uno"], str(nomi()))
segnale(2, 9, 0); time.sleep(1); ok("telefono scollegato: contatti non visibili", nomi() == []); segnale(2, 9, 2); ok("ricollegato: subito quelli salvati", attendi(lambda: nomi() == ["Tre", "Uno"], 3), str(nomi()))
segnale(2, 9, 0); segnale(2, 6, 0, "AABBCCDDEE22"); segnale(2, 9, 2); ok("stesso telefono con un altro indirizzo: eredita la rubrica", attendi(lambda: nomi() == ["Tre", "Uno"], 5), str(nomi()))
if MODERNO:
    segnale(2, 22, 0, "Uno_0000000200"); attendi(lambda: js("BK.length===2"), 8); js("store.set('telfav',Object.assign(store.get('telfav',{}),{[BTS.mac]:[['Uno','0000000200'],['Tre','0000000400']]}));bknFai();document.querySelector('#launch [data-go=phone]').click()"); ok("Telefono si apre su Chiamate", js("tab") == "log")
    js("go('home');document.querySelector('#player .tt').click()"); ok("titolo della canzone: In riproduzione", js("S.view+tab") == "phonenow")
    pulito(); js("tab='fav';phonePane();document.querySelector('.fav [data-nc=\"0000000200\"]').click()"); ok("preferito: un tocco chiama", attendi(lambda: any("2.7 " in r and "0000000200" in r for r in comandi(2)), 6), str(comandi(2))[-160:])
    js("document.querySelector('.fav [data-fi=\"0\"]').dispatchEvent(new PointerEvent('pointerdown',{bubbles:true,clientX:5,clientY:5}))"); time.sleep(1.2); pulito(); js("document.querySelector('.fav [data-fi=\"0\"]').click()"); ok("preferito: la pressione lunga non chiama", js("favM") == 0 and not any("2.7 " in r for r in comandi(2)))
    foto("preferiti-sposta"); js("document.querySelector('[data-fm=\"1\"]').click()"); ok("preferito spostato", js("fav().map(q=>q[0]).join()") == "Tre,Uno"); js("document.querySelector('[data-fm=ok]').click()")
    segnale(2, 9, 0); segnale(2, 6, 0, "AABBCCDDEE33"); segnale(2, 9, 2); ok("e i preferiti passano al nuovo indirizzo", attendi(lambda: js("BTS.mac+fav().map(q=>q[0]).join()") == "AABBCCDDEE33Tre,Uno", 6), js("BTS.mac+JSON.stringify(store.get('telnomi'))"))
    js("go('tool',null,'eq')"); pulito(); js("document.querySelector('[data-eq=\"pos:5,7\"]').click();document.querySelector('[data-eq=\"p:1\"]').click()"); ok("equalizzatore: bilanciamento e stile", attendi(lambda: any("4.3 [5, 7]" in r for r in comandi(4)) and any("4.1 [0, 15]" in r for r in comandi(4)) and any("4.1 [1, 10]" in r for r in comandi(4)), 6), str(comandi(4))[-300:])
    js("store.set('eqstili',[['Mio',3,-2,1]]);toolPane()"); pulito(); js("document.querySelector('[data-eq=\"m:0\"]').click()"); ok("equalizzatore: stile salvato", attendi(lambda: any("4.1 [0, 13]" in r for r in comandi(4)) and any("4.1 [1, 8]" in r for r in comandi(4)), 6), str(comandi(4))[-300:]); time.sleep(1); foto("equalizzatore")
    js("go('tool',null,'fuel')"); time.sleep(.5); ok("consumi: colonna non stretta", js("document.querySelector('.fus').clientWidth") > 600); foto("consumi"); js("store.set('eqstili',[]);go('home')")
nat("chiamate", True); riquadro = lambda: "MiToS chiamata" in shell("dumpsys window windows")
def destro():
    """Tocca il tasto a destra del riquadro: l'emulatore 8.1 ha lo schermo più stretto della radio."""
    d = shell("dumpsys window windows"); i = [m.start() for m in re.finditer("Window #", d)] + [len(d)]
    for x, y in zip(i, i[1:]):
        if "MiToS chiamata" in d[x:y].split("\n")[0]: l, t, r, b = map(int, re.search(r"\b(?:mFrame|frame)=\[(-?\d+),(-?\d+)\]\[(\d+),(\d+)\]", d[x:y]).groups()); return shell(f"input tap {r - 104} {(t + b) // 2}")
time.sleep(1); shell("am start -n com.syu.carlink/.Finta"); time.sleep(3); pulito(); segnale(2, 8, 0, "Uno_0000000200"); segnale(2, 9, 4); ok("chiamata in arrivo sopra un'altra app", attendi(riquadro, 8, .2)); foto("chiamata-sopra")
destro(); ok("Rispondi", attendi(lambda: any("2.9 " in r for r in comandi(2)), 6), str(comandi(2))[-160:]); segnale(2, 9, 5); time.sleep(2); pulito(); segnale(4, 2, 9); ok("la finestra originale del volume si chiude a ogni variazione", attendi(lambda: any("4.0 [-7]" in r for r in comandi(4)), 6)); foto("chiamata-in-linea")
pulito(); destro(); ok("Riaggancia", attendi(lambda: any("2.10 " in r for r in comandi(2)), 6), str(comandi(2))[-160:]); segnale(2, 9, 2); ok("riquadro tolto a fine chiamata", attendi(lambda: not riquadro(), 6))
segnale(2, 8, 0, "Uno_0000000200"); segnale(2, 9, 4); attendi(riquadro, 8, .2); avvia(); ok("con MiToS davanti resta solo la pagina", attendi(lambda: not riquadro(), 6)); segnale(2, 9, 2); time.sleep(2)
n = len(nat("registroChiamate") or []); time.sleep(2); shell(f"am force-stop {P}"); avvia(); ok("ultime chiamate e rubrica ancora lì dopo un riavvio", n > 0 and len(nat("registroChiamate")) == n and attendi(lambda: "Uno" in nomi(), 10), f"{n} {nomi()}")
nat("svuotaChiamate"); nat("cancellaRubrica"); time.sleep(1); shell(f"am force-stop {P}"); avvia(); time.sleep(2); ok("cancellate su richiesta", not nat("registroChiamate") and "Tre" not in nomi(), str(nomi()))
ok("numeri fuori dal registro", "0000000200" not in shell("cat /sdcard/MiToS/log/*.log")); segnale(2, 9, 0); segnale(2, 9, 2)

# ---------- messaggio della barra: solo a com.syu.ms ----------
b = shell("dumpsys activity broadcasts | grep -A3 'com.android.ecar.send'")
if "act=com.android.ecar.send" in b: ok("messaggio ecar mai a tutti", all("pkg=com.syu.ms" in r for r in b.splitlines() if "act=com.android.ecar.send" in r), b[:300])

# ---------- chiamate che passano da CarPlay ----------
avvia(); time.sleep(1); segnale(0, 138, 0, "it.mitos.auto"); segnale(0, 159, 1); shell("am start -n com.syu.carlink/.Finta"); segnale(0, 138, 0, "com.syu.carlink")
ok("CarPlay respinto durante la chiamata", attendi(lambda: P in davanti0(), 12), davanti0()[:140])
if MODERNO: ok("chiamata con la maschera di MiToS", attendi(lambda: js("CPC.on&&!document.querySelector('#call').hidden"), 8)); foto("chiamata-carplay")
pulito(); nat("comando", 0, 133, "[6]", ""); ok("riaggancia passa da Car Link", attendi(lambda: any("0.133 [6]" in r for r in comandi(0)), 6) and nat("comando", 0, 133, "[3]", "") is False)
segnale(0, 159, 0); time.sleep(2); nat("apri", "com.syu.carlink"); time.sleep(1); MODERNO and tocca_testo("OK"); segnale(0, 138, 0, "com.syu.carlink"); time.sleep(9)
segnale(0, 159, 1); time.sleep(5); ok("dentro CarPlay la chiamata resta lì", "com.syu.carlink" in davanti0(), davanti0()[:140]); segnale(0, 159, 0); time.sleep(1); avvia()

# Car Link finto è magenta: si scatta di continuo mentre arriva la chiamata e nessuna immagine deve avere quel colore
def scatti(n):
    f = []
    for k in range(n):
        if os.path.exists("/tmp/c.raw"): os.remove("/tmp/c.raw")
        subprocess.run(["adb", "pull", f"/sdcard/c{k}.raw", "/tmp/c.raw"], capture_output=True); d = open("/tmp/c.raw", "rb").read(); f.append(round(d.count(b"\xff\x00\xff") * 4 / len(d), 2))
    return f
def chiamata(n=14):
    b = "am broadcast -n com.syu.ms/app.Cambia --ei mod 0 --ei cod"
    shell(f"{b} 159 --ei v 1 >/dev/null; (am start -n com.syu.carlink/.Finta; {b} 138 --ei v 0 --es s com.syu.carlink) >/dev/null 2>&1 & {'; '.join(f'screencap /sdcard/c{k}.raw' for k in range(n))}; wait")
    return scatti(n)
shell("am start -n com.syu.carlink/.Finta"); time.sleep(2); shell("screencap /sdcard/c0.raw"); foto("carplay-finto"); f = scatti(1); d = open("/tmp/c.raw", "rb").read(); ok("il colore di CarPlay si riconosce", f[0] > .3, f"{f} {len(d)} {d[:16].hex()} {d[2000000:2000008].hex()} {davanti0()[:140]}"); segnale(0, 138, 0, "com.syu.carlink"); time.sleep(1)
avvia(); segnale(0, 138, 0, P); time.sleep(2); reg = lambda: shell("cat /sdcard/MiToS/log/*.log")
f = chiamata(); ok("nessun lampo di CarPlay da MiToS", max(f) < .02 and attendi(lambda: P in davanti0(), 10), str(f)); time.sleep(3); foto("chiamata-senza-lampo")
js("MiToSNativo.info()"); segnale(0, 159, 0); time.sleep(2); avvia()
shell("am start -a android.settings.SETTINGS"); segnale(0, 138, 0, "com.android.settings"); time.sleep(3)
f = chiamata(); ok("nessun lampo di CarPlay da un'altra app", max(f) < .02 and attendi(lambda: P in davanti0(), 10), str(f)); segnale(0, 159, 0); time.sleep(3); avvia(); time.sleep(5)
ok("telo tolto alla fine", len(re.findall("Schermo coperto in", reg())) == len(re.findall("Schermo scoperto dopo", reg())) > 1, str(re.findall(r"Schermo (?:coperto|scoperto)[^\n]*", reg()))); shell("rm /sdcard/c*.raw")
segnale(0, 138, 0, P)

# ---------- viaggio ----------
segnale(7, 101, 71200); segnale(7, 104, 640); segnale(7, 102, 70); segnale(7, 99, 60); time.sleep(1); js("MiToSNativo.viaggioAvvia()")
for k in range(1, 6): segnale(7, 104, 640 + k); time.sleep(.4)
v = nat("viaggio"); ok("viaggio avviato e misurato", v["attivo"] and v["km"] == .5 and v["km0"] == 71200 and .025 < v["litri"] < .036, str(v)[:220])
shell("am start -a android.settings.SETTINGS"); time.sleep(2); segnale(7, 104, 700); time.sleep(1); shell(f"am force-stop {P}"); avvia(); time.sleep(2)
v = nat("viaggio"); ok("continua con un'altra app davanti e dopo un riavvio", v["attivo"] and v["km"] == 6, str(v)[:220])
segnale(7, 104, 3); time.sleep(1); js("MiToSNativo.viaggioFerma(1.8)"); v = nat("viaggio"); ok("viaggio fermato, azzeramento del viaggio A assorbito", not v["attivo"] and len(v["fatti"]) == 1 and v["fatti"][0]["km"] == 6.3 and v["fatti"][0]["prezzo"] == 1.8, str(v)[:260])

# ---------- file ----------
shell("mkdir -p '/sdcard/Prova MiToS'; printf 0123456789 > '/sdcard/Prova MiToS/a b.png'; echo x > '/sdcard/Prova MiToS/via.txt'")
rad = nat("cartella", "")["voci"]; el = nat("cartella", rad[0]["p"] + "/Prova MiToS"); ok("cartelle e file", [q["n"] for q in el["voci"]] == ["a b.png", "via.txt"], str(el)[:200])
ok("niente fuori dalle memorie", nat("cartella", "/data/data")["voci"] == [] and nat("cartella", rad[0]["p"] + "/../../../data")["voci"] == [])
u = "/file" + rad[0]["p"] + "/Prova%20MiToS/a%20b.png"
ok("file letto dalla pagina", js(f"fetch('{u}').then(r=>r.text())") == "0123456789")
if MODERNO: ok("lettura parziale per i video", js(f"fetch('{u}',{{headers:{{Range:'bytes=3-6'}}}}).then(async r=>r.status+' '+await r.text()+' '+r.headers.get('content-range'))") == "206 3456 bytes 3-6/10", js(f"fetch('{u}',{{headers:{{Range:'bytes=3-6'}}}}).then(async r=>r.status+' '+await r.text()+' '+r.headers.get('content-range'))"))
ok("tipi non previsti rifiutati", js(f"fetch('/file{rad[0]['p']}/Prova%20MiToS/via.txt').then(r=>r.status)") == 404)
ok("file eliminato", nat("eliminaFile", rad[0]["p"] + "/Prova MiToS/via.txt") is True and nat("eliminaFile", rad[0]["p"] + "/Prova MiToS") is False and "via.txt" not in shell("ls '/sdcard/Prova MiToS'"))
import struct, wave
with wave.open(f"{OUT}/nota.wav", "wb") as w: w.setnchannels(1); w.setsampwidth(2); w.setframerate(8000); w.writeframes(b"".join(struct.pack("<h", int(6000 * math.sin(k / 3))) for k in range(8000 * 20)))
adb(f"push {OUT}/nota.wav '/sdcard/Prova MiToS/nota.wav'"); os.remove(f"{OUT}/nota.wav"); pulito()
js(f"MiToSNativo.suona(JSON.stringify(['{rad[0]['p']}/Prova MiToS/nota.wav']),0)"); ok("musica da file", attendi(lambda: nat("lettoreStato").get("suona") and nat("lettoreStato")["p"] >= 1, 12), str(nat("lettoreStato"))); ok("sorgente chiesta", any("0.0 [10]" in r for r in comandi(0)), str(comandi(0))[-120:])
shell("am start -a android.settings.SETTINGS"); time.sleep(4); avvia(); ok("continua con un'altra app davanti", nat("lettoreStato")["suona"] and nat("lettoreStato")["p"] >= 4, str(nat("lettoreStato")))
nat("comando", 0, 0, "[1]", ""); ok("la radio la ferma", attendi(lambda: not nat("lettoreStato")["suona"], 6)); js("MiToSNativo.lettore('chiudi',0)"); nat("comando", 0, 0, "[0]", ""); shell("rm -r '/sdcard/Prova MiToS'")

# ---------- intro all'accensione ----------
if MODERNO:
    segnale(0, 50, 1); time.sleep(1); js("go('home')"); segnale(0, 50, 0); ok("quadro spento: intro già sullo schermo", attendi(lambda: js("!document.querySelector('#off').hidden"), 5)); time.sleep(7); foto("intro-spento")
    segnale(0, 50, 1); ok("quadro acceso: intro avviata", attendi(lambda: js("introAttiva()"), 5)); time.sleep(1); shell("input tap 640 300"); time.sleep(2); ok("intro non saltabile", js("introAttiva()&&!document.querySelector('#salta')")); foto("intro"); segnale(7, 1, 1)
    ok("intro chiusa quando tutto è pronto", attendi(lambda: js("!introAttiva()&&document.querySelector('#off').hidden"), 20), js("LOGS.filter(l=>l.mod==='Avvio').map(l=>l.msg+JSON.stringify(l.data)).slice(0,2).join(' | ')")); segnale(7, 1, 0)
    js("nat('spento',{});nat('accensione',{da:0})"); ok("tasto Salta dopo icone e mappa", attendi(lambda: js("!!document.querySelector('#salta')"), 14, .2) and js("INTRO.ic>0&&INTRO.mp>0&&performance.now()-INTRO.v0>6000")); foto("salta")
    js("document.querySelector('#salta')&&document.querySelector('#salta').click()"); ok("intro saltata", attendi(lambda: js("!introAttiva()&&document.querySelector('#off').hidden"), 5))

# ---------- impostazioni di Android ----------
q = nat("sistema"); ok("impostazioni di Android lette", q["totale"] > 1e8 and q["posizione"] != "Spenta" and "wifi" in q, str({k: v for k, v in q.items() if k not in ("ip", "rete")})[:300])
ok("voci protette rifiutate senza permesso", "ADB interno" in js("MiToSNativo.imposta('animazioni','0.5x')"))
ok("voce sconosciuta rifiutata", js("MiToSNativo.imposta('wm size','1')") == "Voce sconosciuta")
if q["wifi"]:
    js("MiToSNativo.reti(true)"); ok("reti trovate", attendi(lambda: nat("elencoReti"), 30, 2), f'{len(nat("elencoReti"))} reti'); js("MiToSNativo.reti(false)")
app = json.loads(chiedi("elencoApp", "chiediApp"))["l"]; ok("elenco delle app con i gruppi", len(app) > 3 and all(a["g"] in "usx" for a in app) and P not in [a["p"] for a in app], str([(a["n"], a["g"]) for a in app])[:200])
v = nat("appDettagli", "com.syu.ms"); ok("com.syu.ms protetta", v["vitale"] is True, str(v)[:200])
ok("le app di sistema non si disinstallano", js("MiToSNativo.appAzione('com.syu.radio','togli')") is False and js("MiToSNativo.appAzione('com.android.settings','togli')") is False)
ok("memoria liberata senza chiudere MiToS", js("MiToSNativo.liberaMemoria()") >= 0)
if MODERNO:
    for v in ("net", "mem", "dev", "apps", "tel", "aud", "rad", "time"): js(f"go('set','{v}')"); time.sleep(1.5); foto("set-" + v)
    js("go('set','tel')"); time.sleep(1); js("document.querySelector('#sPane').scrollTop=9999"); time.sleep(.5); foto("set-tel-fondo")
    js("go('home')")

# ---------- GPS ----------
via = marcia = True
def gira():
    lon = 12.230
    while via:
        sh(f"adb emu geo fix {lon:.5f} 45.6650 15 8 {27 if marcia else 0}", bene=False); lon += .00018 if marcia else 0; time.sleep(1)
        if lon > 12.29: lon = 12.230
threading.Thread(target=gira, daemon=True).start()
gps = attendi(lambda: nat("info")["sistema"]["GPS"] == "Attivo", 60)
if not gps:
    print("stato GPS:", nat("info")["sistema"]["GPS"], "| console:", sh("adb emu geo fix 12.23 45.665 15 8 27", bene=False)[:200])
    print(re.sub(r"\d+\.\d{4,}", "#", shell("dumpsys location | grep -A45 'gps provider'", bene=False))[:3500])
    print(shell("logcat -d -t 4000 | grep -i 'gnss\\|location' | tail -25", bene=False)[:3500])
ok("GPS ricevuto", gps); js("MiToSNativo.satelliti(true)"); time.sleep(3); v = nat("satelliti", True); ok("pagina dei satelliti", "lat" in v and v["stato"] == "Attivo", f'{len(v["sat"])} satelliti'); js("MiToSNativo.satelliti(false)")
if MODERNO:
    js("go('nav')"); ok("tessere disegnate", attendi(lambda: js("mapState==='ok'&&[...TL.values()].filter(t=>t.b).length>3"), 40)); time.sleep(4); foto("navigatore")
    # schermata della guida e avviso in Home
    js("voice=false;natPlan({name:'Prova',ax:71673524+12000,ay:47935280})"); ok("percorsi proposti", attendi(lambda: js("!!PL&&PL.R.length>0"), 30), js("PL?PL.R.map(r=>r.label).join():'nessuno'")); foto("scelta_percorso")
    js("begin()"); time.sleep(3); foto("guida")
    R = lambda q: json.loads(js(f"(()=>{{const r=$('{q}').getBoundingClientRect();return JSON.stringify([r.left,r.top,r.right,r.bottom].map(v=>v/window.scale))}})()"))
    a, b, c = R("#search"), R("#turn"), R("#trip"); ok("ricerca a sinistra, svolta sotto, viaggio in fondo", a[0] < 30 and b[1] >= a[3] and c[1] >= b[3] and b[3] > b[1], f"{a} {b} {c}")
    ok("sei pulsanti in una colonna a destra", js("[...document.querySelectorAll('#tools .btn')].length===6&&new Set([...document.querySelectorAll('#tools .btn')].map(b=>Math.round(b.getBoundingClientRect().left))).size===1") and R("#tools")[0] > 1100)
    js("go('home')"); time.sleep(1.5); foto("home_svolta"); ok("svolta nella Home", js("!$('#hnav').hidden&&$('#hnT').textContent.length>3&&$('#hnD').textContent.length>0"), js("$('#hnD').textContent"))
    js("$('#hnav').click()"); time.sleep(1); ok("dalla svolta al navigatore", js("S.view==='nav'")); js("$('#end').click();go('home')"); time.sleep(1); ok("senza percorso nessuna svolta in Home", js("$('#hnav').hidden"))
    # musica del telefono: abbassata durante le indicazioni, richiesta se va avanti ma non si sente
    fuoco = lambda: shell("dumpsys audio | sed -n '/Audio Focus stack/,/Audio event log/p;/focus commands/,/^$/p' | grep it.mitos.auto | tail -6", bene=False)
    segnale(2, 9, 2); segnale(0, 0, 3); segnale(2, 13, 1); time.sleep(1); prima = fuoco(); js("voice=true;CFG.duck=false;say('Prova della voce');beep(1)"); time.sleep(3); dopo = fuoco(); print("audio chiesto dalla voce della pagina:", dopo if dopo != prima else "no")
    js("MiToSNativo.voce(true,true)"); ok("musica abbassata durante le indicazioni", attendi(lambda: re.search(r"Suono.*(MAY_DUCK|req=3)", fuoco()), 5), fuoco()[-200:]); js("MiToSNativo.voce(false,false)"); time.sleep(1)
    js("window.OSC=new AudioContext();OSC.resume();window.OS1=OSC.createOscillator();OS1.connect(OSC.destination);OS1.start()"); time.sleep(22); pulito(); js("OS1.stop();OSC.close()"); ok("musica muta: richiesta di nuovo", attendi(lambda: any("2.27 " in r for r in comandi(2)), 25), str(comandi(2))[-160:])
    js("MiToSNativo.voce(true,true)"); time.sleep(.5); segnale(0, 0, 10); ok("se la radio cambia sorgente non si abbassa più", attendi(lambda: "Musica non più abbassata" in shell("cat /sdcard/MiToS/log/*.log"), 20)); js("MiToSNativo.voce(false,false)"); nat("comando", 0, 0, "[0]", ""); segnale(0, 0, 0)
    ok("nota sull'audio nel registro", "Nota, percorso avviato" in shell("cat /sdcard/MiToS/log/*.log"))
    js("go('set','can')"); time.sleep(1); foto("segnali"); js("go('home')")
time.sleep(6); ok("nessuna coordinata né nome di file nel registro", (lambda x: "Sistema" in x and "45.66" not in x and "Prova MiToS" not in x)(re.sub(r"(?m)^\S+ \S+ ", "", shell("cat /sdcard/MiToS/log/*.log"))))

# ---------- bip degli avvisi ----------
# come sulla radio con la musica Bluetooth: canale della musica a zero, sveglia alta. I livelli si leggono nella riga del bip
bip = lambda: [r for r in shell("cat /sdcard/MiToS/log/*.log").splitlines() if "Bip " in r]
canale = lambda n, v: shell(f"am broadcast -n com.syu.ms/app.Cambia --ei canale {n} --ei livello {v}")
def nuovi(n, t=15):
    """Bip arrivati nel registro, che si scrive a blocchi."""
    attendi(lambda: len(bip()) - n > 0, t); time.sleep(6); return bip()[n:]
if MODERNO: js("window.CK0=AL.check;AL.check=function(){}")  # il GPS simulato fa scattare avvisi veri, che qui si confonderebbero con quelli provati
segnale(0, 0, 3); canale(3, 0); canale(4, 7); time.sleep(1); q = len(bip())
# la pagina intera parte solo con un motore web recente; sull'altra versione si prova il bip nativo
js("window.DETTO=0;window.SAY0=say;say=function(t,f){DETTO++;if(f)f()};go('home');AV.snd=true;AV.mute=false;voice=true;avTest(0)" if MODERNO else "MiToSNativo.bip(2,920,100)")
b = nuovi(q); ok("avviso: bip con il canale della musica a zero", len(b) == 1 and "Bip 2 su sveglia" in b[0] and "musica 0/" in b[0], str(b))
q = len(bip()); js("MiToSNativo.bip(1,600,100)"); c = nuovi(q); ok("il bip non tocca i volumi", len(c) == 1 and b and c[0].split("(")[1] == b[0].split("(")[1], str(c))
canale(3, 15); canale(4, 1); time.sleep(1); q = len(bip()); js("MiToSNativo.bip(3,740,100)"); b = nuovi(q); ok("musica alta: il bip passa da lì", len(b) == 1 and "Bip 3 su musica" in b[0], str(b))
if MODERNO:
    ok("avviso: nessuna voce", js("DETTO") == 0); js("say=SAY0")
    q = len(bip()); js("bipT=-1e9;bipUno(600);bipUno(600)"); b = nuovi(q); ok("avvisi leggeri: un bip solo ogni 20 secondi", len(b) == 1, str(b))
    q = len(bip()); js("AV.snd=false;beep(1);AV.snd=true"); time.sleep(8); ok("bip spento dalle impostazioni", len(bip()) == q, str(bip()[q:]))
if MODERNO: js("AL.check=CK0")
ok("nessun errore nel bip", "Bip non riuscito" not in shell("cat /sdcard/MiToS/log/*.log")); canale(3, 5); canale(4, 6); segnale(0, 0, 0)

# ---------- pagina di controllo ----------
ok("debug spento di partenza", nat("debug")["acceso"] is False)
e = nat("debugAccendi", True); d = nat("debug"); ok("debug acceso", d.get("acceso"), str(e) + " " + str({k: v for k, v in d.items() if k != "pin"}))
if d.get("acceso"):
    ip, pin = d["indirizzo"].split("//")[1].split(":")[0], d["pin"]
    adb("forward tcp:9444 tcp:8080")
    def http(via, dati=None, cookie=""):
        q = [f"{'POST' if dati is not None else 'GET'} {via} HTTP/1.1", "Host: x"] + ([f"Cookie: {cookie}"] if cookie else []) + ([f"Content-Length: {len(dati)}"] if dati is not None else [])
        r = "\\r\\n".join(q) + "\\r\\n\\r\\n" + (dati or "")
        return shell(f"printf '{r}' | toybox nc -w 6 {ip} 8080", bene=False)
    ok("senza PIN niente dati", "403" in http("/stato").split("\n")[0] and "registro" not in http("/stato"))
    r = http("/entra", "pin=" + pin); c = re.search(r"Set-Cookie: (s=[^;]+)", r)
    ok("PIN giusto accettato", c, r[:80])
    if c:
        s = http("/stato", cookie=c[1]); ok("stato completo", '"auto"' in s and '"registro"' in s and "RAM libera" in s)
        ok("rapporto scaricabile", "attachment" in http("/rapporto", cookie=c[1]))
        ok("comandi rifiutati con ADB spento", "409" in http("/azione", "fai=pronto&testo=davanti", c[1]).split("\n")[0])
        ok("comandi rifiutati senza PIN", "403" in http("/azione", "fai=accendi").split("\n")[0])
        ok("il resto è in sola lettura", "405" in http("/stato", "x", c[1]).split("\n")[0])
    for _ in range(5): http("/entra", "pin=000000" if pin != "000000" else "pin=111111")
    ok("spento dopo 5 PIN sbagliati", attendi(lambda: nat("debug")["acceso"] is False, 10))

# ---------- app davanti: tutto fermo ----------
shell("am start -a android.settings.SETTINGS"); time.sleep(3)
a = shell("dumpsys location | grep -c it.mitos.auto.*gps", bene=False)
pid = shell(f"pidof {P}").split()[0]; time.sleep(5)
u1 = shell(f"cat /proc/{pid}/stat").split(); time.sleep(10); u2 = shell(f"cat /proc/{pid}/stat").split()
cpu = (int(u2[13]) + int(u2[14]) - int(u1[13]) - int(u1[14])) / 10
ok("con un'altra app davanti il processore resta fermo", cpu < 3, f"{cpu:.1f}% di un core"); foto("dietro")
if cpu >= 3: print(shell(f"top -H -b -n 1 -p {pid} | head -16"))
ok("ritorno davanti", avvia())

# ---------- aggiornamento dei contenuti ----------
prima = nat("info")["contenuti"]
if MODERNO:
    pubblica(prima + 1, NATIVO, f"{APK}/contenuti-buoni.zip", f"{APK}/prova2.apk", "prova A"); js("MiToSNativo.controlla()"); time.sleep(12)
    ok("in marcia non si riavvia", js("typeof CONTENUTI_PROVA") == "undefined")
marcia = False
pubblica(prima + 1, NATIVO, f"{APK}/contenuti-buoni.zip", f"{APK}/prova2.apk", "prova A")
js("MiToSNativo.controlla()")
if MODERNO:
    fatto = attendi(lambda: nat("info")["contenuti"] == prima + 1 and js("typeof S") == "object" and js("CONTENUTI_PROVA") == 1, 90)
else:
    attendi(lambda: "installati, conservata" in shell("cat /sdcard/MiToS/log/*.log"), 90); js("MiToSNativo.riavvia()"); time.sleep(4)
    fatto = attendi(lambda: nat("info")["contenuti"] == prima + 1, 30); nat("pronta")
i = nat("info"); ok("contenuti aggiornati e riavvio da solo", fatto and i["precedente"] == prima, f'{i["contenuti"]}, precedente {i["precedente"]}'); time.sleep(6)
if MODERNO:
    pubblica(prima + 2, NATIVO, f"{APK}/contenuti-rotti.zip", f"{APK}/prova2.apk", "prova B")
    js("MiToSNativo.controlla()")
    ok("versione rotta: ritorno da solo", attendi(lambda: "torno alla precedente" in shell("cat /sdcard/MiToS/log/*.log") or "non risponde" in shell("cat /sdcard/MiToS/log/*.log"), 120))
    ok("pagina di nuovo attiva", attendi(lambda: nat("info")["contenuti"] == prima + 1 and js("typeof S") == "object", 40), str(nat("info")["contenuti"]))

# ---------- launcher ----------
davanti = lambda: shell("dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity'")
ok("non è launcher senza chiederlo", nat("info")["launcher"] is False)
el = nat("tutteApp"); ok("elenco app", len(el) > 3 and all(a["n"] and a["p"] for a in el) and P not in [a["p"] for a in el], str([a["n"] for a in el])[:160])
ok("icone", js(f"fetch('/icone/{el[0]['p']}').then(r=>r.arrayBuffer()).then(b=>b.byteLength)") > 300)
ok("icona conservata su disco", el[0]["p"] in shell(f"run-as {P} ls cache/icone", bene=False), shell(f"run-as {P} ls cache/icone", bene=False)[:200])
ok("icona inesistente rifiutata", js("fetch('/icone/non.esiste').then(r=>r.status)") == 404)
shell(f"cmd package set-home-activity {P}/.MainActivity"); shell("input keyevent 4"); shell("am start -a android.settings.SETTINGS"); time.sleep(4)
ok("altra app davanti", P not in davanti(), davanti()[:120])
shell("input keyevent 3"); ok("tasto Home di Android apre MiToS", attendi(lambda: P in davanti(), 15), davanti()[:120])
ok("è il launcher", attendi(lambda: nat("info")["launcher"] is True, 15))
if MODERNO: js("go('apps')")
shell("am start -a android.settings.SETTINGS"); time.sleep(3); shell(f"am start -a com.syu.home -p {P}"); ok("tasto Home della radio apre MiToS", attendi(lambda: P in davanti(), 15))
copie = lambda: len(set(re.findall(r"Hist +#\d+: ActivityRecord\{(\w+) \w+ " + re.escape(P), shell("dumpsys activity activities"))))
time.sleep(5); ok("e resta davanti, una copia sola", P in davanti() and copie() == 1, f"{copie()} copie, {davanti()[:110]}")
if MODERNO: ok("e torna alla schermata principale", attendi(lambda: js("S.view==='home'"), 10)); foto("casa")
shell("input keyevent 4"); time.sleep(2); ok("Indietro non lo chiude", P in davanti())
shell(f"am start -n {altro[0]}"); time.sleep(3); shell(f"am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n {P}/.Porta"); time.sleep(6)
ok("aperto dall'icona resta una copia sola", P in davanti() and copie() == 1 and js("typeof MiToSNativo") == "object", f"{copie()} copie, {davanti()[:110]}")
shell("input keyevent 3"); time.sleep(3); ok("e il tasto Home non ne crea altre", P in davanti() and copie() == 1, f"{copie()} copie")
if MODERNO: js("go('radio')")
shell("am force-stop com.syu.radio"); time.sleep(3); pulito(); js("MiToSNativo.radioPronta()")
ok("radio chiusa da Android: schermata riaperta e ritorno", attendi(lambda: finte("schermata"), 10) and attendi(lambda: P in davanti(), 12), davanti()[:110])
if MODERNO: ok("e si resta sulla pagina Radio", js("S.view") == "radio", js("S.view"))
js("MiToSNativo.launcherRadio()"); ok("launcher originale raggiungibile", attendi(lambda: altro[0].split("/")[0] in davanti(), 15), davanti()[:120])
# motore web chiuso mentre c'è un'altra app davanti: non si ricarica finché non si torna
if API < 30: adb("root"); time.sleep(3); adb("wait-for-device")
time.sleep(3); mot = [r.split()[1] for r in shell("ps -A").splitlines() if "sandboxed_process" in r]
if mot and "uid=0" in (adb("root") and shell("id")):
    prima_pid = shell(f"pidof {P}"); shell("kill -9 " + " ".join(mot)); time.sleep(5)
    ok("motore web chiuso, app viva e ferma", shell(f"pidof {P}") == prima_pid and not [r for r in shell("ps -A").splitlines() if "sandboxed_process" in r])
    shell("input keyevent 3"); ok("al ritorno la pagina rinasce", attendi(lambda: js("typeof MiToSNativo") == "object", 40))
else: print("motore web non chiudibile qui:", mot)
shell(f"cmd package set-home-activity {altro[0]}"); avvia(); time.sleep(3)

# ---------- aggiornamento dell'app ----------
pubblica(prima + 1, NATIVO + 1, f"{APK}/contenuti-buoni.zip", f"{APK}/prova2.apk", "prova C")
shell(f"appops set {P} REQUEST_INSTALL_PACKAGES allow"); shell(f"am force-stop {P}"); shell(f"cmd package set-home-activity {P}/.MainActivity"); avvia(); time.sleep(3); print("launcher prima:", nat("info")["launcher"])
js("MiToSNativo.controlla()"); time.sleep(8); js("MiToSNativo.installaApp()")
trovato = attendi(lambda: tocca_testo("INSTALL|UPDATE|Install|Update"), 60, 2); foto("installa")
ok("app aggiornata con un solo tocco", trovato and attendi(lambda: f"versionCode={NATIVO + 1} " in shell(f"dumpsys package {P} | grep versionCode"), 60), shell(f"dumpsys package {P} | grep versionCode"))
ok("avvio dopo l'aggiornamento", avvia()); i = nat("info"); ok("launcher conservato, oppure perdita riconosciuta", i["launcher"] or i["launcherPerso"], f'launcher {i["launcher"]}, perso {i["launcherPerso"]}')
if i["launcher"]:  # si simula la perdita vista sulla radio
    shell(f"cmd package set-home-activity {altro[0]}"); shell(f"am force-stop {P}"); avvia(); print("tolto a mano, non dall'aggiornamento: perso", nat("info")["launcherPerso"])
shell(f"cmd package set-home-activity {altro[0]}")
# ADB interno: sull'emulatore la porta si apre a mano, sulla radio la apre com.syu.ms
pulito(); js("MiToSNativo.adbAccendi(true)"); ok("porta di debug chiesta a com.syu.ms", attendi(lambda: [r for r in comandi(0) if "service.adb.tcp.port, 5555" in r] and [r for r in comandi(0) if "ctl.restart, adbd" in r], 8) or nat("adb")["fase"] == "acceso", str(comandi(0))[-300:])
if attendi(lambda: nat("adb")["fase"] == "errore", 20):
    print("ADB interno senza porta:", nat("adb")); adb("root", bene=False); time.sleep(4); adb("wait-for-device")
    shell("setprop service.adb.tcp.port 5555; setprop ctl.restart adbd", bene=False); time.sleep(6); adb("wait-for-device", bene=False); avvia(); js("MiToSNativo.adbAccendi(true)")
for _ in range(20):
    if nat("adb")["fase"] in ("acceso", "errore"): break
    if tocca_testo("Allow|OK|ALLOW|Always allow from this computer"): time.sleep(1)
    time.sleep(1)
print("ADB interno:", nat("adb"), "ro.adb.secure", shell("getprop ro.adb.secure"))
if nat("adb")["fase"] == "acceso":
    ok("ADB interno: permesso ottenuto", "WRITE_SECURE_SETTINGS: granted=true" in shell(f"dumpsys package {P} | grep WRITE_SECURE"))
    js("MiToSNativo.rimettiLauncher()"); ok("ADB interno: launcher rimesso", attendi(lambda: nat("info")["launcher"] is True, 15))
    if MODERNO: foto("adb")
    ok("voce protetta scritta", js("MiToSNativo.imposta('animazioni','0.5x')") == "" and "0.5" in shell("settings get global transition_animation_scale"), shell("settings get global transition_animation_scale")); js("MiToSNativo.imposta('animazioni','1x')")
    ok("fuso cambiato", js("MiToSNativo.orologio('Europe/Zurich',0)") == "" and attendi(lambda: shell("getprop persist.sys.timezone") == "Europe/Zurich", 15), shell("getprop persist.sys.timezone")); js("MiToSNativo.orologio('Europe/Rome',0)")
    ok("permesso di coprire lo schermo", js("MiToSNativo.sopra()") == "" and attendi(lambda: nat("sistema")["sopra"] is True, 10)); js("MiToSNativo.appComando('com.syu.radio','disattiva','')"); js("MiToSNativo.appComando('com.syu.ms','ferma','')"); time.sleep(3)
    ok("parti vitali intoccabili", "com.syu.radio" not in shell("pm list packages -d") and shell("pidof com.syu.ms") != "")
    ok("tastiere e lingue", len(nat("lingue")["lingue"]) > 5, str(nat("lingue")["tastiere"])[:160])
    attendi(lambda: nat("adb")["fase"] == "acceso", 5)
    js("MiToSNativo.debugAccendi(true)"); d = nat("debug"); ip = d["indirizzo"].split("//")[1].split(":")[0]; c = re.search(r"Set-Cookie: (s=[^;]+)", http("/entra", "pin=" + d["pin"]))
    js("MiToSNativo.adbAccendi(true)"); attendi(lambda: nat("adb")["fase"] == "acceso", 20)
    if c:
        http("/azione", "fai=pronto&testo=schermata", c[1]); ok("schermata dalla pagina di controllo", attendi(lambda: "image/png" in shell(f"printf 'GET /schermata HTTP/1.1\\r\\nCookie: {c[1]}\\r\\n\\r\\n' | toybox nc -w 6 {ip} 8080 | head -c 200 | strings", bene=False), 20, 2))
        http("/azione", "fai=pronto&testo=carplay", c[1]); ok("comando pronto eseguito", attendi(lambda: '"nome":"CarPlay"' in http("/stato", cookie=c[1]), 20, 2))
        ora = lambda: http("/stato", cookie=c[1])
        http("/azione", "fai=libero&testo=wm+size+1280x721", c[1]); ok("comando libero senza conferma né filtri", attendi(lambda: "1280x721" in shell("wm size"), 12), shell("wm size")); shell("wm size 1280x720"); time.sleep(2)
        shell("am start -a android.settings.SETTINGS"); time.sleep(2); http("/azione", "fai=libero&testo=echo+abcprova|tr+abc+xyz", c[1]); ok("anche con un'altra app davanti", attendi(lambda: "xyzprovx" in ora(), 15, 2)); avvia()
        lungo = "echo+abclungo|tr+abc+xyz;" + "true+aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa;" * 120; http("/azione", "fai=libero&testo=" + lungo, c[1]); ok("comando di 6000 caratteri", attendi(lambda: "xyzlungo" in ora(), 15, 2))
        http("/azione", "fai=libero&testo=echo+x>>/data/local/tmp/volte;echo+abcinizio|tr+abc+xyz;sleep+300", c[1]); ok("comando lungo in corso", attendi(lambda: '"corso":"echo x' in ora(), 10, 1)); time.sleep(2); http("/azione", "fai=ferma", c[1])
        ok("fermato a mano, con quello che aveva scritto", attendi(lambda: "fermato a mano" in ora() and "xyzinizio" in ora(), 20, 2)); http("/azione", "fai=libero&testo=echo+abcdopo|tr+abc+xyz", c[1]); ok("il successivo parte", attendi(lambda: "xyzdopo" in ora(), 20, 2)); ok("e il primo non si è ripetuto", shell("cat /data/local/tmp/volte").split() == ["x"], shell("cat /data/local/tmp/volte"))
    js("MiToSNativo.debugAccendi(false)")
    pulito(); js("MiToSNativo.adbAccendi(false)"); ok("ADB interno: porta richiusa", attendi(lambda: any("service.adb.tcp.port, -1" in r for r in comandi(0)), 8) and nat("adb")["fase"] == "spento")
    shell(f"cmd package set-home-activity {altro[0]}")
else: print("--      ADB interno non provabile su questa immagine")
avvia(); ok("mappe conservate", nat("mappe")["locali"], str(nat("mappe")["locali"]))

# ---------- mappa da GitHub con ripresa ----------
if not MODERNO:
    js("window.II=null;window.nat=(e,d)=>{if(e==='indice')II=d};MiToSNativo.indiceMappe()")
    m = attendi(lambda: js("II&&II.mappe?JSON.stringify(II.mappe.filter(m=>m.id==='veneto')[0]):''"), 40)
    if m:
        v = json.loads(m); nat("scaricaMappa", m)
        ok("download avviato", attendi(lambda: nat("mappe")["parti"].get("veneto", 0) > 10e6, 90))
        shell("input keyevent 3"); time.sleep(5)
        dim = lambda: int(shell("stat -c %s /sdcard/MiToS/mappe/*.parte").split()[0])
        a = dim(); time.sleep(5); b = dim(); ok("download fermo con un'altra app davanti", a == b, f"{a/1e6:.0f} MB")
        avvia(); ok("download ripreso e verificato", attendi(lambda: any(x["file"] == v["file"] and x["byte"] == v["byte"] for x in nat("mappe")["locali"]), 600, 3), str(nat("mappe")["locali"]))
        ok("vecchia versione tolta", len(nat("mappe")["locali"]) == 1)
    else: ok("elenco mappe da GitHub", False)
# tutte le aree insieme, come sulla radio: spazio di indirizzi a 32 bit e 1 GB di memoria
tutte = [x for x in os.listdir("tutte") if x.endswith((".strade", ".civici"))] if os.path.isdir("tutte") else []
if tutte:
    shell(f"am force-stop {P}"); shell("rm -f /sdcard/MiToS/mappe/*.strade /sdcard/MiToS/mappe/*.civici")
    for x in tutte: adb(f"push tutte/{x} /sdcard/MiToS/mappe/{x}", t=300)
    shell("logcat -c", bene=False); avvia()
    n = len([x for x in tutte if x.endswith(".strade") and not x.startswith(("rete-", "veneto-"))])
    ok("tutte le strade aperte", attendi(lambda: len(nat("strade")["l"]) == n, 90, 2), f'{len(nat("strade")["l"])} su {n}')
    X = lambda lo: round((lo + 180) / 360 * 134217728)
    Y = lambda la: round((1 - math.log(math.tan(math.radians(la)) + 1 / math.cos(math.radians(la))) / math.pi) / 2 * 134217728)
    for nome, a, b, km in (("Treviso-Roma", (45.665, 12.245), (41.90, 12.45), (500, 620)), ("Treviso-Zurigo", (45.665, 12.245), (47.37, 8.54), (450, 640)), ("Treviso-Spalato", (45.665, 12.245), (43.51, 16.44), (530, 700)), ("Treviso-Palermo", (45.665, 12.245), (38.13, 13.33), (1250, 1600)), ("Treviso-Milano", (45.665, 12.245), (45.47, 9.18), (270, 330))):
        r = json.loads(chiedi("percorsi", "percorsi", 9100, json.dumps([X(a[1]), Y(a[0]), X(b[1]), Y(b[0])]), -1, "fast", False, False, False, False))
        m = sum(q["m"] for q in r["l"][0].get("parti", r["l"][:1])) / 1000 if r["l"] else 0
        ok("viaggio " + nome, km[0] < m < km[1], f'{len(r["l"])} proposte, {m:.0f} km, {r["ms"]} ms {r["errore"]}')
        r = json.loads(chiedi("percorsi", "percorsi", 9103, json.dumps([X(a[1]), Y(a[0]), X(b[1]), Y(b[0])]), -1, "safe", False, False, False, True))
        m = sum(q["m"] for q in r["l"][0].get("parti", r["l"][:1])) / 1000 if r["l"] else 0
        ok("viaggio sicuro " + nome, km[0] < m < km[1] * 1.1, f'{m:.0f} km, {r["ms"]} ms {r["errore"]}')
    r = json.loads(chiedi("trovati", "cerca", 9101, "piazza navona roma", X(12.245), Y(45.665), 5)); ok("ricerca in tutte le aree", r["l"] and "Navona" in r["l"][0]["n"], f'{r["ms"]} ms ' + str(r["l"][:1])[:160])
    if any(x.endswith(".civici") for x in tutte):
        ok("civici ufficiali aperti", attendi(lambda: nat("strade").get("civici"), 60, 2), str(nat("strade"))[:300])
        for q, c in (("corso buenos aires 33 milano", "33"), ("via del corso 300 roma", ""), ("via toledo 156 napoli", "156"), ("corso bueno aires 33 milano", "33")):
            r = json.loads(chiedi("trovati", "cerca", 9102, q, X(12.245), Y(45.665), 5)); ok("civico: " + q, r["l"] and r["l"][0]["t"] == "civico" and (not c or not r["l"][0].get("nc")) and c in r["l"][0]["n"] and q.split()[-1] == r["l"][0]["c"].lower(), f'{r["ms"]} ms ' + str(r["l"][:1])[:200])
    print("memoria:", re.sub(r"\s+", " ", " ".join(re.findall(r"(?:Native Heap|Dalvik Heap|TOTAL)\s+\d+.*", shell(f"dumpsys meminfo {P}"))[:3])))
# chiavetta finta: un disco virtuale di Android
avvia(); adb("root", bene=False); time.sleep(4); adb("wait-for-device")
if MODERNO:
    shell("sm set-virtual-disk true", bene=False)
    # il disco nuovo fa ripartire tutte le memorie: si aspetta che tornino
    disco = attendi(lambda: re.findall(r"disk:\S+", shell("sm list-disks", bene=False)), 60, 2)
    attendi(lambda: "emulated" in shell("sm list-volumes all | grep mounted", bene=False), 60, 2)
    if disco: print(shell(f"sm partition {disco[0]} public", t=90, bene=False))
    vol = (attendi(lambda: re.findall(r"public:\S+ mounted (\S+)", shell("sm list-volumes public", bene=False)), 60, 2) or [""])[0]
    attendi(lambda: "MiToS" in shell("ls /sdcard", bene=False), 60, 2)
    dove = [f"/mnt/media_rw/{vol}"] if vol else []
else:
    # come sulla radio: la chiavetta è la cartella /storage/USB0
    shell("setenforce 0", bene=False); shell("rm -f /sdcard/MiToS/mappe/slovenia-*", bene=False)
    dove = [f"/mnt/runtime/{x}/USB0" for x in ("default", "read", "write")]
if dove:
    for d in dove:
        d += "/MiToS/mappe"
        shell(f"mkdir -p {d} && cat /sdcard/MiToS/mappe/veneto-*.strade | head -c {80000000 if MODERNO else 3000000} > {d}/slovenia-20260101.strade; echo nonvalido > {d}/croazia-20260101.pmtiles; chmod -R 755 {d[:-12]}; sync")
    avvia(); nat("chiavetta")
    ok("mappe copiate dalla chiavetta", attendi(lambda: "slovenia-20260101.strade" in shell("ls /sdcard/MiToS/mappe").split(), 90), shell("ls /sdcard/MiToS/mappe").replace("\n", " "))
    time.sleep(5); ok("file non valido rifiutato", "croazia-20260101" not in shell("ls /sdcard/MiToS/mappe"))
    if MODERNO: shell("sm set-virtual-disk false", bene=False)
else: print("--      chiavetta finta non disponibile", shell("sm list-volumes all", bene=False)[:200])
via = False
sh(f"adb logcat -d -t 3000 > {OUT}/{API}-logcat.txt"); adb(f"pull /sdcard/MiToS/log {OUT}/{API}-log", bene=False)
ok("nessuna chiusura imprevista", not re.search(r"FATAL EXCEPTION[\s\S]{0,300}it\.mitos\.auto", open(f"{OUT}/{API}-logcat.txt", errors="ignore").read()) and "Chiusura imprevista" not in shell("cat /sdcard/MiToS/log/*.log"))
print(f"\n{sum(esiti)} su {len(esiti)} superate")
sys.exit(0 if all(esiti) else 1)

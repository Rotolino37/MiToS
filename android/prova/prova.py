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

segnale(4, 2, 12); time.sleep(3); shell("am start -n com.syu.carlink/.Finta"); time.sleep(3); tocca_testo("OK")
cursore = lambda: "MiToS volume" in shell("dumpsys window windows")
print(shell("dumpsys display | grep -i -m6 mBaseDisplayInfo"), shell("wm size"))
for k, x in enumerate((345, 400, 424, 600, 700, 850, 940)):
    pulito(); segnale(4, 2, 13 + k % 2); attendi(cursore, 6, .1); time.sleep(.3)
    if k == 0: foto("volume-sopra"); print(shell("dumpsys window windows | grep -A22 'MiToS volume}:'")); time.sleep(3); segnale(4, 2, 20); attendi(cursore, 6, .1); time.sleep(.3)
    shell(f"input tap {x} 56"); time.sleep(.6); print("TOCCO", x, [r[-30:] for r in comandi(4)]); time.sleep(3)
sys.exit(0)

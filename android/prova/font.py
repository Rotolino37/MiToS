"""Il motore web si aggancia ai font di Google Play Services? Se sì, MiToS viene chiuso insieme a loro.
Uso: font.py CARTELLA_APK CARTELLA_ESITO LIVELLO_API nome=atteso ...   (atteso: resta, cade o ?)"""
import os, sys
VARIANTI = [x.split("=") for x in sys.argv[4:]]
exec(open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "prova.py")).read().split("# ---------- preparazione")[0])
PERMESSI = ("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE")
pid = lambda: (shell(f"pidof {P}", bene=False).split() or [""])[0]
adb("wait-for-device"); print(adb("root")); time.sleep(3); adb("wait-for-device")
shell("wm size 1280x720"); shell("wm density 160"); shell("svc power stayon true")
sic = "--bypass-low-target-sdk-block " if API >= 34 else ""
adb(f"install {sic}{APK}/finto.apk"); time.sleep(90)  # Play Services finisce di avviarsi
for nome, atteso in VARIANTI:
    adb(f"uninstall {P}", bene=False); print(nome, adb(f"install {sic}{APK}/{nome}.apk"))
    for p in PERMESSI: shell(f"pm grant {P} android.permission.{p}")
    for giro in range(3):
        shell(f"am start -W -n {P}/.MainActivity"); time.sleep(4); tocca_testo("OK"); time.sleep(8)
        a = pid()
        legami = re.findall(r"[^\n]*-> [^\n]*it\.mitos\.auto[^\n]*", shell("dumpsys activity providers"))
        font = [l for l in legami if "ont" in l]
        g = shell("pidof com.google.android.gms.persistent", bene=False)
        shell(f"kill -9 {g}"); time.sleep(6); b = pid()
        resta = bool(a) and a == b
        print(f"  {nome} giro {giro+1}: Play Services {g or 'assente'}, legame font {len(font)}, MiToS {'resta' if resta else 'cade'}", font[:1], flush=True)
        if atteso != "?": ok(f"{nome}: {atteso}", g and resta == (atteso == "resta"))
        if not resta: print(re.findall(r"reason=.*\n.*description=.*", shell(f"dumpsys activity exit-info {P} | head -30"))[:2])
        shell(f"am force-stop {P}"); time.sleep(8)
print(f"\n{sum(esiti)} su {len(esiti)} superate"); sys.exit(0 if esiti and all(esiti) else 1)

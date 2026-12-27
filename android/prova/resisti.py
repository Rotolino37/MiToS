"""Prova di resistenza: ripete primo avvio, segnali, GPS e navigatore e registra perché l'app si chiude, se succede.
Uso: resisti.py CARTELLA_APK CARTELLA_ESITO LIVELLO_API GIRI"""
import os
GIRI = int(__import__("sys").argv[4])
exec(open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "prova.py")).read().split("# ---------- preparazione")[0])

PERMESSI = ("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE")
pid = lambda: (shell(f"pidof {P}", bene=False).split() or [""])[0]
adb("wait-for-device")
shell("wm size 1280x720"); shell("wm density 160"); shell("svc power stayon true"); adb("logcat -G 8M")
sic = "--bypass-low-target-sdk-block " if API >= 34 else ""
adb(f"install {sic}{APK}/finto.apk"); adb(f"install {sic}{APK}/prova1.apk")
for g in range(GIRI):
    adb("logcat -b all -c", bene=False); shell(f"pm clear {P}"); time.sleep(2)
    if g % 2 == 0:  # metà dei giri con la finestra dei permessi lasciata aperta, metà senza
        shell(f"am start -W -n {P}/.MainActivity"); time.sleep(4); shell(f"am force-stop {P}")
    for p in PERMESSI: shell(f"pm grant {P} android.permission.{p}")
    fase = "avvio"; avvia(); primo = pid(); time.sleep(2); tocca_testo("OK")
    try:
        segnale(7, 1, 1)
        for i in range(24):
            sh(f"adb emu geo fix {12.23 + i*.00018:.5f} 45.6650 15 8 27", bene=False)
            if i in (4, 12, 18): fase = "navigatore"; js("go('nav')")
            if i in (9, 15): fase = "home"; js("go('home')")
            if pid() != primo: break
            time.sleep(1)
        tess = js("[...TL.values()].filter(t=>t.b).length")
    except Exception as e:
        tess = repr(e)[:120]
    vivo = pid() == primo and primo
    ok(f"giro {g+1}, finestra {'aperta' if g % 2 == 0 else 'assente'}", vivo, f"fase {fase}, tessere {tess}")
    if not vivo:
        foto(f"giro{g+1}")
        print(shell(f"dumpsys activity exit-info {P} | head -40"))
        sh(f"adb logcat -b all -d > {OUT}/{API}-giro{g+1}.txt")
        print(sh(f"grep -aE 'F DEBUG|FATAL|am_proc_died|am_kill|am_crash|lowmemorykiller|{P}.*(died|kill)|Killing' {OUT}/{API}-giro{g+1}.txt | tail -60"), flush=True)
print(f"\n{sum(esiti)} su {len(esiti)} superati"); sys.exit(0 if all(esiti) else 1)

# MiToS

Launcher per autoradio Android 8.1 (1280x720, ARM 32 bit, circa 1 GB di RAM) su Alfa Romeo MiTo. Priorità: CarPlay stabile.

- `index.html`, `assets/`: la pagina. Aperta in un browser parte in modalità dimostrativa, con dati finti.
- `android/`: l'app, un guscio WebView in Java senza librerie esterne. `compila.sh` usa solo gli strumenti dell'SDK.
- `android/prova/`: collaudo su emulatore, con un finto servizio della radio. Non va installato in auto.
- `mappe/`: confini delle aree e script delle mappe, pubblicate nella release [mappe](https://github.com/Rotolino37/MiToS/releases/tag/mappe).
- `versione.json`: `contenuti` cresce a ogni modifica della pagina, `nativo` solo quando cambia `android/`.
- `strumenti/mitos_repo.bat`: menu per PC Windows (mappe, firma, pubblicazione).
- `tools/`: script per il collegamento ADB. `backup_3d/`: versione 3D precedente.

L'app legge i segnali dell'auto in sola lettura. Può fare da launcher, ma solo se lo scegli. La chiave di firma non è nella repo.

Mappe: dati © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors, licenza ODbL, tessere [Protomaps](https://protomaps.com). Confini: ISTAT tramite openpolis (CC BY 4.0) e Natural Earth. Carattere Manrope (OFL), icone Lucide (ISC). Le postazioni di controllo della velocità in territorio svizzero sono rimosse dalle mappe.

Nel repository non vanno APK di terzi, registri, fotografie di sistema, dati personali o chiavi.

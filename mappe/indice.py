"""Scrive mappe.json: elenco, dimensioni e impronte dei file nella cartella indicata.
Mantiene le voci delle aree non rigenerate, lette dall'indice precedente.
Uso: indice.py CARTELLA REPO DATA [indice_precedente.json]"""
import hashlib, json, os, struct, sys
cartella, repo, data = sys.argv[1:4]
prima = {}
if len(sys.argv) > 4 and os.path.exists(sys.argv[4]):
    prima = {m["id"]: m for m in json.load(open(sys.argv[4], encoding="utf-8"))["mappe"]}
elenco = json.load(open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "elenco.json"), encoding="utf-8"))
for k, v in elenco.items():
    nome = f"{k}-{data}.pmtiles"
    p = os.path.join(cartella, nome)
    if not os.path.exists(p):
        continue
    byte = os.path.getsize(p)
    if byte >= 2 * 1024**3:
        sys.exit(f"{nome}: {byte} byte, oltre il limite di 2 GiB delle Release")
    h = hashlib.sha256()
    with open(p, "rb") as f:
        testa = f.read(127)
        f.seek(0)
        while b := f.read(1 << 20):
            h.update(b)
    if testa[:7] != b"PMTiles" or testa[7] != 3:
        sys.exit(f"{nome}: non è un file PMTiles versione 3")
    altri = {x: prima[k][x] for x in ("strade", "civici") if x in prima.get(k, {})}
    prima[k] = {"id": k, "nome": v["nome"], "file": nome, "data": data, "byte": byte, "sha256": h.hexdigest(),
                "zoom": testa[101], "riquadro": [round(x / 1e7, 4) for x in struct.unpack("<4i", testa[102:118])],
                "url": f"https://github.com/{repo}/releases/download/mappe/{nome}"}
    prima[k].update(altri)
mappe = sorted(prima.values(), key=lambda m: elenco.get(m["id"], {}).get("ordine", 99))
json.dump({"formato": 1, "attribuzione": "Dati © OpenStreetMap contributors, licenza ODbL. Tessere Protomaps.", "mappe": mappe},
          open(os.path.join(cartella, "mappe.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
for m in mappe:
    print(f'{m["file"]:36} {m["byte"]/1e6:8.0f} MB')

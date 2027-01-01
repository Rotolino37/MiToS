"""Controlla un file nuovo prima di sostituire quello pubblicato. Uso: controlla.py FILE AREA DATA mappe.json RESOCONTO.json [REGISTRO]
Esce con 0 se va pubblicato, 3 se è uguale a quello già pubblicato, 1 se è sospetto: resta quello vecchio. FORZA=1 salta il confronto delle dimensioni.
Ogni esito finisce nel resoconto."""
import array, hashlib, json, os, struct, sys
f, area, data, indice, res = sys.argv[1:6]
registro = sys.argv[6] if len(sys.argv) > 6 else ""
tipo = f.rsplit(".", 1)[1]; byte = os.path.getsize(f)
o = json.load(open(indice, encoding="utf-8"))
ora = o.get("rete") if area == "rete" else next((m.get(tipo) for m in o["mappe"] if m["id"] == area), None)
r = {"file": os.path.basename(f), "data": data, "byte": byte, "prima": {k: ora[k] for k in ("data", "byte")} if ora else None}


def fine(esito, perche="", codice=1):
    r.update(esito=esito, **({"perche": perche} if perche else {}))
    t = json.load(open(res, encoding="utf-8")) if os.path.exists(res) else {}
    t.setdefault(area, {})[tipo] = r
    json.dump(t, open(res, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    print(area, tipo, esito, perche); sys.exit(codice)


with open(f, "rb") as s:
    if s.read(8) != b"MITOSTR1": fine("scartato", "non è un file stradale")
    n = struct.unpack("<i", s.read(4))[0]
    sez = [struct.unpack("<2i", s.read(8)) for _ in range(n)]
    if n != 19 or any(a < 0 or b < 0 or a + b > byte for a, b in sez): fine("scartato", "file incompleto")

    def interi(i): s.seek(sez[i][0]); v = array.array("i"); v.frombytes(s.read(sez[i][1])); return v
    if tipo == "strade":
        at = interi(4); km = [0, 0, 0]  # limite vero, stimato, assente
        for l, a in zip(at[::2], at[1::2]): km[1 if a >> 29 & 1 else 0 if a >> 13 & 255 else 2] += l
        r["km"] = dict(zip(("veri", "stimati", "senza"), (round(k / 10000) for k in km)))
        r["postazioni"] = len(interi(16)) // 6
        if registro and os.path.exists(registro): r["stima"] = [x.split("limiti, ", 1)[1].strip() for x in open(registro, encoding="utf-8") if "limiti, " in x]
        if not km[0]: fine("scartato", "nessun limite vero")
        if area == "svizzera" and r["postazioni"]: fine("scartato", "postazioni autovelox in Svizzera")
        if area.startswith("italia") and not r["postazioni"]: fine("scartato", "nessuna postazione autovelox")
    s.seek(0); h = hashlib.sha256()
    while b := s.read(1 << 20): h.update(b)
if ora:
    if ora["sha256"] == h.hexdigest(): fine("uguale", codice=3)
    if data < ora["data"]: fine("scartato", "più vecchio di quello pubblicato")
    if not .9 < byte / ora["byte"] < 1.25 and os.environ.get("FORZA") != "1": fine("scartato", f"dimensione anomala: {byte / ora['byte']:.2f} volte quella di prima")
fine("nuovo", codice=0)

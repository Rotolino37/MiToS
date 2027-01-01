"""Aggiunge a mappe.json il file stradale o dei civici di un'area. Uso: indice_strade.py mappe.json FILE.strade|FILE.civici REPO AREA DATA"""
import hashlib, json, os, sys
indice, f, repo, area, data = sys.argv[1:6]
o = json.load(open(indice, encoding="utf-8"))
h = hashlib.sha256()
with open(f, "rb") as s:
    if s.read(8) != b"MITOSTR1": sys.exit("Non è un file stradale")
    s.seek(0)
    while b := s.read(1 << 20): h.update(b)
n = os.path.basename(f)
voce = {"file": n, "data": data, "byte": os.path.getsize(f), "sha256": h.hexdigest(), "url": f"https://github.com/{repo}/releases/download/mappe/{n}"}
for m in [] if area == "rete" else o["mappe"]:
    if m["id"] == area:
        m["civici" if n.endswith(".civici") else "strade"] = voce
        break
else:
    if area != "rete": sys.exit("Area non in elenco: " + area)
    o["rete"] = voce
json.dump(o, open(indice, "w", encoding="utf-8"), ensure_ascii=False, indent=1)

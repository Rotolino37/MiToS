"""Prepara i numeri civici ufficiali di un'area: AREA-AAAAMMGG.civici
Uso: civici.py USCITA.civici NOME_AREA AAAAMMGG INDIRIZZARIO.zip [altri zip regionali]
Dati: ANNCSU, Agenzia delle Entrate e Istat, CC BY 4.0. Nessun dato di OpenStreetMap: i due archivi restano separati.
Stesso formato dei file .strade (vedi strade.py), con le sole sezioni della ricerca: 12 voci, 13 testi, 14 testi semplici, 15 civici, 17 descrizione."""
import csv, io, json, math, os, re, struct, sys, time, unicodedata, zipfile
from array import array
import numpy as np

OUT, AREA, DATA, *ZIP = sys.argv[1:]
QUI = os.path.dirname(os.path.abspath(__file__))
COMUNI = json.load(open(os.path.join(QUI, "comuni.json"), encoding="utf-8"))
MONDO = 32768 * 4096
T0 = time.time()


def dico(*a): print(f"{time.time()-T0:6.0f} s ", *a, flush=True)


def semplice(s):  # uguale a strade.py e a Strade.java
    s = unicodedata.normalize("NFD", s.lower())
    s = "".join(c for c in s if not unicodedata.combining(c))
    return re.sub(r"[^a-z0-9]+", " ", s.replace("ß", "ss").replace("đ", "d").replace("ł", "l").replace("ø", "o")).strip()


BASSE = set("di dei del della dello delle degli d de da dal dalla dai al alla allo ai agli alle in e il la le lo i gli su sul sulla per con a".split())
ROMANO = re.compile(r"^(?=[IVXL])(XL|L?X{0,3})(IX|IV|V?I{0,3})$")


def bello(s, via=True):
    """VIA SANT'ANTONIO DA PADOVA -> Via Sant'Antonio da Padova. Chi è già scritto in minuscolo resta com'è."""
    s = re.sub(r"\s+", " ", s.strip())
    if s != s.upper(): return s
    o = []
    for i, p in enumerate(s.split(" ")):
        if i and ROMANO.match(p) and via: o.append(p); continue
        b = p.lower()
        if i and b in BASSE: o.append(b); continue
        b = re.sub(r"(^|[^a-zà-ÿ])([a-zà-ÿ])", lambda m: m[1] + m[2].upper(), b)
        if i: b = re.sub(r"^(Dell|Dall|All|Nell|Sull|D|L)'", lambda m: m[0].lower(), b)
        o.append(re.sub(r"(?<=[A-Za-zà-ÿ])'(S)$", "'s", b))
    return " ".join(o)


def righe(z):
    """Le righe del csv dentro lo zip, come dizionari. Separatore e codifica non sono garantiti: si guardano."""
    with zipfile.ZipFile(z) as a:
        for n in a.namelist():
            if not n.lower().endswith(".csv"): continue
            with a.open(n) as f: testa = f.read(200000)
            try: testa[:testa.rfind(b"\n")].decode("utf-8-sig"); cod = "utf-8-sig"
            except UnicodeDecodeError: cod = "cp1252"
            prima = testa.decode(cod, "replace").split("\n")[0]
            sep = max(";,|\t", key=prima.count)
            dico(os.path.basename(z), n, cod, repr(sep), prima.strip()[:400])
            with a.open(n) as f: yield from csv.DictReader(io.TextIOWrapper(f, cod, errors="replace", newline=""), delimiter=sep)


vie = {}
tot = senza = ignoti = 0
for z in ZIP:
    for r in righe(z):
        tot += 1
        try: x, y = float(r["COORD_X_COMUNE"].replace(",", ".")), float(r["COORD_Y_COMUNE"].replace(",", "."))
        except (ValueError, AttributeError): senza += 1; continue
        if not (6 < x < 19 and 35 < y < 48): senza += 1; continue
        m = re.match(r"\s*0*(\d{1,5})\s*[/ -]?\s*([a-zA-Z]?)", r["CIVICO"] or r.get("METRICO") or "")
        if not m or not int(m[1]): continue
        e = m[2] or ((re.match(r"[\s/-]*([a-zA-Z])\b", r.get("ESPONENTE") or "") or [0, ""])[1])
        c = COMUNI.get(r["CODICE_COMUNE"])
        if not c: ignoti += 1; continue
        k = (r["ODONIMO"], c)
        v = vie.get(k)
        if v is None: v = vie[k] = (array("i"), array("d"))
        v[0].append(int(m[1]) | (ord(e.lower()) - 96 if e else 0) << 20); v[1].append(x); v[1].append(y)
dico(f"{tot} righe, {senza} senza posizione, {ignoti} di comuni ignoti, {len(vie)} vie")
if tot < 1000 or len(vie) < 100: sys.exit("Dati ANNCSU non riconosciuti")

tab, tdis, tsem, civ = [], bytearray(), bytearray(), []
lontani = nc = 0
for (n, c), (num, xy) in sorted(vie.items(), key=lambda q: (q[0][1], q[0][0])):
    q = np.frombuffer(xy, float).reshape(-1, 2); num = np.frombuffer(num, np.int32)
    s = np.sin(np.radians(q[:, 1])); x = np.rint((q[:, 0] + 180) / 360 * MONDO).astype(np.int64); y = np.rint((.5 - np.log((1 + s) / (1 - s)) / (4 * math.pi)) * MONDO).astype(np.int64)
    d = np.hypot(x - np.median(x), y - np.median(y)) * .21
    ok = d < max(3000, 6 * np.median(d)); lontani += int((~ok).sum()); x, y, num, d = x[ok], y[ok], num[ok], d[ok]  # posizioni palesemente sbagliate
    if not len(x): continue
    u = np.unique(np.stack([num, x, y], 1), axis=0)
    p = bello(n), bello(c, False); k = int(np.argmin(d))
    if not semplice(p[0]): continue
    tab += [len(tdis), len(tsem), int(x[k]), int(y[k]), 1000, nc]; nc += len(u); civ.append(u)
    tdis += f"{p[0]}\t{p[1]}\n".encode(); tsem += (semplice(p[0]) + "|" + semplice(p[1]) + "\n").encode()
tab += [len(tdis), len(tsem), 0, 0, 0, nc]
dico(f"{nc} civici, {lontani} scartati perché lontani dalla loro via")

i4 = lambda a: (np.asarray(a, np.int64) & 0xffffffff).astype("<u4").tobytes()
desc = json.dumps({"area": AREA, "data": DATA, "voci": len(tab) // 6 - 1, "civici": nc, "attribuzione": "ANNCSU, Agenzia delle Entrate e Istat, CC BY 4.0"}, ensure_ascii=False).encode()
sez = [b""] * 19
sez[9], sez[10], sez[12], sez[13], sez[14], sez[15], sez[17] = i4([0, 0, 0, 0, 2048]), i4([0]), i4(tab), bytes(tdis), bytes(tsem), i4(np.concatenate(civ).ravel()), desc
with open(OUT, "wb") as f:
    f.write(b"MITOSTR1" + struct.pack("<i", len(sez))); p = 12 + 8 * len(sez); p += -p % 8; testa = []
    for q in sez: testa.append((p, len(q))); p += len(q); p += -p % 8
    f.write(b"".join(struct.pack("<2i", *q) for q in testa))
    for (q, _), z in zip(testa, sez): f.write(b"\0" * (q - f.tell())); f.write(z)
print(desc.decode()); dico(f"{os.path.getsize(OUT)/1e6:.0f} MB")

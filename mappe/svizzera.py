"""In Svizzera le postazioni di controllo della velocità sono vietate anche solo in memoria (art. 98a LCStr).
I dati di partenza le contengono: questo script le toglie dalle tessere che toccano la Svizzera.
  svizzera.py togli  ENTRATA USCITA    riscrive la mappa senza quelle voci
  svizzera.py verifica FILE            esce con errore se ne resta una
Con --tutto vale per ogni tessera, non solo per quelle svizzere."""
import gzip, json, math, os, sys
from pmtiles.reader import MmapSource, Reader, all_tiles
from pmtiles.tile import zxy_to_tileid
from pmtiles.writer import Writer
from shapely.geometry import box, shape
from shapely.prepared import prep

VIETATE = {b"speed_camera", b"speed_trap", b"enforcement", b"maxspeed_enforcement", b"average_speed", b"traffic_signals_camera", b"red_light_camera"}
QUI = os.path.dirname(os.path.abspath(__file__))
AREA = shape(json.load(open(os.path.join(QUI, "aree", "svizzera.geojson")))["geometry"])
VICINO = prep(AREA)


def varint(b, p):
    r = s = 0
    while True:
        c = b[p]; p += 1
        r |= (c & 127) << s
        if c < 128:
            return r, p
        s += 7


def scrivi(n):
    o = bytearray()
    while n > 127:
        o.append(n & 127 | 128); n >>= 7
    o.append(n)
    return bytes(o)


def campi(b):
    """(numero, tipo, valore, inizio, fine) di ogni campo; i blocchi come bytes"""
    p = 0
    while p < len(b):
        i = p
        t, p = varint(b, p)
        w = t & 7
        if w == 0:
            v, p = varint(b, p)
        elif w == 2:
            l, p = varint(b, p); v = b[p:p + l]; p += l
        elif w == 5:
            v = b[p:p + 4]; p += 4
        elif w == 1:
            v = b[p:p + 8]; p += 8
        else:
            raise ValueError("tessera non leggibile")
        yield t >> 3, w, v, i, p


def ripulisci(t):
    """Restituisce (tessera, voci tolte). Le tessere senza voci vietate tornano identiche."""
    if not any(v in t for v in VIETATE):
        return t, 0
    uscita, tolte = bytearray(), 0
    for f, w, v, i, j in campi(t):
        if f != 3 or w != 2 or not any(x in v for x in VIETATE):
            uscita += t[i:j]
            continue
        valori = [next((y for g, _, y, _, _ in campi(x) if g == 1), None) for g, _, x, _, _ in campi(v) if g == 4]
        no = {k for k, x in enumerate(valori) if x in VIETATE}
        nuovo, n = bytearray(), -1
        for g, w2, x, a, b in campi(v):
            if g == 2:
                tag = next((y for q, _, y, _, _ in campi(x) if q == 2), b"")
                p, l = 0, []
                while p < len(tag):
                    z, p = varint(tag, p); l.append(z)
                if no.intersection(l[1::2]):
                    tolte += 1
                    continue
            elif g == 4:
                n += 1
                if n in no:  # il valore resta al suo posto, svuotato: gli indici non cambiano
                    nuovo += b"\x22\x02\x0a\x00"
                    continue
            nuovo += v[a:b]
        uscita += b"\x1a" + scrivi(len(nuovo)) + nuovo
    return bytes(uscita), tolte


def tocca(z, x, y):
    n = 2 ** z
    lat = lambda q: math.degrees(math.atan(math.sinh(math.pi * (1 - 2 * q / n))))
    return VICINO.intersects(box(x / n * 360 - 180, lat(y + 1), (x + 1) / n * 360 - 180, lat(y)))


def main():
    a = [q for q in sys.argv[1:] if q != "--tutto"]
    tutto = "--tutto" in sys.argv
    with open(a[1], "rb") as f:
        src = MmapSource(f)
        h, meta = Reader(src).header(), Reader(src).metadata()
        if a[0] == "verifica":
            n = 0
            for (z, x, y), t in all_tiles(src):
                if tutto or tocca(z, x, y):
                    n += 1
                    d = gzip.decompress(t) if t[:2] == b"\x1f\x8b" else t
                    if ripulisci(d)[1]:
                        sys.exit(f"Postazione vietata nella tessera {z}/{x}/{y} di {a[1]}")
            print(f"{os.path.basename(a[1])}: {n} tessere controllate, nessuna postazione")
            return
        tolte = tot = 0
        with open(a[2], "wb") as o:
            w = Writer(o)
            for (z, x, y), t in all_tiles(src):
                tot += 1
                if tutto or tocca(z, x, y):
                    d = gzip.decompress(t) if t[:2] == b"\x1f\x8b" else t
                    d, n = ripulisci(d)
                    if n:
                        t = gzip.compress(d, 6, mtime=0); tolte += n
                w.write_tile(zxy_to_tileid(z, x, y), t)
            w.finalize({k: h[k] for k in ("tile_type", "tile_compression", "min_lon_e7", "min_lat_e7", "max_lon_e7", "max_lat_e7", "center_zoom", "center_lon_e7", "center_lat_e7")}, meta)
        print(f"{os.path.basename(a[1])}: tolte {tolte} postazioni, {tot} tessere")


main()

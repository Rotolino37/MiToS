"""Verifica che una mappa non contenga postazioni di controllo della velocità (vietate in Svizzera anche solo in memoria).
Uso: controlla.py file.pmtiles"""
import gzip, sys
from pmtiles.reader import MmapSource, all_tiles
VIETATE = (b"speed_camera", b"enforcement", b"traffic_signals_camera", b"average_speed")
n = 0
with open(sys.argv[1], "rb") as f:
    for zxy, t in all_tiles(MmapSource(f)):
        d = gzip.decompress(t) if t[:2] == b"\x1f\x8b" else t
        n += 1
        for v in VIETATE:
            if v in d:
                sys.exit(f"Trovata la voce vietata {v.decode()} nella tessera {zxy}")
if not n:
    sys.exit("Nessuna tessera letta")
print(f"{n} tessere controllate, nessuna postazione")

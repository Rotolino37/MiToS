"""Prepara il file stradale per ricerca e percorsi senza rete: AREA-AAAAMMGG.strade
Uso: strade.py DATI.osm.pbf USCITA.strade NOME_AREA AAAAMMGG
Dati © OpenStreetMap contributors, ODbL. Coordinate in unità mondo: 32768 * 4096, le stesse della mappa.

Formato (little endian): "MITOSTR1", numero di sezioni, poi per ognuna posizione e lunghezza in byte. Sezioni:
 0 nodi x,y  1 primo tratto per nodo  2 tratti che toccano il nodo (tratto*2, +1 se parte da qui)  3 tratti a,b,geometria,nome  4 tratti lunghezza dm, attributi
 5 geometria (scarti a 16 bit)  6 inizio nomi  7 nomi  8 divieti di svolta (arco, tratto, tipo)  9 griglia  10 inizio celle  11 celle
 12 voci di ricerca (testo, testo semplice, x, y, tipo, primo civico)  13 testi  14 testi semplici  15 civici (numero, x, y)
 16 controlli (x, y, tipo, limite, direzione, tratto)  17 descrizione  18 nodi: 1 semaforo
Attributi: classe 4 bit, segni 9 bit, limite 8 bit, velocità 8 bit, limite stimato 1 bit, vietato in avanti, vietato indietro."""
import json, math, os, re, struct, sys, time, unicodedata
from collections import defaultdict
import numpy as np
import osmium, shapely
from osmium.osm import NODE, WAY, RELATION
from scipy.sparse import coo_matrix
from scipy.sparse.csgraph import connected_components
from scipy.spatial import cKDTree
from limiti import stima

PBF, OUT, AREA, DATA = sys.argv[1:5]
RETE = AREA == "rete"  # sole strade principali di tutte le aree, per i viaggi da una mappa all'altra: niente ricerca
QUI = os.path.dirname(os.path.abspath(__file__))
MONDO = 32768 * 4096
T0 = time.time()


def dico(*a): print(f"{time.time()-T0:6.0f} s ", *a, flush=True)


def mondo(lon, lat):
    s = np.sin(np.radians(lat))
    return np.rint((np.asarray(lon) + 180) / 360 * MONDO).astype(np.int64), np.rint((.5 - np.log((1 + s) / (1 - s)) / (4 * math.pi)) * MONDO).astype(np.int64)


def semplice(s):
    s = unicodedata.normalize("NFD", s.lower())
    s = "".join(c for c in s if not unicodedata.combining(c))
    return re.sub(r"[^a-z0-9]+", " ", s.replace("ß", "ss").replace("đ", "d").replace("ł", "l").replace("ø", "o")).strip()


CLASSI = {"motorway": 0, "trunk": 1, "primary": 2, "secondary": 3, "tertiary": 4, "unclassified": 5, "residential": 6, "living_street": 7, "service": 8, "road": 5}
SVINCOLO, ROTONDA, PEDAGGIO, GALLERIA, TRAGHETTO, ISOLATO, RISERVATA, STERRATA = 1, 2, 4, 8, 16, 32, 64, 128
VEL = [115, 95, 72, 62, 52, 42, 28, 12, 12]
VEL_CITTA = [100, 70, 40, 36, 32, 28, 25, 12, 12]
CHIUSO = {"no", "private", "agricultural", "forestry", "delivery", "permit", "emergency", "psv", "bus", "customers", "military"}
IMPLICITI = {"it:urban": 50, "it:rural": 90, "it:trunk": 110, "it:motorway": 130, "it:living_street": 10, "si:urban": 50, "si:rural": 90, "si:trunk": 110, "si:motorway": 130,
             "hr:urban": 50, "hr:rural": 90, "hr:trunk": 110, "hr:motorway": 130, "ch:urban": 50, "ch:rural": 80, "ch:trunk": 100, "ch:motorway": 120, "at:urban": 50, "at:rural": 100, "at:motorway": 130}


def accesso(t):
    for k in ("motorcar", "motor_vehicle", "vehicle", "access"):
        v = t.get(k)
        if v: return v
    return ""


def limite(t):
    for k in ("maxspeed", "maxspeed:forward", "maxspeed:type", "source:maxspeed", "zone:traffic", "zone:maxspeed"):
        v = t.get(k)
        if not v: continue
        v = v.lower()
        m = re.match(r"^(\d{1,3})( ?km/h)?$", v)
        if m and 5 <= int(m[1]) <= 150: return int(m[1])
        if v in IMPLICITI: return IMPLICITI[v]
        m = re.match(r"^[a-z]{2}:(?:zone)?:?(\d\d)$", v)
        if m: return int(m[1])
    return 0


# le relazioni complete si portano dietro strade lontane: si tiene il riquadro dell'area, con un margine
def riquadro(fa):
    g = json.load(open(fa)); return shapely.union_all([shapely.from_geojson(json.dumps(f.get("geometry", f))) for f in g.get("features", [g])]).buffer(.05).bounds


fa = [os.path.join(QUI, "aree", x) for x in os.listdir(os.path.join(QUI, "aree")) if x.endswith(".geojson") and (RETE or x == AREA + ".geojson")]
if fa: RX = np.array([riquadro(x) for x in fa]); RX = (*RX[:, :2].min(0), *RX[:, 2:].max(0))
else: RX = (-180, -90, 180, 90)


def dentro(x, y): return RX[0] < x < RX[2] and RX[1] < y < RX[3]


# ---------------------------------------------------------------- strade
vie = []      # attributi, primo e ultimo punto negli array
idn, lon, lat = [], [], []
sole_nome = []  # strade pedonali: servono solo alla ricerca
for w in osmium.FileProcessor(PBF, NODE | WAY).with_locations().with_filter(osmium.filter.EntityFilter(WAY)).with_filter(osmium.filter.KeyFilter("highway", "route")):
    t = w.tags
    h = t.get("highway")
    acc = accesso(t)
    if h is None:
        if t.get("route") != "ferry" or acc not in ("yes", "designated") and t.get("motor_vehicle") != "yes" and t.get("motorcar") != "yes": continue
        cl, segni = 5, TRAGHETTO
    else:
        base = h[:-5] if h.endswith("_link") else h
        if base == "pedestrian" and t.get("name"):
            p = [(n.lon, n.lat) for n in w.nodes if n.location.valid()]
            if p and dentro(*p[0]): sole_nome.append((t.get("name"), *p[len(p) // 2]))
            continue
        if base == "track" and acc in ("yes", "designated"): base, extra = "service", STERRATA
        elif base not in CLASSI: continue
        else: extra = 0
        if acc in CHIUSO or t.get("area") == "yes": continue
        if base == "service" and t.get("service") in ("driveway", "parking_aisle", "drive-through", "emergency_access", "slipway", "bus"): continue
        cl = CLASSI[base]
        segni = extra | (SVINCOLO if h.endswith("_link") else 0) | (RISERVATA if acc == "destination" else 0)
        if t.get("surface") in ("unpaved", "gravel", "ground", "dirt", "grass", "earth", "mud", "sand", "fine_gravel", "pebblestone"): segni |= STERRATA
    if t.get("junction") in ("roundabout", "circular"): segni |= ROTONDA
    if t.get("toll") == "yes": segni |= PEDAGGIO
    if t.get("tunnel") in ("yes", "building_passage"): segni |= GALLERIA
    ow = t.get("oneway")
    verso = 1 if ow in ("yes", "1", "true") else -1 if ow == "-1" else 0 if ow in ("no", "reversible") else 1 if segni & ROTONDA or cl == 0 else 0
    p = [(n.ref, n.lon, n.lat) for n in w.nodes if n.location.valid()]
    if len(p) < 2 or not (dentro(*p[0][1:]) or dentro(*p[-1][1:])): continue
    if segni & TRAGHETTO and not (dentro(*p[0][1:]) and dentro(*p[-1][1:])): continue  # linee verso altri paesi
    des = "; ".join(x for x in (t.get("destination:ref"), t.get("destination")) if x) if segni & SVINCOLO or cl < 2 else ""
    a = len(idn)
    for q in p: idn.append(q[0]); lon.append(q[1]); lat.append(q[2])
    vie.append((w.id, cl, segni, verso, limite(t), t.get("name") or t.get("official_name") or "", t.get("ref") or "", des[:90], a, len(idn)))
dico(len(vie), "strade,", len(idn), "punti")
idn = np.array(idn, np.int64); X, Y = mondo(np.array(lon), np.array(lat)); lon = lat = None

# ---------------------------------------------------------------- punti con attributi, luoghi, civici
CAT = ["fuel", "parking", "charging_station", "cafe", "bar", "restaurant", "fast_food", "ice_cream", "pharmacy", "hospital", "supermarket", "convenience", "hotel", "bank", "atm", "museum", "car_repair",
       "tobacco", "station", "library", "theatre", "cinema", "police", "post_office", "stadium", "university", "marketplace", "townhall", "attraction", "school", "airport", "mall", "shop", "place"]
ICAT = {c: i for i, c in enumerate(CAT)}
SENZA_NOME = {"fuel", "parking", "charging_station", "atm", "police", "post_office", "pharmacy", "hospital"}
LUOGO = {"city": 0, "town": 1, "village": 2, "suburb": 3, "quarter": 4, "hamlet": 4, "neighbourhood": 5, "isolated_dwelling": 6, "locality": 6, "island": 3}


def categoria(t):
    a, s, u = t.get("amenity"), t.get("shop"), t.get("tourism")
    if a in ICAT and a not in ("place", "shop"):
        if a == "parking" and (t.get("access") in CHIUSO or t.get("parking") in ("street_side", "lane")): return None
        return a
    if a == "pub": return "bar"
    if a == "clinic": return "hospital"
    if a in ("college", "kindergarten"): return "school"
    if s in ("supermarket", "convenience", "car_repair", "tobacco", "mall"): return s
    if s: return "shop"
    if u in ("hotel", "motel", "guest_house", "hostel", "apartment", "bed_and_breakfast"): return "hotel"
    if u in ("museum", "attraction"): return u
    if u in ("theme_park", "zoo", "viewpoint", "gallery", "camp_site"): return "attraction"
    if t.get("railway") in ("station", "halt"): return "station"
    if t.get("aeroway") == "aerodrome": return "airport"
    if t.get("leisure") in ("stadium", "sports_centre", "park"): return "stadium" if t.get("leisure") != "park" else "attraction"
    if t.get("historic") in ("castle", "monument", "ruins", "archaeological_site"): return "attraction"
    if a in ("place_of_worship", "community_centre", "nightclub", "veterinary", "doctors", "dentist", "driving_school", "car_wash", "car_rental", "public_building", "fire_station", "courthouse", "arts_centre"): return "place"
    if t.get("office") or t.get("man_made") == "works" or t.get("craft"): return "place"
    return None


semafori, blocchi, camere = set(), set(), {}
poi, luoghi, civici = [], [], []
CHIAVI = ("highway", "barrier", "amenity", "shop", "tourism", "place", "railway", "aeroway", "leisure", "historic", "office", "man_made", "craft", "addr:housenumber")


def raccogli(t, x, y, area):
    if not dentro(x, y): return
    n = t.get("housenumber") or t.get("addr:housenumber")
    v = t.get("addr:street") or t.get("addr:place")
    if n and v: civici.append((v, n, x, y))
    if t.get("place") in LUOGO and t.get("name") and not area: luoghi.append((t.get("name"), LUOGO[t.get("place")], x, y))
    c = categoria(t)
    if c:
        nome = t.get("name") or t.get("brand") or t.get("operator") or ""
        if nome or c in SENZA_NOME: poi.append((nome[:80], ICAT[c], x, y, (v + (" " + n if n else "")) if v else ""))


for n in osmium.FileProcessor(PBF, NODE).with_filter(osmium.filter.KeyFilter(*CHIAVI)):
    t = n.tags
    h, b = t.get("highway"), t.get("barrier")
    if h == "traffic_signals" or h == "crossing" and t.get("crossing") == "traffic_signals": semafori.add(n.id)
    if h == "speed_camera":
        camere[n.id] = [n.lon, n.lat, 0, limite(t), -1]  # "direction" è usata in due sensi opposti: non è affidabile
    if b in ("bollard", "block", "jersey_barrier", "log", "debris", "chain", "planter", "gate", "lift_gate", "swing_gate"):
        a = accesso(t)
        if a in CHIUSO or b in ("bollard", "block", "jersey_barrier", "log", "debris", "planter") and a not in ("yes", "designated", "permissive"): blocchi.add(n.id)
    raccogli(t, n.lon, n.lat, False)
dico(len(semafori), "semafori,", len(camere), "postazioni,", len(blocchi), "blocchi")

vf = shapely.from_wkb
comuni, abitato = [], []
fab = osmium.geom.WKBFactory()
fp = osmium.FileProcessor(PBF).with_locations().with_areas(osmium.filter.KeyFilter("boundary", "landuse", "place")).with_filter(osmium.filter.KeyFilter("boundary", "landuse", *CHIAVI[2:]))
for o in fp:
    t = o.tags
    if o.is_area():
        if t.get("boundary") == "administrative" and t.get("admin_level") == "8" and t.get("name"):
            try: comuni.append((t.get("name"), vf(bytes.fromhex(fab.create_multipolygon(o)))))
            except Exception: pass
        elif t.get("landuse") in ("residential", "commercial", "retail", "industrial"):
            try: abitato.append(vf(bytes.fromhex(fab.create_multipolygon(o))))
            except Exception: pass
    elif o.is_way() and (t.get("addr:housenumber") or categoria(t)):
        p = [(n.lon, n.lat) for n in o.nodes if n.location.valid()]
        if p: raccogli(t, sum(q[0] for q in p) / len(p), sum(q[1] for q in p) / len(p), True)
dico(len(comuni), "comuni,", len(abitato), "zone abitate,", len(poi), "luoghi di interesse,", len(luoghi), "località,", len(civici), "civici")

# controlli e divieti dalle relazioni
rel_div, rel_ctl = [], []
for r in osmium.FileProcessor(PBF, RELATION).with_filter(osmium.filter.TagFilter(("type", "restriction"), ("type", "enforcement"))):
    t = r.tags
    if t.get("type") == "restriction":
        k = t.get("restriction:motorcar") or t.get("restriction") or ""
        if not re.match(r"^(no|only)_", k) or "motorcar" in (t.get("except") or ""): continue
        f = [m.ref for m in r.members if m.role == "from" and m.type == "w"]; v = [m.ref for m in r.members if m.role == "via"]; vt = [m.type for m in r.members if m.role == "via"]; d = [m.ref for m in r.members if m.role == "to" and m.type == "w"]
        if f and d and vt == ["n"]: rel_div += [(a, v[0], b, 0 if k[0] == "n" else 1) for a in f for b in d]
    else:
        tipo = {"maxspeed": 0, "traffic_signals": 1, "average_speed": 2}.get(t.get("enforcement"))
        if tipo is not None: rel_ctl.append((tipo, limite(t), [(m.role, m.ref) for m in r.members if m.type == "n"]))
serve = {x for c in rel_ctl for _, x in c[2]}
punti_ctl = {}
if serve:
    for n in osmium.FileProcessor(PBF, NODE).with_filter(osmium.filter.IdFilter(serve)): punti_ctl[n.id] = (n.lon, n.lat)
for tipo, lim, m in rel_ctl:
    ruoli = defaultdict(list)
    for ruolo, x in m:
        if x in punti_ctl: ruoli[ruolo].append(x)
    dev = ruoli.get("from" if tipo == 2 else "device") or ruoli.get("device") or []
    for x in dev:
        px, py = punti_ctl[x]; d = -1
        da = ruoli.get("from", [])
        if tipo != 2 and da and da[0] != x: d = int(math.degrees(math.atan2((px - punti_ctl[da[0]][0]) * math.cos(math.radians(py)), py - punti_ctl[da[0]][1]))) % 360
        v = camere.get(x)
        camere[x] = [px, py, tipo, lim or (v[3] if v else 0), d if d >= 0 else (v[4] if v else -1)]

# ---------------------------------------------------------------- grafo
conta = defaultdict(int)
u, inv, c = np.unique(idn, return_inverse=True, return_counts=True)
estremo = np.zeros(len(u), bool)
for v in vie: estremo[inv[v[8]]] = estremo[inv[v[9] - 1]] = True
nodo = estremo | (c > 1)
s = np.isin(u, np.fromiter(semafori, np.int64, len(semafori))); nodo |= s
bl = np.isin(u, np.fromiter(blocchi, np.int64, len(blocchi))); nodo |= bl
num = np.full(len(u), -1, np.int64)
NX, NY, NS = [], [], []
prima_pos = np.zeros(len(u), np.int64); prima_pos[inv[::-1]] = np.arange(len(inv))[::-1]


def nuovo(k):
    NX.append(int(X[prima_pos[k]])); NY.append(int(Y[prima_pos[k]])); NS.append(1 if s[k] else 0); return len(NX) - 1


nomi, inomi = ["\t\t"], {"\t\t": 0}
SA, SB, SG, SN, SL, SAT, SVIA, SVERSO = [], [], [], [], [], [], [], []
geo = []
MU = 40075016.686 / MONDO
di_via = defaultdict(list)
albero = shapely.STRtree(abitato) if abitato else None
mezzi = []


def testo(n, r, d):
    k = f"{n}\t{r}\t{d}"
    if k not in inomi: inomi[k] = len(nomi); nomi.append(k)
    return inomi[k]


for iv, (wid, cl, segni, verso, lim, nome, ref, des, a, b) in enumerate(vie):
    k = inv[a:b]; q = nodo[k]; xs, ys = X[a:b].tolist(), Y[a:b].tolist(); tag = np.flatnonzero(q).tolist(); inome = testo(nome, ref, des)
    for i, j in zip(tag[:-1], tag[1:]):
        def capo(z):
            z = k[z]
            if bl[z]: return nuovo(z)      # blocco: i due lati non comunicano
            if num[z] < 0: num[z] = nuovo(z)
            return int(num[z])
        na, nb = capo(i), capo(j)
        L = 0; px, py = xs[i], ys[i]; g0 = len(geo)
        for z in range(i + 1, j + 1):
            dx, dy = xs[z] - px, ys[z] - py
            L += math.hypot(dx, dy)
            passi = max(1, math.ceil(max(abs(dx), abs(dy)) / 32000))
            for m in range(1, passi + (0 if z == j else 1)):
                qx, qy = round(dx * m / passi), round(dy * m / passi); wx, wy = round(dx * (m - 1) / passi), round(dy * (m - 1) / passi)
                geo.append((qx - wx) | 0); geo.append((qy - wy) | 0)
            px, py = xs[z], ys[z]
        la = math.atan(math.sinh(math.pi * (1 - 2 * ys[i] / MONDO)))
        SL.append(max(1, round(L * MU * math.cos(la) * 10)))
        SA.append(na); SB.append(nb); SG.append(g0 // 2); SN.append(inome); SAT.append((cl, segni, lim)); SVIA.append(iv); SVERSO.append(verso)
        di_via[wid].append(len(SA) - 1)
        m = (i + j) // 2; mezzi.append((xs[m], ys[m]) if j - i > 1 else ((xs[i] + xs[j]) / 2, (ys[i] + ys[j]) / 2))
# traghetti: gli imbarchi spesso non toccano le strade tenute (piazzali chiusi, strade minori). Si collegano alla strada più vicina
def collega():
    fer = [i for i, x in enumerate(SAT) if x[1] & TRAGHETTO]; ter = np.array([not x[1] & TRAGHETTO for x in SAT])
    if not fer or not ter.any(): return
    a, b, v = np.array(SA), np.array(SB), np.array(SVERSO); f1, f2 = ter & (v >= 0), ter & (v <= 0); n = len(NX)
    r, d = np.concatenate([a[f1], b[f2]]), np.concatenate([b[f1], a[f2]])
    _, et = connected_components(coo_matrix((np.ones(len(r), np.int8), (r, d)), shape=(n, n)), directed=True, connection="strong")
    q = np.bincount(et)[et]; grande = np.zeros(n, bool); cl = np.array([x[0] for x in SAT])
    for i in (a, b): grande[i[ter & (cl <= 2)]] = True
    ok = np.flatnonzero(q >= 5); x, y = np.array(NX, float), np.array(NY, float)
    if not len(ok): return
    fattore = np.where(q >= 300, 1, np.where(q >= 30, 1.5, 3))[ok] * np.where(grande[ok] | (not RETE), 1, 2)
    grado = defaultdict(int); fatti = 0
    for i in fer: grado[SA[i]] += 1; grado[SB[i]] += 1
    for k, g in grado.items():
        if q[k] >= 5: continue
        mu = MU * math.cos(math.atan(math.sinh(math.pi * (1 - 2 * y[k] / MONDO))))
        l = np.hypot(x[ok] - x[k], y[ok] - y[k]) * mu; l[l > (600 if g > 1 else 3000)] = 1e12
        j = int(np.argmin(l * fattore))
        if l[j] > 1e9: continue
        z = int(ok[j])
        SA.append(k); SB.append(z); SG.append(len(geo) // 2); SN.append(0); SL.append(max(1, round(l[j] * 10)))
        SAT.append((2 if RETE else 5, 0, 30)); SVIA.append(-1); SVERSO.append(0); mezzi.append(((x[k] + x[z]) / 2, (y[k] + y[z]) / 2)); fatti += 1
    dico(len(fer), "tratti di traghetto,", fatti, "imbarchi collegati")


collega()
M, N = len(SA), len(NX)
SG.append(len(geo) // 2)
dico(M, "tratti,", N, "incroci,", len(geo) // 2, "punti di forma,", len(nomi), "nomi")


def gradi(x, y): return x / MONDO * 360 - 180, np.degrees(np.arctan(np.sinh(np.pi * (1 - 2 * y / MONDO))))


mezzi = np.array(mezzi, float); mlon, mlat = gradi(mezzi[:, 0], mezzi[:, 1])
urb = np.zeros(M, bool)
if albero is not None: urb[albero.query(shapely.points(mlon, mlat), predicate="within")[0]] = True
if AREA == "svizzera": FUORI = [120, 100, 80, 80, 80, 80, 50, 20, 50]
else: FUORI = [130, 110, 90, 90, 90, 70, 50, 30, 50]
SA, SB = np.array(SA, np.int64), np.array(SB, np.int64); SV = np.array(SVERSO)

# isole: quello che non si raggiunge e lascia non va scelto come partenza o arrivo
av, ind = SV >= 0, SV <= 0
r = np.concatenate([SA[av], SB[ind]]); d = np.concatenate([SB[av], SA[ind]])
_, et = connected_components(coo_matrix((np.ones(len(r), np.int8), (r, d)), shape=(N, N)), directed=True, connection="strong")
quanti = np.bincount(et); isola = (et[SA] != et[SB]) | (quanti[et[SA]] < 300)  # le isole vere hanno più di 300 incroci
dico(f"rete principale {100 * (1 - isola.mean()):.1f}% dei tratti")
AT = np.zeros(M, np.int64); noti = 0
regola = lambda cl, segni, i: (50 if urb[i] and cl else FUORI[cl]) if cl < 7 and not segni & SVINCOLO else 0 if segni & SVINCOLO else FUORI[cl]
qa = np.array(SAT, np.int64); nv_ = [nomi[i].split("\t") for i in SN]
punti = lambda l, i: np.stack(mondo(np.array([q[i] for q in l]), np.array([q[i + 1] for q in l])), 1) if l else []
lg = [q for q in luoghi if q[1] <= 4]
NUOVI = stima(np.stack([NX, NY], 1), SA, SB, np.array(SL) / 10, qa[:, 0], qa[:, 1] | isola * ISOLATO, SV != 0, qa[:, 2], np.array([regola(c, g, i) for i, (c, g, _) in enumerate(SAT)]), [q[0] for q in nv_], [q[1] for q in nv_],
              punti(civici, 2), punti(poi, 2), punti(lg, 2), [q[1] for q in lg], MU * math.cos(math.radians(float(np.median(mlat)))), [30, 50, 60, 80, 100] if AREA == "svizzera" else [30, 50, 70, 90, 110], dico)
for i, (cl, segni, lim) in enumerate(SAT):
    stim = 0
    if segni & TRAGHETTO: vel = 14
    else:
        if lim: noti += 1
        else:
            stim = 1; lim = regola(cl, segni, i)
        vel = (VEL_CITTA if urb[i] else VEL)[cl]
        if lim: vel = min(vel, max(8, lim * .92))
        if segni & SVINCOLO: vel = min(vel, 48 if cl < 2 else 34)
        if segni & ROTONDA: vel = min(vel, 26)
        if segni & STERRATA: vel = min(vel, 16)
    if stim and NUOVI[i]: lim = int(NUOVI[i])  # solo il limite mostrato: i tempi e la scelta dei percorsi restano quelli della regola
    if isola[i]: segni |= ISOLATO
    AT[i] = cl | segni << 4 | (lim if not segni & TRAGHETTO else 0) << 13 | max(1, round(vel)) << 21 | stim << 29
dico(f"limiti segnati {100 * noti / M:.0f}% dei tratti")

AT |= (~av).astype(np.int64) << 30 | (~ind).astype(np.int64) << 31
# tratti che toccano ogni nodo
arco = np.concatenate([np.arange(M) * 2 + 1, np.arange(M) * 2]); da = np.concatenate([SA, SB])
o = np.lexsort((arco, da)); arco, da = arco[o], da[o]
PRIMO = np.zeros(N + 1, np.int64); np.add.at(PRIMO, da + 1, 1); PRIMO = np.cumsum(PRIMO)

# divieti di svolta
DIV = set(); pos_u = {int(x): i for i, x in enumerate(u)} if rel_div else {}
for f, via, to, tipo in rel_div:
    k = pos_u.get(via)
    if k is None or num[k] < 0: continue
    n = int(num[k]); tt = [i for i in di_via.get(to, ()) if n in (SA[i], SB[i])]
    for i in di_via.get(f, ()):
        for verso, arrivo in ((1, SB[i]), (0, SA[i])):
            if arrivo == n:
                for j in tt:
                    DIV.add((i * 2 + verso, j, tipo))
DIV = np.array(sorted(DIV), np.int64).reshape(-1, 3)
dico(len(DIV), "divieti di svolta")

# griglia
CELLA = 8192 if RETE else 2048
NX, NY = np.array(NX, np.int64), np.array(NY, np.int64); GEO = np.array(geo, np.int64).reshape(-1, 2)
gx0, gy0 = int(NX.min()) - 4 * CELLA, int(NY.min()) - 4 * CELLA
gw, gh = int((NX.max() + 4 * CELLA - gx0) // CELLA + 1), int((NY.max() + 4 * CELLA - gy0) // CELLA + 1)
celle, tr = [], []
SGa = np.array(SG, np.int64)
for i in range(M):
    x, y = int(NX[SA[i]]), int(NY[SA[i]]); tocca = set(); fine = (int(NX[SB[i]]), int(NY[SB[i]])); p = [(x, y)]
    for dx, dy in GEO[SGa[i]:SGa[i + 1]].tolist(): x += dx; y += dy; p.append((x, y))
    p.append(fine)
    for (xa, ya), (xb, yb) in zip(p, p[1:]):
        n = max(1, math.ceil(max(abs(xb - xa), abs(yb - ya)) / CELLA * 1.5))
        for q in range(n + 1): tocca.add((int(ya + (yb - ya) * q / n - gy0) // CELLA) * gw + int(xa + (xb - xa) * q / n - gx0) // CELLA)
    for z in tocca:
        if 0 <= z < gw * gh: celle.append(z); tr.append(i)
celle, tr = np.array(celle, np.int64), np.array(tr, np.int64); o = np.argsort(celle, kind="stable"); celle, tr = celle[o], tr[o]
CP = np.zeros(gw * gh + 1, np.int64); np.add.at(CP, celle + 1, 1); CP = np.cumsum(CP)
dico("griglia", gw, "x", gh, len(tr))

# ---------------------------------------------------------------- ricerca
ac = shapely.STRtree([g for _, g in comuni]) if comuni else None


def comune(x, y):
    x, y = np.asarray(x, float), np.asarray(y, float); r = [""] * len(x)
    if ac is not None and len(x):
        for i, j in ac.query(shapely.points(x, y), predicate="within").T: r[i] = comuni[j][0]
    return r


gruppi = defaultdict(list)
cm = comune(mlon, mlat)
for i in range(M):
    if SVIA[i] < 0: continue
    n = vie[SVIA[i]][5] or (vie[SVIA[i]][6] if SAT[i][0] < 5 else "")
    if n: gruppi[(n, cm[i])].append((mezzi[i][0], mezzi[i][1], SL[i]))
if sole_nome:
    sx, sy = mondo(np.array([q[1] for q in sole_nome]), np.array([q[2] for q in sole_nome]))
    for q, z, a, b in zip(sole_nome, comune([q[1] for q in sole_nome], [q[2] for q in sole_nome]), sx, sy): gruppi[(q[0], z)].append((a, b, 1))
voci = []
if RETE: gruppi, luoghi, poi, civici = {}, [], [], []
di_comune = defaultdict(list); omonime = 0
lz = [q[0] for q in luoghi if q[1] <= 5]
lt = cKDTree(np.stack(mondo(np.array([q[2] for q in luoghi if q[1] <= 5]), np.array([q[3] for q in luoghi if q[1] <= 5])), 1)) if lz else None


def pezzi(q):
    """Vie con lo stesso nome nello stesso comune ma lontane più di 1,5 km tra loro: sono vie diverse. La più lunga per prima."""
    if len(q) < 2 or np.hypot(*(q[:, :2].max(0) - q[:, :2].min(0))) < 1500 / .21: return [q]
    e = connected_components(cKDTree(q[:, :2]).sparse_distance_matrix(cKDTree(q[:, :2]), 1500 / .21, output_type="coo_matrix"), directed=False)[1]
    return sorted((q[e == i] for i in range(e.max() + 1)), key=lambda x: -x[:, 2].sum())


for (n, z), p in gruppi.items():
    tutti = np.array(p, float)
    for i, q in enumerate(pezzi(tutti)):
        cx, cy = np.average(q[:, 0], weights=q[:, 2]), np.average(q[:, 1], weights=q[:, 2]); k = np.argmin(np.hypot(q[:, 0] - cx, q[:, 1] - cy))
        zona = ""
        if i and lt is not None:
            d, j = lt.query(q[k, :2])
            if d < 3000 / .21 and lz[j] != z: zona = lz[j]
        omonime += i > 0
        voci.append((n, f"{zona}, {z}" if zona and z else z, int(q[k, 0]), int(q[k, 1]), 1000))
        if i or len(tutti) > len(q): di_comune[(semplice(n), z)].append(len(voci) - 1)
nv = len(voci)
if luoghi:
    a, b = mondo(np.array([q[2] for q in luoghi]), np.array([q[3] for q in luoghi]))
    for q, z, x, y in zip(luoghi, comune([q[2] for q in luoghi], [q[3] for q in luoghi]), a, b): voci.append((q[0], z if z != q[0] else "", int(x), int(y), 2000 + q[1]))
if poi:
    a, b = mondo(np.array([q[2] for q in poi]), np.array([q[3] for q in poi])); visti = set()
    for q, z, x, y in zip(poi, comune([q[2] for q in poi], [q[3] for q in poi]), a, b):
        k = (q[0], q[1], int(x) >> 8, int(y) >> 8)      # lo stesso posto segnato come punto e come edificio
        if q[0] and k in visti: continue
        visti.add(k); voci.append((q[0], ", ".join(x for x in (q[4], z) if x), int(x), int(y), q[1]))
# civici: alla via con lo stesso nome nello stesso comune, altrimenti alla più vicina entro 3 km
indice, solo = {}, defaultdict(list)
for i, v in enumerate(voci):
    if 1000 <= v[4] < 3000: indice.setdefault((semplice(v[0]), v[1] if v[4] == 1000 else v[1] or v[0]), i); solo[semplice(v[0])].append(i)
CIV = []; persi = 0
if civici:
    a, b = mondo(np.array([q[2] for q in civici]), np.array([q[3] for q in civici]))
    for q, z, x, y in zip(civici, comune([q[2] for q in civici], [q[3] for q in civici]), a.tolist(), b.tolist()):
        m = re.match(r"\s*(\d{1,5})\s*[/ -]?\s*([a-zA-Z]?)", q[1])
        if not m: continue
        k = semplice(q[0]); i = indice.get((k, z))
        if (k, z) in di_comune: i = min(di_comune[(k, z)], key=lambda j: math.hypot(voci[j][2] - x, voci[j][3] - y))
        if i is None:
            l = [(math.hypot(voci[j][2] - x, voci[j][3] - y), j) for j in solo.get(k, ())]
            if l and min(l)[0] < 3000 / .21: i = min(l)[1]
        if i is None: persi += 1; continue
        CIV.append((i, int(m[1]) | (ord(m[2].lower()) - 96 if m[2] else 0) << 20, x, y))
CIV = sorted(set(CIV))
dico(omonime, "vie omonime separate"); dico(len(voci), "voci di ricerca,", len(CIV), "civici,", persi, "civici senza via")
tdis, tsem, tab = bytearray(), bytearray(), []
pc = 0
for i, (n, z, x, y, k) in enumerate(voci):
    while pc < len(CIV) and CIV[pc][0] < i: pc += 1
    tab += [len(tdis), len(tsem), x, y, k, pc]
    tdis += f"{n}\t{z}\n".encode(); tsem += (semplice(n) + "|" + semplice(z) + "\n").encode()
tab += [len(tdis), len(tsem), 0, 0, 0, len(CIV)]

# ---------------------------------------------------------------- postazioni di controllo, mai in Svizzera e lungo il suo confine
ch = shapely.union_all([shapely.from_geojson(json.dumps(f["geometry"] if "geometry" in f else f)) for f in (lambda g: g.get("features", [g]))(json.load(open(os.path.join(QUI, "aree", "svizzera.geojson"))))]).buffer(.03)
SEG_P = {}


def vicino(x, y, raggio=3):
    cx, cy = (x - gx0) // CELLA, (y - gy0) // CELLA; m = (1e18, -1)
    for a in range(cx - 1, cx + 2):
        for b in range(cy - 1, cy + 2):
            if 0 <= a < gw and 0 <= b < gh:
                z = b * gw + a
                for i in tr[CP[z]:CP[z + 1]].tolist():
                    px, py = int(NX[SA[i]]), int(NY[SA[i]]); p = [(px, py)]
                    for dx, dy in GEO[SGa[i]:SGa[i + 1]].tolist(): px += dx; py += dy; p.append((px, py))
                    p.append((int(NX[SB[i]]), int(NY[SB[i]])))
                    for (xa, ya), (xb, yb) in zip(p, p[1:]):
                        l = (xb - xa) ** 2 + (yb - ya) ** 2; t = 0 if not l else max(0, min(1, ((x - xa) * (xb - xa) + (y - ya) * (yb - ya)) / l))
                        d = math.hypot(xa + (xb - xa) * t - x, ya + (yb - ya) * t - y)
                        # a parità di posto vince la strada più importante
                        d += SAT[i][0] * 8
                        if d < m[0]: m = (d, i)
    return m


ctl = []
for px, py, tipo, lim, d in camere.values():
    if ch.contains(shapely.Point(px, py)): continue
    x, y = (int(q[0]) for q in mondo(np.array([px]), np.array([py]))); dist, i = vicino(x, y)
    if i >= 0 and dist < 60 / .21:
        if not lim and not AT[i] >> 29 & 1: lim = int(AT[i] >> 13 & 255)
        ctl += [x, y, tipo, lim, d, i]
dico(len(ctl) // 6, "controlli usati")

# ---------------------------------------------------------------- scrittura
nb = [q.encode() for q in nomi]; io = np.cumsum([0] + [len(q) for q in nb])
i4 = lambda a: (np.asarray(a, np.int64) & 0xffffffff).astype("<u4").tobytes()
desc = json.dumps({"area": AREA, "data": DATA, "tratti": M, "nodi": N, "voci": len(voci), "civici": len(CIV), "controlli": len(ctl) // 6, "limiti": round(100 * noti / M), "attribuzione": "© OpenStreetMap contributors, ODbL"}, ensure_ascii=False).encode()
sez = [i4(np.stack([NX, NY], 1).ravel()), i4(PRIMO), i4(arco), i4(np.stack([SA, SB, SGa[:-1], np.array(SN)], 1).ravel()), i4(np.stack([np.array(SL), AT], 1).ravel()), np.asarray(GEO.ravel(), "<i2").tobytes(),
       i4(io), b"".join(nb), i4(DIV.ravel()), i4([gx0, gy0, gw, gh, CELLA]), i4(CP), i4(tr), i4(tab), bytes(tdis), bytes(tsem), i4([v for q in CIV for v in q[1:]]), i4(ctl), desc, np.array(NS, np.uint8).tobytes()]
with open(OUT, "wb") as f:
    f.write(b"MITOSTR1" + struct.pack("<i", len(sez))); p = 12 + 8 * len(sez); p += -p % 8; testa = []
    for q in sez: testa.append((p, len(q))); p += len(q); p += -p % 8
    f.write(b"".join(struct.pack("<2i", *q) for q in testa))
    for (q, _), z in zip(testa, sez): f.write(b"\0" * (q - f.tell())); f.write(z)
for q, z in zip("nodi primo archi tratti attributi geometria inomi nomi divieti griglia celle celle2 voci testi semplici civici controlli descr segni".split(), sez): print(f"  {q:10} {len(z)/1e6:7.1f} MB")
print(desc.decode()); dico(f"{os.path.getsize(OUT)/1e6:.0f} MB")

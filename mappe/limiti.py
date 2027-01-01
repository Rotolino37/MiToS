"""Stima il limite delle strade dove OpenStreetMap non lo dice, imparando da quelle dove lo dice nella stessa area:
case e incroci attorno, tipo di strada, distanza dal paese. Resta una stima (bordo grigio): non fa mai scattare avvisi.
Prima si prova su zone tenute da parte: se non batte la regola semplice, tipo di strada per tipo di strada, vale quella."""
import numpy as np
from scipy.spatial import cKDTree
from sklearn.ensemble import HistGradientBoostingClassifier

NOMI = ["autostrada", "superstrada", "primaria", "secondaria", "terziaria", "minore", "residenziale"]
SEGNI_NO = 1 | 16 | 32  # svincoli, traghetti, strade isolate


def _punti(p): return np.asarray(p, float).reshape(-1, 2) if len(p) else np.array([[-1e12, -1e12]])


def stima(nodi, a, b, lung, classe, segni, unico, limite, regola, nome, ref, civici, poi, luoghi, rango, metri, valori, dico=print):
    """lung in metri, limite 0 dove manca, regola = stima semplice. Rende un limite per tratto, 0 dove resta la regola."""
    fuori = np.zeros(len(a), np.int64)
    sel = np.flatnonzero((classe >= 1) & (classe <= 6) & (segni & SEGNI_NO == 0))
    noti = limite[sel] > 0
    if noti.sum() < 5000: dico("limiti: troppo pochi per imparare"); return fuori
    nodi = np.asarray(nodi, float); m = (nodi[a] + nodi[b]) / 2; q = m[sel]; cl = classe[sel]; L = lung[sel]
    alberi = {"nodi": cKDTree(nodi), "civici": cKDTree(_punti(civici)), "poi": cKDTree(_punti(poi)), "case": cKDTree(_punti(m[classe == 6]))}
    conta = lambda k, r: alberi[k].query_ball_point(q, r / metri, return_length=True, workers=-1)
    dl, il = cKDTree(_punti(luoghi)).query(q)
    dritta = np.hypot(*(nodi[a[sel]] - nodi[b[sel]]).T) * metri / np.maximum(L, 1)
    via = np.array([nome[i].lower().startswith(("via ", "viale", "piazza", "corso", "vicolo", "largo", "borgo")) for i in sel])
    X = np.array([cl, unico[sel], segni[sel] & 2 > 0, segni[sel] & 128 > 0, L, dritta, [bool(nome[i]) for i in sel], [bool(ref[i]) for i in sel], via,
                  conta("nodi", 100), conta("nodi", 300), conta("nodi", 800), conta("civici", 50), conta("civici", 150), conta("civici", 500),
                  conta("poi", 150), conta("poi", 500), conta("case", 150), conta("case", 500), np.minimum(dl * metri, 1e5), np.asarray(rango)[il] if len(rango) else np.zeros(len(sel))], np.float32).T
    valori = np.array(valori); vero = valori[np.abs(limite[sel][:, None] - valori).argmin(1)]; vecchia = regola[sel]
    caso = np.random.default_rng(1)

    def impara(su):
        su = np.flatnonzero(su)
        if len(su) > 400000: su = caso.choice(su, 400000, False)
        return HistGradientBoostingClassifier(max_iter=120, max_leaf_nodes=24, learning_rate=.1, min_samples_leaf=60, early_stopping=False, random_state=1).fit(X[su], vero[su], sample_weight=np.minimum(L[su], 500))

    def scegli(h, su):
        P = h.predict_proba(X[su]); v = h.classes_[P.argmax(1)]
        # un 30 sbagliato su una strada qualunque disturba: lì si dice solo se è probabile davvero
        if 30 in h.classes_:
            k = list(h.classes_).index(30); dubbio = (v == 30) & (P[:, k] < .6); P = P.copy(); P[:, k] = 0
            v[dubbio] = h.classes_[P[dubbio].argmax(1)]
        return v

    zona = (np.floor(q[:, 0] * metri / 6000).astype(np.int64) * 7919 + np.floor(q[:, 1] * metri / 6000).astype(np.int64) * 104729) % 5
    prova = np.zeros(len(sel), np.int64)
    for z in range(5):
        te = noti & (zona == z)
        if te.any(): prova[te] = scegli(impara(noti & (zona != z)), te)
    buona = []
    for c in range(1, 7):
        k = noti & (cl == c); w = L[k]
        if w.sum() < 5000: continue
        r = lambda v: [round(100 * w[s].sum() / w.sum()) for s in (v[k] == vero[k], v[k] > vero[k], v[k] < vero[k])]
        p, n = r(vecchia), r(prova); ok = n[0] > p[0]
        if ok: buona.append(c)
        dico(f"limiti, {NOMI[c]}: {w.sum()/1000:.0f} km noti su {L[cl == c].sum()/1000:.0f}; giusta, alta, bassa %: regola {p}, nuova {n}{'' if ok else ', resta la regola'}")
    te = ~noti & np.isin(cl, buona)
    if te.any(): fuori[sel[te]] = scegli(impara(noti), te)
    return fuori

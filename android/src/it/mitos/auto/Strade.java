package it.mitos.auto;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.MappedByteBuffer;
import java.nio.ShortBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Ricerca, percorsi, limiti e controlli da un file .strade (vedi mappe/strade.py), senza rete.
 * Il file resta su disco e si legge a pezzi: in memoria va solo ciò che serve alla richiesta.
 * Niente classi di Android, così si prova anche sul PC. Coordinate in unità mondo, le stesse della mappa.
 */
final class Strade {
    static final double MONDO = 134217728.0;
    static final int SVINCOLO = 1, ROTONDA = 2, PEDAGGIO = 4, GALLERIA = 8, TRAGHETTO = 16, ISOLATO = 32, RISERVATA = 64, STERRATA = 128;

    final String nome;
    final long byteTotali;
    private final MappedByteBuffer tutto;
    private final IntBuffer nodi, primo, tocca, tratti, attr, inNomi, celle, inCella, voci, civici;
    private final ShortBuffer geo;
    private final ByteBuffer nomi, testi, semplici, segni;
    private final int[] divieti, controlli;
    private final int gx, gy, gw, gh, cella, nTratti;
    final int nVoci;
    /** Solo civici ufficiali: niente strade, serve alla ricerca. */
    final boolean soloIndirizzi;
    final String descrizione;
    private final Map<Integer, List<Integer>> ctlTratto = new HashMap<>();
    private int ultimo = -1;

    Strade(File f) throws IOException {
        nome = f.getName();
        soloIndirizzi = nome.endsWith(".civici");
        byteTotali = f.length();
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) { tutto = r.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, f.length()); }
        tutto.order(ByteOrder.LITTLE_ENDIAN);
        byte[] m = new byte[8];
        tutto.get(m);
        if (!"MITOSTR1".equals(new String(m, StandardCharsets.US_ASCII))) throw new IOException("Non è un file stradale: " + nome);
        if (tutto.getInt() < 19) throw new IOException("File stradale vecchio: " + nome);
        nodi = interi(0); primo = interi(1); tocca = interi(2); tratti = interi(3); attr = interi(4);
        geo = pezzo(5).asShortBuffer();
        inNomi = interi(6); nomi = pezzo(7);
        divieti = copia(interi(8));
        int[] g = copia(interi(9));
        gx = g[0]; gy = g[1]; gw = g[2]; gh = g[3]; cella = g[4];
        celle = interi(10); inCella = interi(11); voci = interi(12); testi = pezzo(13); semplici = pezzo(14); civici = interi(15);
        controlli = copia(interi(16));
        ByteBuffer d = pezzo(17);
        byte[] b = new byte[d.remaining()];
        d.get(b);
        descrizione = new String(b, StandardCharsets.UTF_8);
        segni = pezzo(18);
        nTratti = attr.limit() / 2;
        nVoci = voci.limit() / 6 - 1;
        for (int i = 0; i < controlli.length; i += 6) {
            List<Integer> l = ctlTratto.get(controlli[i + 5]);
            if (l == null) ctlTratto.put(controlli[i + 5], l = new ArrayList<>());
            l.add(i);
        }
    }

    private ByteBuffer pezzo(int i) {
        int da = tutto.getInt(12 + i * 8), n = tutto.getInt(16 + i * 8);
        ByteBuffer b = tutto.duplicate();
        b.position(da);
        b.limit(da + n);
        return b.slice().order(ByteOrder.LITTLE_ENDIAN);
    }
    private IntBuffer interi(int i) { return pezzo(i).asIntBuffer(); }
    private static int[] copia(IntBuffer b) { int[] a = new int[b.remaining()]; b.duplicate().get(a); return a; }

    // ------------------------------------------------------------ accesso ai tratti
    private int nx(int n) { return nodi.get(n * 2); }
    private int ny(int n) { return nodi.get(n * 2 + 1); }
    private int da(int s) { return tratti.get(s * 4); }
    private int a(int s) { return tratti.get(s * 4 + 1); }
    private int at(int s) { return attr.get(s * 2 + 1); }
    private int lung(int s) { return attr.get(s * 2); }
    private static int classe(int a) { return a & 15; }
    private static int segni(int a) { return a >> 4 & 511; }
    private static int limite(int a) { return a >> 13 & 255; }
    private static int vel(int a) { return (segni(a) & TRAGHETTO) != 0 ? 28 : a >> 21 & 255; }
    private static boolean stimato(int a) { return (a >> 29 & 1) == 1; }
    /** Arco = tratto * 2 + verso; verso 1 dal primo nodo al secondo. */
    private static boolean aperto(int a, int verso) { return (verso == 1 ? a >> 30 & 1 : a >>> 31) == 0; }
    private int testa(int arco) { return (arco & 1) == 1 ? a(arco >> 1) : da(arco >> 1); }
    private int coda(int arco) { return (arco & 1) == 1 ? da(arco >> 1) : a(arco >> 1); }
    private int geoDa(int s) { return tratti.get(s * 4 + 2); }
    private int geoA(int s) { return s + 1 < nTratti ? tratti.get(s * 4 + 6) : geo.limit() / 2; }

    /** Punti del tratto nel verso dell'arco: x, y, x, y... */
    private int[] punti(int arco) {
        int s = arco >> 1, g0 = geoDa(s), g1 = geoA(s), n = g1 - g0 + 2;
        int[] p = new int[n * 2];
        int x = nx(da(s)), y = ny(da(s));
        p[0] = x; p[1] = y;
        for (int i = g0, k = 2; i < g1; i++, k += 2) { x += geo.get(i * 2); y += geo.get(i * 2 + 1); p[k] = x; p[k + 1] = y; }
        p[n * 2 - 2] = nx(a(s)); p[n * 2 - 1] = ny(a(s));
        if ((arco & 1) == 0) for (int i = 0, j = n - 1; i < j; i++, j--) {
            int tx = p[i * 2], ty = p[i * 2 + 1];
            p[i * 2] = p[j * 2]; p[i * 2 + 1] = p[j * 2 + 1]; p[j * 2] = tx; p[j * 2 + 1] = ty;
        }
        return p;
    }

    private String nomeGrezzo(int i) {
        int p = inNomi.get(i), q = inNomi.get(i + 1);
        byte[] b = new byte[q - p];
        for (int k = 0; k < b.length; k++) b[k] = nomi.get(p + k);
        return new String(b, StandardCharsets.UTF_8);
    }
    private String nomeStrada(int s) {
        String[] n = nomeGrezzo(tratti.get(s * 4 + 3)).split("\t", -1);
        return n[0].isEmpty() ? n[1].replace(";", " / ") : n[1].isEmpty() || classe(at(s)) > 1 ? n[0] : n[1].replace(";", " / ") + " " + n[0];
    }
    private String direzione(int s) { return nomeGrezzo(tratti.get(s * 4 + 3)).split("\t", -1)[2].replaceAll("\\s*;\\s*", ", "); }

    /** Metri per unità alla latitudine di y. */
    static double metri(double y) { return 40075016.686 / MONDO / Math.cosh(Math.PI * (1 - 2 * y / MONDO)); }

    // ------------------------------------------------------------ strada più vicina
    static final class Aggancio { int tratto = -1; double t, x, y, dist = 1e18, punti = 1e18; int arco = -1; double rotta; }

    /** rotta in gradi da nord oppure -1. Tiene conto del senso di marcia, dei sensi unici e della strada di prima. */
    /** Tratti da cui non si esce o dove non si arriva, scoperti cercando: si riparte dalla strada accanto. */
    private Set<Integer> salta, vicolo;
    private boolean vicoloInizio;

    private Aggancio aggancia(double x, double y, double rotta, double raggioM, boolean arrivo) { return aggancia(x, y, rotta, raggioM, arrivo, null); }
    /** via: nome della strada nell'indirizzo. Una casa può essere più vicina al retro di un'altra via: fino a 60 m vince la sua. */
    private Aggancio aggancia(double x, double y, double rotta, double raggioM, boolean arrivo, String via) {
        double mu = metri(y), raggio = raggioM / mu;
        int cx = (int) Math.floor((x - gx) / cella), cy = (int) Math.floor((y - gy) / cella);
        Aggancio m = new Aggancio();
        int max = (int) Math.ceil(raggio / cella);
        Set<Integer> visti = new HashSet<>();
        for (int r = 0; r <= max; r++) {
            if (m.tratto >= 0 && (r - 1) * (double) cella > m.punti) break;
            for (int b = cy - r; b <= cy + r; b++) for (int a = cx - r; a <= cx + r; a++) {
                if (r > 0 && Math.abs(a - cx) != r && Math.abs(b - cy) != r) continue;
                if (a < 0 || b < 0 || a >= gw || b >= gh) continue;
                int z = b * gw + a;
                for (int i = celle.get(z), f = celle.get(z + 1); i < f; i++) {
                    int s = inCella.get(i);
                    if (!visti.add(s) || arrivo && salta != null && salta.contains(s)) continue;
                    int at = at(s), sg = segni(at);
                    if ((sg & TRAGHETTO) != 0 || arrivo && (sg & ISOLATO) != 0) continue;
                    prova(s, at, x, y, rotta, mu, raggio, arrivo, via, m);
                }
            }
        }
        return m;
    }

    private void prova(int s, int at, double x, double y, double rotta, double mu, double raggio, boolean arrivo, String via, Aggancio m) {
        int[] p = punti(s * 2 + 1);
        double lt = 0, fatti = 0, md = 1e18, mt = 0, mx = 0, my = 0, mr = 0;
        for (int k = 2; k < p.length; k += 2) lt += Math.hypot(p[k] - p[k - 2], p[k + 1] - p[k - 1]);
        for (int k = 2; k < p.length; k += 2) {
            double ax = p[k - 2], ay = p[k - 1], dx = p[k] - ax, dy = p[k + 1] - ay, l2 = dx * dx + dy * dy;
            double t = l2 == 0 ? 0 : Math.max(0, Math.min(1, ((x - ax) * dx + (y - ay) * dy) / l2)), qx = ax + dx * t, qy = ay + dy * t, d = Math.hypot(qx - x, qy - y), l = Math.sqrt(l2);
            if (d < md) { md = d; mt = lt == 0 ? 0 : (fatti + l * t) / lt; mx = qx; my = qy; mr = Math.toDegrees(Math.atan2(dx, -dy)); }
            fatti += l;
        }
        if (md > raggio) return;
        double voto = md;
        int verso = aperto(at, 1) ? 1 : 0;
        if (rotta >= 0) {
            double avanti = Math.abs(diff(rotta, mr)), indietro = 180 - avanti, sc = 1e9;
            if (aperto(at, 1)) sc = avanti;
            if (aperto(at, 0) && indietro < sc) { sc = indietro; verso = 0; }
            voto += Math.max(0, sc - 12) * .45 / mu;
            if (ultimo >= 0 && s != ultimo) voto += (!collegata(s) ? 12 : (segni(at) & SVINCOLO) > (segni(at(ultimo)) & SVINCOLO) ? 5 : 0) / mu;
        }
        voto += (arrivo ? 0 : classe(at) > 7 ? 5 / mu : 0);
        if (voto < m.punti && via != null && !stessaVia(via, tratti.get(s * 4 + 3))) voto += 60 / mu;
        if (voto < m.punti) {
            m.punti = voto; m.dist = md * mu; m.tratto = s; m.t = mt; m.x = mx; m.y = my; m.arco = s * 2 + verso; m.rotta = verso == 1 ? mr : (mr + 180);
        }
    }
    private final Map<Integer, String> nomiSemplici = new HashMap<>();
    /** "via rossini" e "via gioachino rossini" sono la stessa: conta la parola più lunga. */
    private boolean stessaVia(String via, int nome) {
        String n = nomiSemplici.get(nome);
        if (n == null) { if (nomiSemplici.size() > 4000) nomiSemplici.clear(); nomiSemplici.put(nome, n = semplice(nomeGrezzo(nome).split("\t", -1)[0])); }
        if (n.isEmpty()) return false;
        if (n.equals(via)) return true;
        String a = "";
        for (String t : via.split(" ")) if (t.length() >= a.length()) a = t;
        return a.length() > 3 && (" " + n + " ").contains(" " + a + " ");
    }
    private int ultimoVerso, attornoA = -1;
    private final Set<Integer> attorno = new HashSet<>();
    /** La strada s si raggiunge da quella di prima proseguendo nello stesso verso, entro 4 incroci o 120 m. Chi non è collegato parte svantaggiato: parallele, cavalcavia, complanari. */
    private boolean collegata(int s) {
        if (attornoA != ultimo * 2 + ultimoVerso) {
            attornoA = ultimo * 2 + ultimoVerso; attorno.clear();
            List<int[]> c = new ArrayList<>();
            c.add(new int[] { attornoA, 0, 0 });
            for (int k = 0; k < c.size() && k < 200; k++) {
                int[] e = c.get(k);
                if (e[1] >= 4 && e[2] > 1200) continue;
                int n = testa(e[0]);
                for (int i = primo.get(n), f = primo.get(n + 1); i < f; i++) {
                    int t = tocca.get(i);
                    if (t >> 1 == e[0] >> 1 || !aperto(at(t >> 1), t & 1) || !attorno.add(t >> 1)) continue;
                    c.add(new int[] { t, e[1] + 1, e[2] + lung(t >> 1) });
                }
            }
        }
        return attorno.contains(s);
    }
    private static double diff(double a, double b) { double d = (b - a) % 360; return d > 180 ? d - 360 : d < -180 ? d + 360 : d; }

    /** Lontananza, in metri, dalla prima strada utile: serve a scegliere il file giusto. */
    double lontananza(double x, double y) { return lontananza(x, y, 4000); }
    double lontananza(double x, double y, double raggio) { Aggancio g = aggancia(x, y, -1, raggio, true); return g.tratto < 0 ? 1e9 : g.dist; }

    /** Strada su cui si sta viaggiando, limite e controlli davanti, senza un percorso attivo. */
    String strada(double x, double y, double rotta, double avanti) {
        Aggancio g = aggancia(x, y, rotta, 45, false);
        if (g.tratto < 0) { ultimo = -1; return "null"; }
        ultimo = g.tratto; ultimoVerso = g.arco & 1;
        int at = at(g.tratto);
        StringBuilder o = new StringBuilder("{\"nm\":").append(q(nomeStrada(g.tratto))).append(",\"c\":").append(classe(at)).append(",\"lim\":").append(limite(at)).append(",\"st\":").append(stimato(at))
            .append(",\"s\":").append(segni(at)).append(",\"x\":").append(Math.round(g.x)).append(",\"y\":").append(Math.round(g.y)).append(",\"r\":").append(Math.round(g.rotta)).append(",\"ctl\":[");
        if (rotta >= 0) {
            double base = -((g.arco & 1) == 1 ? g.t : 1 - g.t) * lung(g.tratto) / 10.0;
            int arco = g.arco;
            boolean primo = true;
            for (int passi = 0; passi < 200 && base < avanti; passi++) {
                List<Integer> l = ctlTratto.get(arco >> 1);
                if (l != null) for (int i : l) if (perMe(i, arco)) {
                    double d = base + lungo(arco, controlli[i], controlli[i + 1]);
                    if (d > -15 && d < avanti) { o.append(primo ? "" : ",").append("[").append(controlli[i + 2]).append(",").append(controlli[i + 3]).append(",").append(Math.round(d)).append(",").append(controlli[i]).append(",").append(controlli[i + 1]).append("]"); primo = false; }
                }
                base += lung(arco >> 1) / 10.0;
                arco = prosegui(arco);
                if (arco < 0) break;
            }
        }
        return o.append("]}").toString();
    }

    /** Metri dall'inizio dell'arco al punto più vicino a x, y. */
    private double lungo(int arco, int x, int y) {
        int[] p = punti(arco);
        double f = 0, md = 1e18, r = 0;
        for (int k = 2; k < p.length; k += 2) {
            double dx = p[k] - p[k - 2], dy = p[k + 1] - p[k - 1], l2 = dx * dx + dy * dy, t = l2 == 0 ? 0 : Math.max(0, Math.min(1, ((x - p[k - 2]) * dx + (y - p[k - 1]) * dy) / l2)), d = Math.hypot(p[k - 2] + dx * t - x, p[k - 1] + dy * t - y), l = Math.sqrt(l2);
            if (d < md) { md = d; r = f + l * t; }
            f += l;
        }
        return r * metri(y);
    }

    /** Il controllo vale per chi viaggia in questo verso? Senza direzione nota vale per tutti e due. */
    private boolean perMe(int i, int arco) {
        int d = controlli[i + 4];
        if (d < 0) return true;
        int[] p = punti(arco);
        return Math.abs(diff(d, Math.toDegrees(Math.atan2(p[p.length - 2] - p[0], -(p[p.length - 1] - p[1]))))) < 80;
    }

    private int prosegui(int arco) {
        int n = testa(arco), nm = tratti.get((arco >> 1) * 4 + 3), cl = classe(at(arco >> 1)), scelto = -1;
        double[] h = uscita(arco);
        double m = 1e9;
        for (int i = primo.get(n), f = primo.get(n + 1); i < f; i++) {
            int t = tocca.get(i);
            if (t >> 1 == arco >> 1) continue;
            int at = at(t >> 1);
            if (!aperto(at, t & 1)) continue;
            double[] k = entrata(t);
            double ang = Math.abs(angolo(h, k));
            if (ang > 60) continue;
            double v = ang + (tratti.get((t >> 1) * 4 + 3) == nm ? 0 : 25) + Math.abs(classe(at) - cl) * 8;
            if (v < m) { m = v; scelto = t; }
        }
        return scelto;
    }

    // ------------------------------------------------------------ svolte
    /** Direzione all'inizio dell'arco, guardando qualche metro avanti. */
    private double[] entrata(int arco) { int[] p = punti(arco); return verso(p, 0, 2, p.length); }
    private double[] uscita(int arco) { int[] p = punti(arco); double[] r = verso(p, p.length - 2, -2, -2); r[0] = -r[0]; r[1] = -r[1]; return r; }
    private static double[] verso(int[] p, int da, int passo, int fine) {
        double l = 0;
        int k = da + passo;
        for (; k != fine; k += passo) { l += Math.hypot(p[k] - p[k - passo], p[k + 1] - p[k - passo + 1]); if (l > 70) break; }
        if (k == fine) k -= passo;
        return new double[]{p[k] - p[da], p[k + 1] - p[da + 1]};
    }
    /** Gradi, positivo a destra (le y crescono verso sud). */
    private static double angolo(double[] a, double[] b) { return Math.toDegrees(Math.atan2(a[0] * b[1] - a[1] * b[0], a[0] * b[0] + a[1] * b[1])); }

    private int cercaDivieto(int arco) {
        int lo = 0, hi = divieti.length / 3;
        while (lo < hi) { int m = (lo + hi) >>> 1; if (divieti[m * 3] < arco) lo = m + 1; else hi = m; }
        return lo < divieti.length / 3 && divieti[lo * 3] == arco ? lo : -1;
    }

    /** Costo in decimi di secondo per passare da un arco al successivo, -1 se vietato. */
    private int svolta(int e, int f, int n, int grado, Scelte q) {
        boolean breve = q.tipo == BREVE;
        if (e >> 1 == f >> 1 && (e & 1) != (f & 1)) return grado == 1 ? 300 : -1;
        int d = cercaDivieto(e);
        if (d >= 0) {
            boolean solo = false, ok = false;
            for (; d < divieti.length / 3 && divieti[d * 3] == e; d++) {
                if (divieti[d * 3 + 2] == 1) { solo = true; if (divieti[d * 3 + 1] == f >> 1) ok = true; }
                else if (divieti[d * 3 + 1] == f >> 1) return -1;
            }
            if (solo && !ok) return -1;
        }
        int c = segni.get(n) == 1 ? 80 : 0;
        if (grado <= 2 || breve) return breve ? 0 : c;
        int ae = at(e >> 1), af = at(f >> 1);
        if (((segni(ae) | segni(af)) & ROTONDA) != 0) return c;
        // direzioni dai soli punti accanto all'incrocio
        int x = nx(n), y = ny(n), se = e >> 1, sf = f >> 1, ge0 = geoDa(se), ge1 = geoA(se), gf0 = geoDa(sf), gf1 = geoA(sf);
        double ax, ay, bx, by;
        if (ge0 == ge1) { int u = coda(e); ax = x - nx(u); ay = y - ny(u); }
        else if ((e & 1) == 0) { ax = -geo.get(ge0 * 2); ay = -geo.get(ge0 * 2 + 1); }
        else { int[] p = punti(e); ax = x - p[p.length - 4]; ay = y - p[p.length - 3]; }
        if (gf0 == gf1) { int u = testa(f); bx = nx(u) - x; by = ny(u) - y; }
        else if ((f & 1) == 1) { bx = geo.get(gf0 * 2); by = geo.get(gf0 * 2 + 1); }
        else { int[] p = punti(f); bx = p[2] - x; by = p[3] - y; }
        double pr = ax * bx + ay * by, vt = ax * by - ay * bx, l = Math.sqrt((ax * ax + ay * ay) * (bx * bx + by * by));
        if (l == 0 || pr > .8 * l) return c + (classe(af) < classe(ae) - 1 ? 20 : 0);
        // a sinistra si taglia la corsia opposta: dove non c'è semaforo né rotatoria, il più sicuro preferisce un altro incrocio
        if (q.tipo == SICURO && vt < 0 && c == 0 && Math.min(classe(ae), classe(af)) <= 3) c += (int) (INCROCIO[Math.min(classe(ae), classe(af))] * q.forza);
        return c + (vt > 0 ? 25 : 50) + (pr < -.5 * l ? 60 : 0) + (classe(af) < classe(ae) ? 30 : 0);
    }

    // ------------------------------------------------------------ percorso
    static final class Tavola {
        int[] chiave = new int[1 << 14], costo = new int[1 << 14], da = new int[1 << 14];
        boolean[] chiuso = new boolean[1 << 14];
        int n;
        Tavola() { Arrays.fill(chiave, -1); }
        int posto(int k) {
            int m = chiave.length - 1, i = (k * 0x9E3779B1) >>> 7 & m;
            while (chiave[i] != -1 && chiave[i] != k) i = i + 1 & m;
            return i;
        }
        int nuovo(int k) {
            if (n * 2 > chiave.length) {
                int[] c = chiave, d = costo, e = da; boolean[] f = chiuso;
                chiave = new int[c.length * 2]; costo = new int[c.length * 2]; da = new int[c.length * 2]; chiuso = new boolean[c.length * 2];
                Arrays.fill(chiave, -1);
                for (int i = 0; i < c.length; i++) if (c[i] != -1) { int p = posto(c[i]); chiave[p] = c[i]; costo[p] = d[i]; da[p] = e[i]; chiuso[p] = f[i]; }
            }
            int p = posto(k);
            if (chiave[p] == -1) { chiave[p] = k; costo[p] = Integer.MAX_VALUE; n++; }
            return p;
        }
    }
    static final class Mucchio {
        double[] k = new double[4096]; int[] v = new int[4096]; int n;
        void metti(double a, int b) {
            if (n == k.length) { k = Arrays.copyOf(k, n * 2); v = Arrays.copyOf(v, n * 2); }
            int i = n++;
            while (i > 0) { int p = i - 1 >> 1; if (k[p] <= a) break; k[i] = k[p]; v[i] = v[p]; i = p; }
            k[i] = a; v[i] = b;
        }
        int togli() {
            int r = v[0]; double a = k[--n]; int b = v[n], i = 0;
            for (;;) { int c = i * 2 + 1; if (c >= n) break; if (c + 1 < n && k[c + 1] < k[c]) c++; if (k[c] >= a) break; k[i] = k[c]; v[i] = v[c]; i = c; }
            k[i] = a; v[i] = b;
            return r;
        }
    }

    static final int VELOCE = 0, BREVE = 1, SICURO = 2;
    private static final String[] MODI = {"fast", "short", "safe"};
    static int tipo(String modo) { return "short".equals(modo) ? BREVE : "safe".equals(modo) ? SICURO : VELOCE; }
    static final class Scelte { int tipo; double forza = 1; Giro veloce; boolean noPedaggi, noAutostrade, noTraghetti; Set<Integer> evita, tieni; final Map<String, String> vie = new HashMap<>(); // via scritta nell'indirizzo di una tappa, per posizione
        static String posto(double x, double y) { return Math.round(x) + "," + Math.round(y); }
        void via(double x, double y, String nome) { String v = semplice(nome.replaceAll("[, ]+\\d+ ?(/ ?)?[A-Za-z0-9]?$", "")); if (v.length() > 3) vie.put(posto(x, y), v); }
        String via(double x, double y) { return vie.get(posto(x, y)); } }
    /** Quanti archi ha guardato l'ultima ricerca: solo per le prove. */
    int guardati;

    /** Quanto pesa un minuto su ogni classe nel percorso più sicuro: si resta sulle strade principali finché portano vicino alla destinazione, le altre servono solo per l'ultimo tratto. */
    private static final double[] SCOMODA = {1, 1, 1, 1.3, 2.5, 4, 3, 3, 3, 1, 1, 1, 1, 1, 1, 1};

    /** Decimi di secondo in più per una svolta a sinistra senza semaforo da o verso una strada di queste classi. */
    private static final int[] INCROCIO = {0, 300, 300, 200};
    /** Oltre alla classe: sterrato, curve (quanto la strada è più lunga della linea retta) e doppio senso fuori dai paesi. Sono pesi scelti da noi, non statistiche di incidenti. */
    private double disagio(int s, int at, int sg) {
        int c = classe(at);
        double w = SCOMODA[c];
        if ((sg & STERRATA) != 0) w *= 2;
        if (c == 0 || (sg & (ROTONDA | SVINCOLO)) != 0) return w;
        if (c < 5 && limite(at) >= 70 && aperto(at, 0) && aperto(at, 1)) w *= 1.08;
        int a = coda(s * 2), b = testa(s * 2);
        double l = lung(s), d = Math.hypot(nx(a) - nx(b), ny(a) - ny(b)) * metri(ny(a)) * 10;
        if (l > 2000 && a != b) w *= 1 + Math.min(.3, Math.max(0, l / Math.max(d, 1) - 1.05));
        return w;
    }
    /** Il percorso più sicuro che dura oltre il 20% (e oltre un minuto) in più del più veloce resta, ma lo dice. Oltre il 50% (e oltre tre minuti) rinuncia a qualche strada principale. */
    private static final double PIU = 1.2, ALMENO = 60, MASSIMO = 1.5, MINUTI = 180;
    /** Percentuale di tempo in più da scrivere accanto al nome, 0 se sta nel limite. */
    static int piu(double secondi, double rapido) { return rapido > 0 && secondi > Math.max(rapido * PIU, rapido + ALMENO) ? (int) Math.round((secondi / rapido - 1) * 100) : 0; }

    /**
     * Velocità media credibile, in km/h. Quella nel file viene dalla sola classe dove il limite non è segnato: una terziaria tra le case
     * sembrava veloce quasi quanto una statale con il limite a 70. Qui conta anche il limite stimato da case e incroci attorno.
     */
    private double media(int at) {
        int v = vel(at), l = limite(at);
        return stimato(at) && l > 0 && (segni(at) & TRAGHETTO) == 0 ? Math.min(v, Math.max(8, l * STIMA)) : v;
    }
    private static final double STIMA = .8;

    private int peso(int s, int at, Scelte q) {
        int sg = segni(at);
        double w = q.tipo == BREVE ? lung(s) * (vel(at) < 20 ? 1.4 : 1) : lung(s) * 3.6 / media(at);
        if (q.tipo == SICURO && (sg & TRAGHETTO) == 0) w *= 1 + (disagio(s, at, sg) - 1) * q.forza;
        if ((sg & RISERVATA) != 0) w = w * 4 + 300;
        if (q.noPedaggi && (sg & PEDAGGIO) != 0 || q.noAutostrade && classe(at) == 0) w = w * 12 + 1200;
        if ((sg & TRAGHETTO) != 0) w = q.noTraghetti ? w * 20 + 60000 : w + 9000;
        if (q.evita != null && q.evita.contains(s)) w *= 1.55;
        if (q.tieni != null && !q.tieni.contains(s)) w *= 1.6;
        return Math.max(1, (int) Math.round(w));
    }

    /** Archi dal punto di partenza a quello di arrivo, o null. */
    private int[] trova(Aggancio s, Aggancio d, double rotta, Scelte q, boolean taglia) {
        double mu = metri((s.y + d.y) / 2) * 10, vmax = q.tipo == BREVE ? 1 : 115 / 3.6; // decimetri per unità; decimetri per decimo di secondo
        Tavola T = new Tavola(), B = new Tavola();
        Mucchio mt = new Mucchio(), mb = new Mucchio();
        int as = at(s.tratto), ad = at(d.tratto), ws = peso(s.tratto, as, q), wd = peso(d.tratto, ad, q);
        long meglio = Long.MAX_VALUE;
        int incontroA = -1, incontroB = -1, unico = -1;
        double sx = s.x, sy = s.y, dx = d.x, dy = d.y;
        for (int v = 0; v < 2; v++) {
            if (aperto(as, v)) {
                int e = s.tratto * 2 + v, c = (int) (ws * (v == 1 ? 1 - s.t : s.t));
                if (rotta >= 0) { int[] p = punti(e); double r = Math.toDegrees(Math.atan2(p[p.length - 2] - p[0], -(p[p.length - 1] - p[1]))); if (s.tratto == s.arco >> 1 ? (s.arco & 1) != v : Math.abs(diff(rotta, r)) > 100) c += q.tipo == BREVE ? 5000 : 900; }
                int p = T.nuovo(e); T.costo[p] = c; T.da[p] = -1; mt.metti(c + stima(testa(e), sx, sy, dx, dy, mu, vmax), e);
            }
            if (aperto(ad, v)) {
                int e = d.tratto * 2 + v, c = (int) (wd * (v == 1 ? d.t : 1 - d.t));
                int p = B.nuovo(e); B.costo[p] = c; B.da[p] = -1; mb.metti(c - stima(coda(e), sx, sy, dx, dy, mu, vmax), e);
            }
            if (s.tratto == d.tratto && aperto(as, v) && (v == 1 ? s.t <= d.t : s.t >= d.t)) { long c = (long) (ws * Math.abs(d.t - s.t)); if (c < meglio) { meglio = c; unico = s.tratto * 2 + v; } }
        }
        guardati = 0;
        while (mt.n > 0 && mb.n > 0 && mt.k[0] + mb.k[0] < meglio) {
            boolean av = mt.n <= mb.n;
            if (++guardati > 3_000_000) return null;
            Tavola io = av ? T : B, lui = av ? B : T;
            Mucchio m = av ? mt : mb;
            int e = m.togli(), pe = io.posto(e);
            if (io.chiuso[pe]) continue;
            io.chiuso[pe] = true;
            int ce = io.costo[pe], n = av ? testa(e) : coda(e), i0 = primo.get(n), i1 = primo.get(n + 1), grado = i1 - i0;
            int x = nx(n), y = ny(n), max = 9;
            if (taglia) {
                double l = Math.min(Math.hypot(x - sx, y - sy), Math.hypot(x - dx, y - dy)) * mu / 10000;
                max = l > 45 ? 2 : l > 18 ? 3 : l > 6 ? 4 : l > 2.5 ? 5 : 9;
            }
            double h = Double.NaN;
            for (int i = i0; i < i1; i++) {
                int t = tocca.get(i), f = av ? t : t ^ 1, sf = f >> 1, af = at(sf);
                if (!aperto(af, f & 1) || classe(af) > max && (segni(af) & TRAGHETTO) == 0) continue;
                int g = av ? svolta(e, f, n, grado, q) : svolta(f, e, n, grado, q);
                if (g < 0) continue;
                int pl = lui.posto(f);
                if (lui.chiave[pl] == f) { long c = (long) ce + g + lui.costo[pl]; if (c < meglio) { meglio = c; incontroA = av ? e : f; incontroB = av ? f : e; unico = -1; } }
                int c = ce + g + peso(sf, af, q), p = io.nuovo(f);
                if (c >= io.costo[p]) continue;
                io.costo[p] = c;
                io.da[p] = e;
                h = stima(av ? testa(f) : coda(f), sx, sy, dx, dy, mu, vmax);
                m.metti(c + (av ? h : -h), f);
            }
        }
        if (meglio == Long.MAX_VALUE) {
            vicoloInizio = mt.n == 0;
            Tavola t = vicoloInizio ? T : B;
            if (t.n < 3000) { vicolo = new HashSet<>(); for (int k : t.chiave) if (k >= 0) vicolo.add(k >> 1); }
            return null;
        }
        if (unico >= 0) return new int[]{unico};
        int[] r = new int[1024];
        int n = 0;
        for (int e = incontroA; e != -1; e = T.da[T.posto(e)]) { if (n == r.length) r = Arrays.copyOf(r, n * 2); r[n++] = e; }
        for (int i = 0, j = n - 1; i < j; i++, j--) { int t = r[i]; r[i] = r[j]; r[j] = t; }
        for (int e = incontroB; e != -1; e = B.da[B.posto(e)]) { if (n == r.length) r = Arrays.copyOf(r, n * 2); r[n++] = e; }
        return Arrays.copyOf(r, n);
    }
    private double stima(int n, double sx, double sy, double dx, double dy, double mu, double vmax) {
        double x = nx(n), y = ny(n);
        return (Math.hypot(x - dx, y - dy) - Math.hypot(x - sx, y - sy)) * .5 * mu * .995 / vmax;
    }

    static final class Giro { Giro veloce; double rapido; /* secondi del più veloce sullo stesso tragitto, 0 se non si sa */ StringBuilder json; double metri, secondi; Set<Integer> usati = new HashSet<>(); Map<Integer, Double> lunghi = new HashMap<>(); boolean pedaggio, autostrada, traghetto; int[] punti = new int[512]; int nPunti; double ultimaRotta = -1; String modo = "fast"; final List<String> pari = new ArrayList<>(); // tipi che darebbero lo stesso percorso

        /** Punto a tanti metri dalla partenza: x, y, rotta. */
        double[] a(double m) {
            double f = 0;
            for (int k = 2; k < nPunti * 2; k += 2) {
                double dx = punti[k] - punti[k - 2], dy = punti[k + 1] - punti[k - 1], l = Math.hypot(dx, dy) * Strade.metri(punti[k + 1]);
                if (f + l >= m && l > 0) { double t = (m - f) / l; return new double[]{punti[k - 2] + dx * t, punti[k - 1] + dy * t, (Math.toDegrees(Math.atan2(dx, -dy)) + 360) % 360}; }
                f += l;
            }
            return new double[]{punti[nPunti * 2 - 2], punti[nPunti * 2 - 1], ultimaRotta};
        }
    }

    /** Tappe: x, y, x, y... La prima è la partenza. */
    Giro giro(double[] tappe, double rotta, Scelte q) { return giro(tappe, rotta, q, 4000, "end"); }
    /** chiusura: "end" arrivo, "via" tappa, "" pezzo che continua su un'altra mappa. */
    Giro giro(double[] tappe, double rotta, Scelte q, double raggio, String chiusura) {
        Giro g = calcola(tappe, rotta, q, raggio, chiusura);
        if (g == null || q.tipo != SICURO || q.tieni != null || q.evita != null) return g;
        // il più sicuro non deve durare troppo: se supera il massimo si pesa meno il disagio, fino a tornare al più veloce
        Giro v = q.veloce;
        if (v == null) { q.tipo = VELOCE; try { v = calcola(tappe, rotta, q, raggio, chiusura); } finally { q.tipo = SICURO; } }
        g.veloce = v;
        try { for (double f = .6; v != null && f > -.1 && g.secondi > Math.max(v.secondi * MASSIMO, v.secondi + MINUTI); f -= .3) { q.forza = Math.max(0, f); Giro u = calcola(tappe, rotta, q, raggio, chiusura); if (u == null) break; g = u; g.veloce = v; } }
        finally { q.forza = 1; }
        if (v != null) g.rapido = v.secondi;
        return g;
    }
    private Giro calcola(double[] tappe, double rotta, Scelte q, double raggio, String chiusura) {
        Giro g = new Giro();
        g.modo = MODI[q.tipo];
        Racconto r = new Racconto(g);
        for (int k = 0; k + 3 < tappe.length; k += 2) {
            Aggancio s = aggancia(tappe[k], tappe[k + 1], k == 0 ? rotta : -1, raggio, true, q.via(tappe[k], tappe[k + 1])), d = aggancia(tappe[k + 2], tappe[k + 3], -1, raggio, true, q.via(tappe[k + 2], tappe[k + 3]));
            if (s.tratto < 0 || d.tratto < 0) return null;
            double ro = k == 0 ? rotta : r.ultimaRotta;
            int[] p = trova(s, d, ro, q, true);
            if (p == null) {
                Set<Integer> si = new HashSet<>(), di = new HashSet<>();
                for (int giri = 0; giri < 8; giri++) {
                    vicolo = null;
                    p = trova(s, d, ro, q, false);
                    if (p != null || vicolo == null) break;
                    Set<Integer> x = vicoloInizio ? si : di;
                    x.addAll(vicolo);
                    salta = x;
                    try { if (vicoloInizio) s = aggancia(tappe[k], tappe[k + 1], ro, raggio, true, q.via(tappe[k], tappe[k + 1])); else d = aggancia(tappe[k + 2], tappe[k + 3], -1, raggio, true, q.via(tappe[k + 2], tappe[k + 3])); }
                    finally { salta = null; }
                    if (s.tratto < 0 || d.tratto < 0) return null;
                }
            }
            if (p == null) return null;
            r.tappa(s, d, p, k + 4 >= tappe.length ? chiusura : "via");
        }
        r.chiudi();
        return g;
    }

    interface Primo { void ecco(String json); }
    /** Prima il tipo voluto, poi gli altri due se davvero diversi; un'alternativa se no resterebbe una sola proposta. solo: una sola proposta, per il ricalcolo. La prima si consegna subito. */
    String percorsi(double[] tappe, double rotta, Scelte q, boolean solo, Primo primo) {
        List<Giro> l = giri(tappe, rotta, q, solo, 4000, primo);
        StringBuilder o = new StringBuilder("[");
        for (int i = 0; i < l.size(); i++) o.append(i == 0 ? "" : ",").append(json(l.get(i)));
        return o.append("]").toString();
    }
    static Scelte scelte(String modo, boolean noPedaggi, boolean noAutostrade, boolean noTraghetti) {
        Scelte q = new Scelte();
        q.noPedaggi = noPedaggi; q.noAutostrade = noAutostrade; q.noTraghetti = noTraghetti; q.tipo = tipo(modo);
        return q;
    }
    static String json(Giro g) { return "{\"modo\":\"" + g.modo + "\"," + pari(g) + piu(piu(g.secondi, g.rapido)) + g.json; }
    static String piu(int p) { return p > 0 ? "\"piu\":" + p + "," : ""; }
    /** "pari": anche questi tipi portano sulla stessa strada. */
    static String pari(Giro g) {
        StringBuilder o = new StringBuilder("\"pari\":[");
        for (int i = 0; i < g.pari.size(); i++) o.append(i == 0 ? "\"" : ",\"").append(g.pari.get(i)).append('"');
        return o.append("],").toString();
    }

    List<Giro> giri(double[] tappe, double rotta, Scelte q, boolean solo, double raggio, Primo primo) {
        Giro a = giro(tappe, rotta, q, raggio, "end");
        if (a == null) return new ArrayList<>();
        List<Giro> l = new ArrayList<>();
        l.add(a);
        if (!solo) {
            if (primo != null) primo.ecco("[" + json(a) + "]");
            int voluto = q.tipo;
            for (int t : new int[]{SICURO, VELOCE, BREVE}) if (t != voluto) {
                q.tipo = t;
                if (voluto == VELOCE) q.veloce = a;
                Giro b = t == VELOCE && a.veloce != null ? a.veloce : giro(tappe, rotta, q, raggio, "end");
                q.veloce = null;
                boolean nuovo = b != null;
                for (Giro g : l) if (nuovo && uguali(b, g)) { nuovo = false; g.pari.add(b.modo); }
                if (nuovo) l.add(b);
            }
            q.tipo = voluto;
            if (l.size() < 2) {
                q.evita = a.usati;
                Giro c = giro(tappe, rotta, q, raggio, "end");
                q.evita = null;
                if (c != null && !uguali(c, a) && c.secondi < a.secondi * 1.45 + 120) { c.modo = "alt"; l.add(c); }
            }
        }
        return l;
    }
    /** Uguali se non cambia quasi nulla: su un viaggio lungo bastano 2 km diversi, di solito gli ultimi, per farne un'altra proposta. */
    private static boolean uguali(Giro a, Giro b) {
        double c = 0, l = Math.min(a.metri, b.metri);
        for (Map.Entry<Integer, Double> e : a.lunghi.entrySet()) if (b.lunghi.containsKey(e.getKey())) c += e.getValue();
        return l - c < Math.max(300, Math.min(l * .15, 2000)) && Math.abs(a.metri - b.metri) < 2000;
    }

    /** Trasforma gli archi in punti, tratti con nome e limite, manovre. */
    private final class Racconto {
        final Giro g;
        final StringBuilder punti = new StringBuilder(), parti = new StringBuilder(), passi = new StringBuilder(), ctl = new StringBuilder();
        final List<String> nomi = new ArrayList<>();
        final Map<String, Integer> indice = new HashMap<>();
        int n, px, py;
        double ultimaRotta = -1;
        // ultima manovra ancora da scrivere: due svolte vicine diventano una sola
        int mPunto = -1, mUscita; double mAng, mDist; String mTipo, mNome;

        Racconto(Giro x) { g = x; }
        int nome(String s) { Integer i = indice.get(s); if (i == null) { indice.put(s, i = nomi.size()); nomi.add(s); } return i; }
        void punto(int x, int y) { if (n > 0 && x == px && y == py) return; if (n > 0) punti.append(','); punti.append(n == 0 ? x : x - px).append(',').append(n == 0 ? y : y - py); px = x; py = y; if (n * 2 + 2 > g.punti.length) g.punti = Arrays.copyOf(g.punti, n * 4); g.punti[n * 2] = x; g.punti[n * 2 + 1] = y; g.nPunti = ++n; }

        void scrivi() {
            if (mPunto < 0) return;
            if (passi.length() > 0) passi.append(',');
            passi.append('[').append(mPunto).append(",\"").append(mTipo).append("\",").append(Math.round(mAng)).append(',').append(nome(mNome)).append(',').append(mUscita).append(']');
            mPunto = -1;
        }
        void manovra(String tipo, double ang, String nm, int uscita) {
            if (mPunto >= 0 && "svolta".equals(mTipo) && "svolta".equals(tipo) && g.metri - mDist < 22) {
                mAng += ang; mNome = nm;
                if (Math.abs(mAng) < 28) mPunto = -1;
                return;
            }
            scrivi();
            mPunto = Math.max(0, n - 1); mTipo = tipo; mAng = ang; mNome = nm; mUscita = uscita; mDist = g.metri;
        }

        void tappa(Aggancio s, Aggancio d, int[] arc, String chiusura) {
            for (int i = 0; i < arc.length; i++) {
                int e = arc[i], tr = e >> 1, at = at(tr), sg = segni(at);
                double t0 = i == 0 ? (e & 1) == 1 ? s.t : 1 - s.t : 0, t1 = i == arc.length - 1 ? (e & 1) == 1 ? d.t : 1 - d.t : 1;
                if (t1 < t0) t1 = t0;
                if (i > 0) incrocio(arc, i);
                int[] p = Strade.this.punti(e);
                double lt = 0, f = 0;
                for (int k = 2; k < p.length; k += 2) lt += Math.hypot(p[k] - p[k - 2], p[k + 1] - p[k - 1]);
                if (t0 == 0) punto(p[0], p[1]);
                for (int k = 2; k < p.length; k += 2) {
                    double l = Math.hypot(p[k] - p[k - 2], p[k + 1] - p[k - 1]), a = lt == 0 ? 0 : f / lt, b = lt == 0 ? 1 : (f + l) / lt;
                    if (t0 > 0 && t0 >= a && t0 <= b && l > 0) { double z = (t0 - a) / (b - a); punto((int) Math.round(p[k - 2] + (p[k] - p[k - 2]) * z), (int) Math.round(p[k - 1] + (p[k + 1] - p[k - 1]) * z)); }
                    if (t1 < 1 && t1 >= a && t1 <= b) { double z = b == a ? 0 : (t1 - a) / (b - a); punto((int) Math.round(p[k - 2] + (p[k] - p[k - 2]) * z), (int) Math.round(p[k - 1] + (p[k + 1] - p[k - 1]) * z)); break; }
                    if (b >= t0) punto(p[k], p[k + 1]);
                    f += l;
                }
                double m = lung(tr) / 10.0 * (t1 - t0);
                List<Integer> c = ctlTratto.get(tr);
                if (c != null) for (int j : c) if (perMe(j, e)) {
                    double q = lungo(e, controlli[j], controlli[j + 1]) / Math.max(.1, lung(tr) / 10.0);
                    if (q >= t0 - .01 && q <= t1 + .01) { if (ctl.length() > 0) ctl.append(','); ctl.append('[').append(controlli[j + 2]).append(',').append(controlli[j + 3]).append(',').append(Math.round(g.metri + (q - t0) * lung(tr) / 10.0)).append(',').append(controlli[j]).append(',').append(controlli[j + 1]).append(']'); }
                }
                g.metri += m;
                double w = m * 3.6 / media(at);
                g.secondi += w;
                g.usati.add(tr);
                Double v = g.lunghi.get(tr);
                g.lunghi.put(tr, (v == null ? 0 : v) + m);
                if ((sg & PEDAGGIO) != 0) g.pedaggio = true;
                if (classe(at) == 0) g.autostrada = true;
                if ((sg & TRAGHETTO) != 0) g.traghetto = true;
                if (parti.length() > 0) parti.append(',');
                parti.append(n - 1).append(',').append(nome(nomeStrada(tr))).append(',').append(classe(at)).append(',').append(limite(at)).append(',').append(stimato(at) ? 1 : 0).append(',').append(sg).append(',').append(Math.round(w * 10));
                if (i == arc.length - 1) ultimaRotta = Math.toDegrees(Math.atan2(p[p.length - 2] - p[0], -(p[p.length - 1] - p[1])));
                if (ultimaRotta < -1) ultimaRotta += 360;
            }
            scrivi();
            if (chiusura.isEmpty()) return;
            mPunto = n - 1; mTipo = chiusura; mAng = 0; mNome = ""; mUscita = 0;
            scrivi();
        }

        /** Manovra tra l'arco i-1 e l'arco i. */
        void incrocio(int[] arc, int i) {
            int e = arc[i - 1], f = arc[i], nd = testa(e), ae = at(e >> 1), af = at(f >> 1), se = segni(ae), sf = segni(af), ne = tratti.get((e >> 1) * 4 + 3), nf = tratti.get((f >> 1) * 4 + 3);
            double ang = angolo(uscita(e), entrata(f));
            if (e >> 1 == f >> 1) { manovra("inversione", 180, nomeStrada(f >> 1), 0); return; }
            boolean re = (se & ROTONDA) != 0, rf = (sf & ROTONDA) != 0;
            if (rf && !re) {
                int usc = 0, j = i;
                for (; j < arc.length && (segni(at(arc[j] >> 1)) & ROTONDA) != 0; j++) {
                    int n2 = testa(arc[j]);
                    boolean esce = false;
                    for (int k = primo.get(n2); k < primo.get(n2 + 1); k++) { int t = tocca.get(k), at = at(t >> 1); if ((segni(at) & ROTONDA) == 0 && aperto(at, t & 1) && (classe(at) < 8 || j + 1 < arc.length && arc[j + 1] >> 1 == t >> 1)) esce = true; }
                    if (esce) usc++;
                }
                if (j < arc.length) manovra("rotonda", angolo(uscita(e), entrata(arc[j])), nomeStrada(arc[j] >> 1), usc);
                else manovra("rotonda", 0, "", 0);
                return;
            }
            if (re) return;
            if ((sf & TRAGHETTO) != 0 && (se & TRAGHETTO) == 0) { manovra("traghetto", ang, nomeStrada(f >> 1), 0); return; }
            // altre strade percorribili dallo stesso incrocio
            int altre = 0;
            double vicina = 1e9;
            double[] u = uscita(e);
            for (int k = primo.get(nd); k < primo.get(nd + 1); k++) {
                int t = tocca.get(k), at = at(t >> 1);
                if (t >> 1 == e >> 1 || t >> 1 == f >> 1 || !aperto(at, t & 1)) continue;
                if (classe(at) > 7 && classe(af) < 7) continue;
                altre++;
                double z = angolo(u, entrata(t));
                if (Math.abs(z - ang) < Math.abs(vicina - ang) && (classe(at) <= classe(af) + 1 || Math.abs(z) < Math.abs(ang))) vicina = z;
            }
            boolean le = (se & SVINCOLO) != 0, lf = (sf & SVINCOLO) != 0;
            String dir = lf ? direzione(f >> 1) : "", nm = dir.isEmpty() ? nomeStrada(f >> 1) : dir;
            if (lf && !le && classe(ae) < 2 && altre > 0) { manovra("uscita", ang == 0 ? 1 : ang, nm, 0); return; }
            if (le && !lf && classe(af) < 2 && Math.abs(ang) < 60) { manovra("immissione", ang, nm, 0); return; }
            if (altre == 0) return;
            boolean cambia = ne != nf && !nomeStrada(e >> 1).equals(nomeStrada(f >> 1));
            if (Math.abs(ang) > 38 && (Math.abs(ang) > 55 || cambia || Math.abs(vicina) < Math.abs(ang))) { manovra("svolta", ang, nm, 0); return; }
            // bivio: due strade simili quasi nella stessa direzione
            if (Math.abs(vicina) < 45 && Math.abs(vicina - ang) < 55 && (lf || cambia || Math.abs(vicina) + 6 < Math.abs(ang)) && (Math.abs(ang) > 12 || lf || cambia && classe(af) < 2)) manovra("bivio", ang < vicina ? -20 : 20, nm, 0);
        }

        void chiudi() {
            g.ultimaRotta = ultimaRotta < 0 ? -1 : ultimaRotta;
            StringBuilder o = g.json = new StringBuilder();
            o.append("\"m\":").append(Math.round(g.metri)).append(",\"s\":").append(Math.round(g.secondi)).append(",\"ped\":").append(g.pedaggio).append(",\"aut\":").append(g.autostrada).append(",\"tra\":").append(g.traghetto)
                .append(",\"p\":[").append(punti).append("],\"t\":[").append(parti).append("],\"k\":[").append(passi).append("],\"c\":[").append(ctl).append("],\"n\":[");
            for (int i = 0; i < nomi.size(); i++) o.append(i == 0 ? "" : ",").append(q(nomi.get(i)));
            o.append("]}");
        }
    }

    // ------------------------------------------------------------ ricerca
    static final String[] CAT = {"fuel", "parking", "charging_station", "cafe", "bar", "restaurant", "fast_food", "ice_cream", "pharmacy", "hospital", "supermarket", "convenience", "hotel", "bank", "atm", "museum", "car_repair",
        "tobacco", "station", "library", "theatre", "cinema", "police", "post_office", "stadium", "university", "marketplace", "townhall", "attraction", "school", "airport", "mall", "shop", "place"};

    static String semplice(String s) {
        return Normalizer.normalize(s.toLowerCase(java.util.Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}+", "").replace("ß", "ss").replace("đ", "d").replace("ł", "l").replace("ø", "o").replaceAll("[^a-z0-9]+", " ").trim();
    }

    int tipo(int voce) { return voci.get(voce * 6 + 4); }
    int voceX(int voce) { return voci.get(voce * 6 + 2); }
    int voceY(int voce) { return voci.get(voce * 6 + 3); }
    int civicoX(int i) { return civici.get(i * 3 + 1); }
    int civicoY(int i) { return civici.get(i * 3 + 2); }
    ByteBuffer testoSemplice(int voce) { ByteBuffer b = semplici.duplicate(); b.position(voci.get(voce * 6 + 1)); return b; }
    /** Le voci sono in ordine: vie, paesi, attività. */
    int primoLuogo() {
        int lo = 0, hi = nVoci;
        while (lo < hi) { int m = (lo + hi) >>> 1; if (tipo(m) == 1000) lo = m + 1; else hi = m; }
        return lo;
    }
    /** Nome della voce, semplificato, senza il comune: lettere scritte in b. */
    int nomeSemplice(int voce, byte[] b) {
        int p = voci.get(voce * 6 + 1), n = Math.min(b.length, voci.get(voce * 6 + 7) - 1 - p), k = 0;
        while (k < n && (b[k] = semplici.get(p + k)) != 124) k++;
        return k;
    }
    /** Nome e comune semplificati: uguali in file diversi se la via è la stessa. */
    String chiave(int voce) {
        int p = voci.get(voce * 6 + 1);
        byte[] b = new byte[voci.get(voce * 6 + 7) - 1 - p];
        for (int k = 0; k < b.length; k++) b[k] = semplici.get(p + k);
        return new String(b, StandardCharsets.US_ASCII);
    }
    private static int lettera(String c) { return c.matches("\\d+") ? 0 : c.charAt(c.length() - 1) - 96; }
    boolean civicoUguale(int i, String c) { return civici.get(i * 3) == (Integer.parseInt(c.replaceAll("\\D", "")) | lettera(c) << 20); }

    /** Civico esatto o, se manca, il più vicino entro 10 numeri. */
    int trovaCivico(int voce, String c) {
        int n = Integer.parseInt(c.replaceAll("\\D", "")), l = lettera(c), m = 11, r = -1;
        for (int i = voci.get(voce * 6 + 5), f = voci.get(voce * 6 + 11); i < f; i++) {
            int v = civici.get(i * 3), vn = v & 0xfffff, vl = v >> 20;
            if (vn == n && vl == l) return i;
            int d = Math.abs(vn - n) + (vn == n ? 0 : vn % 2 != n % 2 ? 6 : 1);
            if (d < m) { m = d; r = i; }
        }
        return r;
    }

    private String[] testo(int voce) {
        int p = voci.get(voce * 6), q = voci.get(voce * 6 + 6) - 1;
        byte[] b = new byte[q - p];
        ByteBuffer t = testi.duplicate();
        t.position(p);
        t.get(b);
        return new String(b, StandardCharsets.UTF_8).split("\t", -1);
    }

    String voceJson(Ricerca.Trovata t, double x, double y) {
        int tipo = voci.get(t.voce * 6 + 4), vx = voci.get(t.voce * 6 + 2), vy = voci.get(t.voce * 6 + 3);
        String[] s = testo(t.voce);
        String n = s[0];
        if (t.civico >= 0) { int c = civici.get(t.civico * 3); n += " " + (c & 0xfffff) + (c >> 20 > 0 ? "/" + (char) (c >> 20 | 64) : ""); vx = civici.get(t.civico * 3 + 1); vy = civici.get(t.civico * 3 + 2); }
        return "{\"n\":" + q(n) + ",\"c\":" + q(s[1]) + ",\"t\":\"" + (tipo >= 2000 ? "luogo" : tipo >= 1000 ? t.civico >= 0 ? "civico" : "via" : CAT[tipo]) + "\",\"x\":" + vx + ",\"y\":" + vy + ",\"m\":" + Math.round(Math.hypot(vx - x, vy - y) * metri(y)) + (t.chiesto != null && !t.esatto && tipo >= 1000 && tipo < 2000 ? ",\"nc\":" + q(t.chiesto) : "") + "}";
    }

    /** I posti più vicini di una o più categorie. */
    List<Ricerca.Trovata> vicini(String categorie, double x, double y, int max) {
        boolean[] si = new boolean[CAT.length];
        for (String c : categorie.split(",")) for (int i = 0; i < CAT.length; i++) if (CAT[i].equals(c)) si[i] = true;
        List<Ricerca.Trovata> r = new ArrayList<>();
        for (int i = 0; i < nVoci; i++) {
            int t = voci.get(i * 6 + 4);
            if (t >= 1000 || !si[t]) continue;
            double p = -Math.hypot(voci.get(i * 6 + 2) - x, voci.get(i * 6 + 3) - y);
            if (r.size() == max && r.get(max - 1).punti >= p) continue;
            Ricerca.Trovata v = new Ricerca.Trovata();
            v.s = this; v.voce = i; v.punti = p; v.civico = -1;
            int k = 0;
            while (k < r.size() && r.get(k).punti >= p) k++;
            r.add(k, v);
            if (r.size() > max) r.remove(max);
        }
        return r;
    }

    static String q(String s) {
        StringBuilder o = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) { char c = s.charAt(i); if (c == '"' || c == '\\') o.append('\\').append(c); else if (c < 32) o.append(' '); else o.append(c); }
        return o.append('"').toString();
    }
}

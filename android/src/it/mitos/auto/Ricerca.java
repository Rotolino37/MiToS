package it.mitos.auto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Ricerca di vie, civici, paesi e attività su tutti i file aperti, senza rete e senza classi di Android.
 * Primo giro: tutte le parole devono esserci, scritte giuste. Solo se non basta, secondo giro: uno o due errori per parola, oppure una parola in più.
 * Capisce abbreviazioni, sigle di provincia, date in cifre, romane o lettere, iniziali dei nomi, frazioni e paesi scritti insieme alla via.
 */
final class Ricerca {
    interface Ferma { boolean si(); }

    static final class Trovata {
        Strade s; int voce, civico = -1; double punti; boolean pieno, esatto; String chiesto;
        double x() { return civico >= 0 ? s.civicoX(civico) : s.voceX(voce); }
        double y() { return civico >= 0 ? s.civicoY(civico) : s.voceY(voce); }
    }

    private static final String[][] ABBREVIATE = {{"v le", "viale"}, {"vle", "viale"}, {"p zza", "piazza"}, {"pzza", "piazza"}, {"p za", "piazza"}, {"pza", "piazza"}, {"p le", "piazzale"}, {"ple", "piazzale"}, {"p tta", "piazzetta"},
        {"c so", "corso"}, {"cso", "corso"}, {"l go", "largo"}, {"lgo", "largo"}, {"v lo", "vicolo"}, {"vic", "vicolo"}, {"str", "strada"}, {"loc", "localita"}, {"fraz", "frazione"}, {"staz", "stazione"}};
    private static final Set<String> VUOTE = insieme("di dei del della dello delle degli d de da dal dalla al alla ai in e il la le lo l i gli dell all nell");
    private static final Set<String> TIPI = insieme("via viale piazza piazzale piazzetta corso largo vicolo strada v localita frazione");
    private static final Set<String> STRADE = insieme("via viale piazza piazzale piazzetta vicolo strada");
    private static final Set<String> NUMERO = insieme("n nr num numero civico nro"), INTERNO = insieme("int interno scala sc piano app appartamento");
    private static final Set<String> MESI = insieme("gennaio febbraio marzo aprile maggio giugno luglio agosto settembre ottobre novembre dicembre");
    private static final Set<String> SIGLE = insieme("tv ve pd vi vr bl ro ud pn go ts bz tn mi bs bg va co lc so mn cr pv lo mb to cn at al bi vc no vb ge sv im sp bo mo re pr pc fe ra fc rn fi pi li gr si ar po pt lu ms pg tr an pu mc ap fm rm vt ri lt fr aq te pe ch cb is na av bn ce sa ba bt br fg le ta pz mt cz cs kr rc vv pa me ct sr rg ag cl en tp ca ss nu or su ao");
    private static final String[] LETTERE = ("zero uno due tre quattro cinque sei sette otto nove dieci undici dodici tredici quattordici quindici sedici diciassette diciotto diciannove venti ventuno ventidue ventitre ventiquattro venticinque ventisei ventisette ventotto ventinove trenta trentuno").split(" ");
    private static final String[] ROMANI = "- i ii iii iv v vi vii viii ix x xi xii xiii xiv xv xvi xvii xviii xix xx xxi xxii xxiii xxiv xxv xxvi xxvii xxviii xxix xxx xxxi".split(" ");
    private static final Map<String, String> CATEGORIE = new HashMap<>();
    static {
        String[] a = {"benzina", "fuel", "benzinaio", "fuel", "distributore", "fuel", "carburante", "fuel", "stazione", "station", "farmacia", "pharmacy", "ospedale", "hospital", "supermercato", "supermarket", "parcheggio", "parking", "aeroporto", "airport",
            "bancomat", "atm", "ristorante", "restaurant", "tabaccheria", "tobacco", "tabacchi", "tobacco", "officina", "car_repair", "scuola", "school", "posta", "post_office", "poste", "post_office", "municipio", "townhall", "carabinieri", "police", "stadio", "stadium", "albergo", "hotel"};
        for (int i = 0; i < a.length; i += 2) CATEGORIE.put(a[i], a[i + 1]);
    }
    private static final double[] PESO_LUOGO = {30, 22, 14, 8, 6, 4, 2}, KM_LUOGO = {9, 6, 4, 2.5, 2.5, 2.5, 2};

    private static Set<String> insieme(String s) { return new HashSet<>(Arrays.asList(s.split(" "))); }
    private static byte[] byteDi(String s) { return s.getBytes(StandardCharsets.US_ASCII); }

    // ------------------------------------------------------------ quello che si è scritto
    private static final class Parola { byte[] base; byte[][] alt; boolean tipo, esatta; int cat = -1, lettere, sbagli; }

    private static int numero(String t) {
        if (t.matches("\\d{1,2}")) return Integer.parseInt(t);
        for (int i = 1; i < LETTERE.length; i++) if (LETTERE[i].equals(t) || ROMANI[i].equals(t)) return i;
        return "primo".equals(t) ? 1 : -1;
    }

    private static Parola parola(String t, boolean data) {
        Parola p = new Parola();
        p.base = byteDi(t);
        p.tipo = TIPI.contains(t);
        int n = data ? numero(t) : -1;
        if (n > 0 && n < 32) {
            p.esatta = true;
            p.alt = n == 1 ? new byte[][]{byteDi("1"), byteDi("uno"), byteDi("i"), byteDi("primo")} : new byte[][]{byteDi("" + n), byteDi(LETTERE[n]), byteDi(ROMANI[n])};
        } else p.alt = new byte[][]{p.base};
        String c = CATEGORIE.get(t);
        if (c != null) for (int i = 0; i < Strade.CAT.length; i++) if (Strade.CAT[i].equals(c)) p.cat = i;
        p.sbagli = p.esatta || p.tipo || p.base.length < 4 ? 0 : p.base.length > 8 ? 2 : 1;
        p.lettere = segni(p.base, 0, p.base.length);
        return p;
    }
    /** Un bit per lettera o cifra presente: scarta in fretta le voci troppo diverse. */
    private static int segni(byte[] b, int da, int a) { int m = 0; for (int i = da; i < a; i++) m |= 1 << (b[i] & 31); return m; }

    /** Un modo di leggere la richiesta: parole da trovare e, se c'è, il paese attorno a cui cercarle. */
    private static final class Lettura {
        Parola[] p; Strade solo; double x, y, km; int peso; boolean luogo; String civico; byte[] comune; int guida = -1;
        Lettura(List<String> v, String civico) {
            boolean data = false;
            for (String t : v) data |= MESI.contains(t);
            p = new Parola[v.size()];
            for (int i = 0; i < p.length; i++) {
                p[i] = parola(v.get(i), data);
                if (i > 0 && p[i].tipo && STRADE.contains(v.get(i - 1))) p[i].tipo = false; // "via del corso": qui corso è il nome
                if (!p[i].tipo && !p[i].esatta && p[i].cat < 0 && (guida < 0 || p[i].base.length > p[guida].base.length)) guida = i;
            }
            this.civico = civico;
        }
    }

    private final List<Strade> file;
    private final double x, y, mu;
    private final int max;
    private final Ferma ferma;
    private final List<Trovata> r = new ArrayList<>();
    private final int[] in = new int[40], fi = new int[40];
    private int[] d0 = new int[48], d1 = new int[48], d2 = new int[48];

    private Ricerca(List<Strade> file, double x, double y, int max, Ferma ferma) { this.file = file; this.x = x; this.y = y; this.max = max; this.ferma = ferma; mu = Strade.metri(y) / 1000; }

    /** strade: file delle mappe. indirizzi: file dei soli civici ufficiali, guardati quando si scrive un numero o se il resto non basta. */
    static List<Trovata> cerca(List<Strade> strade, List<Strade> indirizzi, String testo, double x, double y, int max, Ferma ferma) {
        String q = " " + Strade.semplice(testo) + " ";
        for (String[] a : ABBREVIATE) q = q.replace(" " + a[0] + " ", " " + a[1] + " ");
        q = q.replaceAll(" (ss|sp|sr) (\\d)", " $1$2").trim();
        List<String> w = new ArrayList<>(Arrays.asList(q.split(" ")));
        if (w.size() > 1) w.removeIf(t -> t.matches("\\d{5}")); // codice postale: non è nei dati
        if (w.size() > 2 && SIGLE.contains(w.get(w.size() - 1))) w.remove(w.size() - 1);
        if (w.isEmpty() || w.get(0).isEmpty()) return new ArrayList<>();
        senzaInterno(w);
        // civico: l'ultimo numero che non sia una data. "12 b": la lettera può essere staccata
        List<String> tutte = w;
        String civ = null;
        for (int i = w.size() - 1; i >= 0 && w.size() > 1; i--) if (w.get(i).matches("\\d{1,4}[a-z]?") && (i + 1 >= w.size() || !MESI.contains(w.get(i + 1)))) {
            w = new ArrayList<>(w);
            civ = w.remove(i);
            if (i < w.size() && w.get(i).matches("[a-z]") && civ.matches("\\d+") && !VUOTE.contains(w.get(i))) civ += w.remove(i);
            break;
        }
        List<Strade> f = new ArrayList<>(strade);
        if (civ != null) f.addAll(indirizzi);
        Ricerca c = new Ricerca(f, x, y, max * 3, ferma);
        for (int giro = 0; giro < 2; giro++) {
            List<Lettura> l = new ArrayList<>();
            l.add(new Lettura(piene(w), civ));
            if (civ != null) l.add(new Lettura(piene(tutte), null)); // il numero può far parte del nome
            if (w.size() > 1) l.addAll(c.luoghi(w, civ, giro == 1));
            if (giro == 1 && civ == null) c.file.addAll(indirizzi);
            c.tutti(l, giro == 1);
            if (ferma.si()) return new ArrayList<>();
            for (Trovata t : c.r) if (t.pieno) giro = 2;
        }
        return c.pulisci(max);
    }

    /** "n. 8", "numero 8", "civico 8" e "int. 3", "scala B", "piano 2": resta solo il numero della casa. Ma in "vicolo interno 7" interno è il nome. */
    private static void senzaInterno(List<String> w) {
        boolean numero = false;
        for (int i = 0; i < w.size(); i++) {
            String t = w.get(i), d = i + 1 < w.size() ? w.get(i + 1) : "";
            boolean cifra = d.matches("\\d{1,4}[a-z]?");
            if (i > 0 && cifra && NUMERO.contains(t)) w.remove(i--);
            else if (numero && INTERNO.contains(t) && (cifra || d.length() == 1)) { w.remove(i + 1); w.remove(i--); }
            else if (i > 1 && "snc".equals(t)) w.remove(i--);
            else if (t.matches("\\d{1,4}[a-z]?") && !MESI.contains(d)) numero = true;
        }
    }

    private static List<String> piene(List<String> w) {
        List<String> v = new ArrayList<>();
        for (String t : w) if (!VUOTE.contains(t)) v.add(t);
        return v.isEmpty() ? w : v;
    }

    // ------------------------------------------------------------ paesi e frazioni scritti nella richiesta
    private List<Lettura> luoghi(List<String> w, String civ, boolean errori) {
        List<byte[]> nomi = new ArrayList<>();
        List<int[]> posti = new ArrayList<>();
        for (int l = Math.min(4, w.size() - 1); l > 0; l--) for (int i = 0; i + l <= w.size(); i++) {
            String t = String.join(" ", w.subList(i, i + l));
            if (t.length() < 3 || TIPI.contains(t) || VUOTE.contains(t) || CATEGORIE.containsKey(t)) continue;
            List<String> resto = new ArrayList<>(w.subList(0, i));
            resto.addAll(w.subList(i + l, w.size()));
            resto.removeAll(VUOTE);
            if (resto.isEmpty() || TIPI.containsAll(resto) && (resto.size() < 2 || !STRADE.contains(resto.get(0)))) continue;
            nomi.add(byteDi(t));
            posti.add(new int[]{i, i + l});
        }
        List<Lettura> r = new ArrayList<>();
        byte[] b = new byte[64];
        for (Strade s : file) for (int v = s.primoLuogo(), f = s.nVoci; v < f; v++) {
            int t = s.tipo(v) - 2000;
            if (t < 0) break;
            if (t > 6) continue;
            int k = s.nomeSemplice(v, b);
            for (int j = 0; j < nomi.size(); j++) {
                byte[] q = nomi.get(j);
                int sb = 0, lim = q.length > 8 ? 2 : 1;
                boolean ok = q.length == k || q.length > 4 && q.length < k && b[q.length] == 32;
                for (int c = 0; ok && c < q.length; c++) ok = b[c] == q[c];
                if (!ok && errori && q.length > 5) { sb = errori(b, 0, k, q, lim, false); ok = sb <= lim; }
                if (!ok) continue;
                double km = Math.hypot(s.voceX(v) - x, s.voceY(v) - y) * mu; // una città scritta per nome si vuole anche se è lontana
                int peso = (int) (PESO_LUOGO[t] - Math.min(km, 80) * .35 - km * .02 - sb * 3 + (q.length == k ? 6 : 0));
                if (r.size() == 3 && r.get(2).peso >= peso) continue;
                List<String> resto = new ArrayList<>(w.subList(0, posti.get(j)[0]));
                resto.addAll(w.subList(posti.get(j)[1], w.size()));
                Lettura n = new Lettura(piene(resto), civ);
                n.luogo = true; n.x = s.voceX(v); n.y = s.voceY(v); n.km = KM_LUOGO[t]; n.peso = peso; n.comune = Arrays.copyOf(b, k);
                int z = 0;
                while (z < r.size() && r.get(z).peso >= peso) z++;
                r.add(z, n);
                if (r.size() > 3) r.remove(3);
            }
        }
        return r;
    }

    // ------------------------------------------------------------ lettura delle voci
    private static final int PEZZO = 40000, INSIEME = Math.max(1, Math.min(3, Runtime.getRuntime().availableProcessors() - 1));

    /** I file si leggono a pezzi, su più processori: uno resta sempre libero per il resto della radio. */
    private void tutti(List<Lettura> l, boolean errori) {
        List<int[]> pezzi = new ArrayList<>();
        for (int i = 0; i < file.size(); i++) for (int v = 0, n = file.get(i).nVoci; v < n; v += PEZZO) pezzi.add(new int[]{i, v, Math.min(n, v + PEZZO)});
        AtomicInteger primo = new AtomicInteger();
        Ricerca[] c = new Ricerca[Math.max(1, Math.min(INSIEME, pezzi.size()))];
        Throwable[] guasto = new Throwable[1];
        Thread[] t = new Thread[c.length];
        for (int k = 0; k < c.length; k++) {
            Ricerca q = c[k] = new Ricerca(file, x, y, max, ferma);
            Runnable giro = () -> {
                try { for (int i; (i = primo.getAndIncrement()) < pezzi.size() && !ferma.si(); ) { int[] z = pezzi.get(i); q.scorri(file.get(z[0]), l, errori, z[1], z[2]); } }
                catch (Throwable e) { synchronized (guasto) { guasto[0] = e; } }
            };
            if (k == c.length - 1) giro.run();
            else { t[k] = new Thread(giro, "ricerca"); t[k].setPriority(Thread.MIN_PRIORITY + 1); t[k].start(); }
        }
        boolean fermato = false;
        for (Thread z : t) if (z != null) while (true) try { z.join(); break; } catch (InterruptedException e) { fermato = true; }
        if (fermato) Thread.currentThread().interrupt();
        if (guasto[0] instanceof Error) throw (Error) guasto[0];
        if (guasto[0] instanceof RuntimeException) throw (RuntimeException) guasto[0];
        // stesso ordine a ogni ricerca, comunque si siano divisi i pezzi
        for (Ricerca q : c) for (Trovata v : q.r) {
            boolean gia = false;
            for (int i = 0; i < r.size() && !gia; i++) if (r.get(i).voce == v.voce && r.get(i).s == v.s) { gia = true; if (r.get(i).punti < v.punti) r.set(i, v); }
            if (!gia) r.add(v);
        }
        Collections.sort(r, (a, b) -> a.punti != b.punti ? Double.compare(b.punti, a.punti) : a.s != b.s ? file.indexOf(a.s) - file.indexOf(b.s) : a.voce - b.voce);
        while (r.size() > max) r.remove(r.size() - 1);
    }

    private void scorri(Strade s, List<Lettura> letture, boolean errori, int voce, int ultima) {
        Lettura[] l = letture.toArray(new Lettura[0]);
        byte[] b = new byte[1 << 16];
        ByteBuffer t = s.testoSemplice(voce);
        int resto = 0;
        while (voce < ultima) {
            if (ferma.si()) return;
            int n = Math.min(b.length - resto, t.remaining());
            t.get(b, resto, n);
            int fine = resto + n, i = 0;
            while (voce < ultima) {
                int e = i, m = 0;
                if (errori) while (e < fine && b[e] != 10) m |= 1 << (b[e++] & 31);
                else while (e < fine && b[e] != 10) e++;
                if (e == fine) break;
                for (Lettura q : l) {
                    if (q.luogo) {
                        double k = (q.km + 25) / mu, dx = s.voceX(voce) - q.x, dy = s.voceY(voce) - q.y;
                        if (dx > k || dx < -k || dy > k || dy < -k) continue;
                    }
                    if (q.guida >= 0 && !(errori ? simile(m, q) : inizia(b, i, e, q.p[q.guida].base))) continue;
                    giudica(s, voce, b, i, e, q, errori);
                }
                voce++;
                i = e + 1;
            }
            resto = fine - i;
            System.arraycopy(b, i, b, 0, resto);
            if (n == 0) break;
        }
    }

    /** Almeno una delle parole che contano può esserci, guardando solo le lettere presenti. */
    private static boolean simile(int m, Lettura q) {
        int no = 0, tot = 0;
        for (Parola p : q.p) if (!p.tipo && !p.esatta && p.cat < 0) { tot++; if (Integer.bitCount(p.lettere & ~m) > p.sbagli) no++; }
        return no == 0 || !q.luogo && no == 1 && tot > 1;
    }

    /** Una parola della voce comincia così, oppure è la sola iniziale. */
    private static boolean inizia(byte[] b, int da, int a, byte[] w) {
        byte p = w[0];
        int l = w.length;
        for (int i = da; i < a; i++) {
            if (b[i] != p || i > da && b[i - 1] != 32 && b[i - 1] != 124) continue;
            if (l > 2 && (b[i + 1] == 32 || b[i + 1] == 124)) return true;
            int k = 1;
            while (k < l && i + k < a && b[i + k] == w[k]) k++;
            if (k == l) return true;
        }
        return false;
    }

    /** Errori tra b[da..a) e q: lettere mancanti, in più, diverse o scambiate. inizio: basta che la parola cominci così. Oltre max restituisce 99. */
    private int errori(byte[] b, int da, int a, byte[] q, int max, boolean inizio) {
        int n = a - da, m = q.length;
        if (m > 46 || !inizio && n - m > max || m - n > max) return 99;
        n = Math.min(Math.min(n, m + max), 46);
        int[] p2 = d2, p = d0, c = d1;
        for (int j = 0; j <= n; j++) p[j] = j;
        for (int i = 1; i <= m; i++) {
            c[0] = i;
            int mi = i;
            for (int j = 1; j <= n; j++) {
                int z = Math.min(Math.min(c[j - 1], p[j]) + 1, p[j - 1] + (q[i - 1] == b[da + j - 1] ? 0 : 1));
                if (i > 1 && j > 1 && q[i - 1] == b[da + j - 2] && q[i - 2] == b[da + j - 1]) z = Math.min(z, p2[j - 2] + 1);
                c[j] = z;
                if (z < mi) mi = z;
            }
            if (mi > max) return 99;
            int[] t = p2; p2 = p; p = c; c = t;
        }
        if (!inizio) return p[n];
        int r = 99;
        for (int j = 0; j <= n; j++) r = Math.min(r, p[j]);
        return r;
    }

    // ------------------------------------------------------------ voto di una voce
    private void giudica(Strade s, int voce, byte[] b, int i, int e, Lettura l, boolean errori) {
        Parola[] w = l.p;
        int nt = 0, fn = e, tipo = s.tipo(voce);
        for (int k = i, st = i; k <= e; k++) if (k == e || b[k] == 32 || b[k] == 124) {
            if (k > st && nt < 40) { in[nt] = st; fi[nt++] = k; }
            if (k < e && b[k] == 124 && fn == e) fn = k;
            st = k + 1;
        }
        double p = 0;
        int nome = 0, mancano = 0, utili = 0; // utili: parole vere trovate nel nome, non nel comune e non come sola iniziale
        long usati = 0;
        for (int z = 0; z < w.length; z++) {
            Parola q = w[z];
            double m = 0;
            int dove = -1;
            for (int k = 0; k < nt; k++) {
                if ((usati >> k & 1) != 0) continue;
                int lu = fi[k] - in[k];
                double g = 0;
                for (byte[] t : q.alt) {
                    if (t.length > lu || t.length < lu && q.esatta) continue;
                    int c = 0;
                    while (c < t.length && b[in[k] + c] == t[c]) c++;
                    if (c == t.length) g = Math.max(g, t.length == lu ? 3 : 2.3);
                }
                // "Via G. Garibaldi" cercata per esteso
                if (g == 0 && lu == 1 && tipo >= 1000 && !q.esatta && !q.tipo && w.length > 1 && q.base.length > 2 && in[k] < fn && b[in[k]] > 57 && b[in[k]] == q.base[0]) g = 1.6;
                if (g == 0 && errori && q.sbagli > 0) { int x2 = errori(b, in[k], fi[k], q.base, q.sbagli, z == w.length - 1); if (x2 <= q.sbagli) g = 2.3 - .6 * x2; }
                if (in[k] >= fn) g *= .75;
                if (g > m) { m = g; dove = k; }
            }
            if (errori && m == 0 && z + 1 < w.length && !q.tipo) {
                // parola spezzata in due: "mc donalds"
                byte[] u = Arrays.copyOf(q.base, q.base.length + w[z + 1].base.length);
                System.arraycopy(w[z + 1].base, 0, u, q.base.length, w[z + 1].base.length);
                if (u.length > 6) for (int k = 0; k < nt && in[k] < fn; k++) if (errori(b, in[k], fi[k], u, 1, false) <= 1) { m = 4; dove = k; z++; break; }
            }
            if (q.cat >= 0 && q.cat == tipo) { if (m < 3) dove = 99; m = 6; }
            if (m == 0) {
                if (q.tipo) { p -= 2; continue; }
                if (!errori || l.luogo || ++mancano > 1 || w.length < 2) return;
                p -= 14;
                continue;
            }
            if (m != 1.6 && !q.tipo && (dove == 99 || in[dove] < fn)) utili++;
            if (dove < 64) usati |= 1L << dove;
            if (dove == 99 || in[dove] < fn) nome++;
            p += m;
        }
        if (nome == 0 || utili == 0) return;
        int altre = 0;
        for (int k = 0; k < nt && in[k] < fn; k++) if ((usati >> k & 1) == 0 && !(fi[k] - in[k] < 6 && VUOTE.contains(new String(b, in[k], fi[k] - in[k], StandardCharsets.US_ASCII)))) altre++;
        p += altre == 0 ? 8 : -Math.min(altre, 4) * 1.2;
        if ((usati & 1) != 0) p += 2;
        double km = Math.hypot(s.voceX(voce) - x, s.voceY(voce) - y) * mu;
        if (l.luogo) {
            double kd = Math.hypot(s.voceX(voce) - l.x, s.voceY(voce) - l.y) * mu;
            // il comune scritto vale più del numero giusto nel comune accanto, anche lontano dal centro
            int c0 = e - l.comune.length;
            boolean suo = c0 > fn && (b[c0 - 1] == 124 || b[c0 - 1] == 32 && !(c0 - fn > 4 && b[c0 - 4] == 32 && b[c0 - 3] == 'd')); // non "Genzano di Roma"
            for (int c = 0; suo && c < l.comune.length; c++) suo = b[c0 + c] == l.comune[c];
            if (!suo && kd > l.km) return;
            p += 4 + l.peso * .15 - (suo ? Math.min(kd, 8) * .3 - 10 : kd * .6);
        } else p -= Math.min(km, 40) * .3 + Math.min(km, 200) * .05;
        if (tipo >= 2000) p += mancano > 0 ? -6 : PESO_LUOGO[Math.min(6, tipo - 2000)] * (altre == 0 || w.length == nome && (usati & 1) != 0 ? 1 : .35);
        else if (tipo >= 1000) p += 3;
        int nc = -1;
        if (l.civico != null) {
            if (tipo < 1000 || tipo >= 2000) p -= 12;
            else if (r.size() == max && r.get(max - 1).punti >= p + 11) return; // nemmeno il numero giusto basterebbe: si evita di leggerlo dal disco
            else if ((nc = s.trovaCivico(voce, l.civico)) >= 0) p += s.civicoUguale(nc, l.civico) ? 11 : 5;
            else if (s.soloIndirizzi) return;
        }
        if (r.size() == max && r.get(max - 1).punti >= p) return;
        for (int k = 0; k < r.size(); k++) if (r.get(k).voce == voce && r.get(k).s == s) { if (r.get(k).punti >= p) return; r.remove(k); break; }
        Trovata t = new Trovata();
        t.s = s; t.voce = voce; t.punti = p; t.civico = nc; t.pieno = mancano == 0; t.chiesto = l.civico; t.esatto = nc >= 0 && s.civicoUguale(nc, l.civico);
        int k = 0;
        while (k < r.size() && r.get(k).punti >= p) k++;
        r.add(k, t);
        if (r.size() > max) r.remove(max);
    }

    /** La stessa via può arrivare due volte, dalla mappa e dai civici ufficiali: resta quella con il numero più preciso. */
    private List<Trovata> pulisci(int quanti) {
        List<Trovata> o = new ArrayList<>();
        for (Trovata t : r) {
            boolean doppia = false;
            int tt = t.s.tipo(t.voce);
            if (tt >= 1000 && tt < 2000) for (int i = 0; i < o.size() && !doppia; i++) {
                Trovata u = o.get(i);
                int tu = u.s.tipo(u.voce);
                if (tu < 1000 || tu >= 2000 || u.s == t.s) continue;
                double m = Math.hypot(t.x() - u.x(), t.y() - u.y()) * mu * 1000;
                boolean stesso = t.s.chiave(t.voce).equals(u.s.chiave(u.voce));
                if (!stesso && !(t.esatto && u.esatto && m < 80)) continue;
                doppia = true;
                int a = t.esatto ? 2 : t.civico >= 0 ? 1 : 0, c = u.esatto ? 2 : u.civico >= 0 ? 1 : 0;
                if (a > c) { t.punti = Math.max(t.punti, u.punti); o.set(i, t); }
            }
            if (!doppia) o.add(t);
        }
        Collections.sort(o, (a, c) -> Double.compare(c.punti, a.punti));
        return o.size() > quanti ? new ArrayList<>(o.subList(0, quanti)) : o;
    }
}

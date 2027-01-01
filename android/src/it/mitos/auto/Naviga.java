package it.mitos.auto;

import android.content.Context;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** Ricerca, percorsi e limiti dai file .strade accanto alle mappe. I conti lunghi stanno fuori dalla pagina. */
final class Naviga {
    interface Eco { void grezzo(String nome, String json); }
    private final Context ctx;
    private final Eco eco;
    private final ExecutorService lavoro = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "strade"); t.setPriority(Thread.NORM_PRIORITY - 1); return t; });
    private volatile List<Strade> aperte = Collections.emptyList(), indirizzi = Collections.emptyList();
    private volatile Strade rete;
    private volatile int ultimaCerca, ultimoGiro;
    private String firma = "";

    Naviga(Context c, Eco e) { ctx = c.getApplicationContext(); eco = e; }

    /** Apre i file nuovi e lascia quelli tolti. Con Italia Nord installata il Veneto è un doppione. */
    void aggiorna() {
        lavoro.execute(() -> {
            List<File> f = new ArrayList<>();
            File[] l = Posti.mappe(ctx).listFiles();
            boolean nord = false;
            if (l != null) for (File x : l) if (x.getName().matches("[a-z0-9-]{1,60}\\.(strade|civici)")) { f.add(x); nord |= x.getName().startsWith("italia-nord-"); }
            final boolean conNord = nord;
            f.removeIf(x -> conNord && x.getName().startsWith("veneto-"));
            // prima le strade, dalla più grande; i civici per ultimi, così se manca memoria si perdono solo quelli
            Collections.sort(f, (a, b) -> a.getName().endsWith(".civici") != b.getName().endsWith(".civici") ? a.getName().endsWith(".civici") ? 1 : -1 : Long.compare(b.length(), a.length()));
            StringBuilder s = new StringBuilder();
            for (File x : f) s.append(x.getName()).append(x.length()).append(' ');
            if (!s.toString().equals(firma)) {
                List<Strade> n = new ArrayList<>();
                for (File x : f) {
                    Strade gia = null;
                    for (Strade q : aperte) if (q.nome.equals(x.getName()) && q.byteTotali == x.length()) gia = q;
                    for (Strade q : indirizzi) if (q.nome.equals(x.getName()) && q.byteTotali == x.length()) gia = q;
                    if (rete != null && rete.nome.equals(x.getName()) && rete.byteTotali == x.length()) gia = rete;
                    try { n.add(gia != null ? gia : new Strade(x)); if (gia == null) Registro.info("Navigatore", "Strade aperte: " + x.getName()); }
                    catch (Exception | OutOfMemoryError e) { Registro.avviso("Navigatore", "Strade non lette: " + x.getName() + ": " + e); }
                }
                Strade principali = null;
                List<Strade> civ = new ArrayList<>();
                for (Strade q : n) if (q.soloIndirizzi) civ.add(q);
                n.removeAll(civ);
                indirizzi = civ;
                for (Strade q : n) if (q.nome.startsWith("rete-")) principali = q;
                n.remove(principali);
                rete = principali;
                aperte = n;
                firma = s.toString();
            }
            eco.grezzo("strade", stato());
        });
    }

    String stato() {
        JSONArray a = new JSONArray();
        for (Strade s : aperte) try { a.put(new JSONObject(s.descrizione).put("file", s.nome)); } catch (Exception ignore) {}
        return "{\"l\":" + a + ",\"civici\":" + indirizzi.size() + "}";
    }

    /** Il file che conosce tutti i punti: quello con le strade più vicine, a parità il più grande. */
    private Strade scegli(double... p) {
        Strade m = null;
        double md = 3000;
        for (Strade s : aperte) {
            double d = 0;
            for (int i = 0; i + 1 < p.length; i += 2) d = Math.max(d, s.lontananza(p[i], p[i + 1]));
            if (d < md - 50) { md = d; m = s; }
        }
        return m;
    }

    String strada(double x, double y, double rotta, double avanti) {
        for (Strade s : aperte) { String r = s.strada(x, y, rotta, avanti); if (!"null".equals(r)) return r; }
        return "null";
    }

    void cerca(int id, String testo, double x, double y, int max) {
        ultimaCerca = id;
        lavoro.execute(() -> {
            if (id != ultimaCerca) return; // nel frattempo si è scritto altro
            long t = android.os.SystemClock.elapsedRealtime();
            List<Ricerca.Trovata> l = Ricerca.cerca(aperte, indirizzi, testo, x, y, max, () -> id != ultimaCerca);
            if (id == ultimaCerca) rispondi(id, l, x, y, max, t);
        });
    }

    void vicini(int id, String categorie, double x, double y, int max) {
        ultimaCerca = id;
        lavoro.execute(() -> {
            long t = android.os.SystemClock.elapsedRealtime();
            List<Ricerca.Trovata> l = new ArrayList<>();
            for (Strade s : aperte) l.addAll(s.vicini(categorie, x, y, max));
            rispondi(id, l, x, y, max, t);
        });
    }

    private void rispondi(int id, List<Ricerca.Trovata> l, double x, double y, int max, long t) {
        Collections.sort(l, (a, b) -> Double.compare(b.punti, a.punti));
        StringBuilder o = new StringBuilder("{\"id\":").append(id).append(",\"l\":[");
        for (int i = 0; i < l.size() && i < max; i++) o.append(i == 0 ? "" : ",").append(l.get(i).s.voceJson(l.get(i), x, y));
        eco.grezzo("trovati", o.append("],\"ms\":").append(android.os.SystemClock.elapsedRealtime() - t).append("}").toString());
    }

    /**
     * Viaggio su mappe diverse: strade principali in mezzo, strade di ogni mappa nei primi e negli ultimi chilometri.
     * Ogni proposta è un elenco di pezzi, che la pagina unisce.
     */
    private String lungo(double[] p, double rotta, Strade.Scelte q, boolean solo) {
        List<List<Strade.Giro>> proposte = new ArrayList<>();
        int tratte = p.length / 2 - 1;
        for (int k = 0; k < tratte; k++) {
            double[] t = {p[k * 2], p[k * 2 + 1], p[k * 2 + 2], p[k * 2 + 3]};
            String fine = k == tratte - 1 ? "end" : "via";
            Strade s = scegli(t);
            List<List<Strade.Giro>> qui = new ArrayList<>();
            if (s != null) { Strade.Giro g = s.giro(t, rotta, q, 4000, fine); if (g != null) qui.add(Collections.singletonList(g)); }
            else for (Strade.Giro base : rete.giri(t, rotta, q, solo || tratte > 1, 25000, null)) {
                List<Strade.Giro> l = unisci(t, rotta, q, base, fine);
                boolean doppio = l == null;
                for (List<Strade.Giro> v : qui) if (l != null && Math.abs(somma(v, false) - somma(l, false)) < somma(v, false) * .01 && Math.abs(somma(v, true) - somma(l, true)) < somma(v, true) * .01) doppio = true;
                if (!doppio) qui.add(l);
            }
            if (qui.isEmpty()) return "[]";
            if (k == 0) for (List<Strade.Giro> l : qui) proposte.add(new ArrayList<>(l));
            else proposte.get(0).addAll(qui.get(0));
            List<Strade.Giro> u = proposte.get(0);
            rotta = u.get(u.size() - 1).ultimaRotta;
        }
        StringBuilder o = new StringBuilder("[");
        for (List<Strade.Giro> l : proposte) {
            o.append(o.length() > 1 ? "," : "").append("{\"modo\":\"").append(l.get(l.size() / 2).modo).append("\",").append(Strade.piu(piu(l))).append("\"parti\":[");
            for (int i = 0; i < l.size(); i++) o.append(i == 0 ? "" : ",").append(Strade.json(l.get(i)));
            o.append("]}");
        }
        return o.append("]").toString();
    }

    private static int piu(List<Strade.Giro> l) { double s = 0, r = 0; for (Strade.Giro g : l) { if (g.rapido <= 0) return 0; s += g.secondi; r += g.rapido; } return Strade.piu(s, r); }
    private static double somma(List<Strade.Giro> l, boolean tempo) { double x = 0; for (Strade.Giro g : l) x += tempo ? g.secondi : g.metri; return x; }

    private List<Strade.Giro> unisci(double[] t, double rotta, Strade.Scelte q, Strade.Giro base, String fine) {
        List<Strade.Giro> l = new ArrayList<>();
        int voluto = q.tipo;
        if (!"alt".equals(base.modo)) q.tipo = Strade.tipo(base.modo); // anche i pezzi alle estremità seguono il tipo della proposta
        try {
            l = pezzi(t, rotta, q, base, fine, l);
            if (l != null) for (Strade.Giro g : l) g.rapido = base.rapido > 0 && base.secondi > 0 ? g.secondi * base.rapido / base.secondi : 0;
            return l;
        } finally { q.tipo = voluto; }
    }
    private List<Strade.Giro> pezzi(double[] t, double rotta, Strade.Scelte q, Strade.Giro base, String fine, List<Strade.Giro> l) {
        Strade da = scegli(t[0], t[1]), a = scegli(t[2], t[3]);
        double primo = Math.min(base.metri / 3, 5000 + rete.lontananza(t[0], t[1], 25000)), ultimo = Math.min(base.metri / 3, 5000 + rete.lontananza(t[2], t[3], 25000));
        double[] x = base.a(primo), y = base.a(base.metri - ultimo);
        Strade.Giro g = da == null ? null : da.giro(new double[]{t[0], t[1], x[0], x[1]}, rotta, q, 4000, "");
        if (g != null) l.add(g);
        q.tieni = base.usati; // il pezzo in mezzo resta quello della proposta
        Strade.Giro m = rete.giro(new double[]{g == null ? t[0] : x[0], g == null ? t[1] : x[1], a == null ? t[2] : y[0], a == null ? t[3] : y[1]}, g == null ? rotta : x[2], q, 25000, a == null ? fine : "");
        q.tieni = null;
        if (m == null) return null;
        m.modo = base.modo;
        l.add(m);
        if (a != null) { Strade.Giro z = a.giro(new double[]{y[0], y[1], t[2], t[3]}, y[2], q, 4000, fine); if (z == null) return null; l.add(z); }
        return l;
    }

    void percorsi(int id, String tappe, double rotta, String modo, boolean noPedaggi, boolean noAutostrade, boolean noTraghetti, boolean solo) {
        ultimoGiro = id;
        lavoro.execute(() -> {
            if (id != ultimoGiro) return;
            long t = android.os.SystemClock.elapsedRealtime();
            String r = "[]", errore = "";
            try {
                JSONArray a = new JSONArray(tappe);
                // x, y di ogni tappa; dopo la coppia può esserci l'indirizzo: si arriva sulla sua via, non sul retro di un'altra
                double[] p = new double[a.length()];
                int n = 0;
                Strade.Scelte q = Strade.scelte(modo, noPedaggi, noAutostrade, noTraghetti);
                for (int i = 0; i < a.length(); i++) {
                    Object v = a.get(i);
                    if (v instanceof Number) p[n++] = ((Number) v).doubleValue();
                    else if (v instanceof String && n > 1) q.via(p[n - 2], p[n - 1], (String) v);
                }
                p = java.util.Arrays.copyOf(p, n);
                Strade s = scegli(p);
                if (s == null) {
                    if (aperte.isEmpty()) errore = "Strade non installate";
                    else if (rete == null) errore = "Per andare su un'altra mappa scarica le strade principali";
                    else { r = lungo(p, rotta, q, solo); if (r.length() < 3) errore = "Percorso non trovato"; }
                }
                else { r = s.percorsi(p, rotta, q, solo, j -> { if (id == ultimoGiro) eco.grezzo("percorsi", "{\"id\":" + id + ",\"altri\":true,\"ms\":" + (android.os.SystemClock.elapsedRealtime() - t) + ",\"errore\":\"\",\"l\":" + j + "}"); }); if (r.length() < 3) errore = "Percorso non trovato"; }
            } catch (OutOfMemoryError e) { errore = "Memoria insufficiente"; Registro.avviso("Navigatore", "Percorso: memoria insufficiente"); }
            catch (Exception e) { errore = "Percorso non trovato"; Registro.errore("Navigatore", "Percorso", e); }
            if (id != ultimoGiro) return;
            long ms = android.os.SystemClock.elapsedRealtime() - t;
            Registro.info("Navigatore", "Percorso calcolato in " + ms + " ms" + (errore.isEmpty() ? "" : ": " + errore));
            eco.grezzo("percorsi", "{\"id\":" + id + ",\"ms\":" + ms + ",\"errore\":" + Strade.q(errore) + ",\"l\":" + r + "}");
        });
    }
}

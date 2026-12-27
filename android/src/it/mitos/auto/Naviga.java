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
    private volatile List<Strade> aperte = Collections.emptyList();
    private volatile int ultimaCerca, ultimoGiro;
    private String firma = "";

    Naviga(Context c, Eco e) { ctx = c.getApplicationContext(); eco = e; }

    /** Apre i file nuovi e lascia quelli tolti. Con Italia Nord installata il Veneto è un doppione. */
    void aggiorna() {
        lavoro.execute(() -> {
            List<File> f = new ArrayList<>();
            File[] l = Posti.mappe(ctx).listFiles();
            boolean nord = false;
            if (l != null) for (File x : l) if (x.getName().matches("[a-z0-9-]{1,60}\\.strade")) { f.add(x); nord |= x.getName().startsWith("italia-nord-"); }
            final boolean conNord = nord;
            f.removeIf(x -> conNord && x.getName().startsWith("veneto-"));
            Collections.sort(f, (a, b) -> Long.compare(b.length(), a.length()));
            StringBuilder s = new StringBuilder();
            for (File x : f) s.append(x.getName()).append(x.length()).append(' ');
            if (!s.toString().equals(firma)) {
                List<Strade> n = new ArrayList<>();
                for (File x : f) {
                    Strade gia = null;
                    for (Strade q : aperte) if (q.nome.equals(x.getName()) && q.byteTotali == x.length()) gia = q;
                    try { n.add(gia != null ? gia : new Strade(x)); if (gia == null) Registro.info("Navigatore", "Strade aperte: " + x.getName()); }
                    catch (Exception e) { Registro.errore("Navigatore", "Strade non lette: " + x.getName(), e); }
                }
                aperte = n;
                firma = s.toString();
            }
            eco.grezzo("strade", stato());
        });
    }

    String stato() {
        JSONArray a = new JSONArray();
        for (Strade s : aperte) try { a.put(new JSONObject(s.descrizione).put("file", s.nome)); } catch (Exception ignore) {}
        return "{\"l\":" + a + "}";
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
            List<Object[]> l = new ArrayList<>();
            for (Strade s : aperte) for (Strade.Trovata v : s.cerca(testo, x, y, max)) l.add(new Object[]{s, v});
            rispondi(id, l, x, y, max, t);
        });
    }

    void vicini(int id, String categorie, double x, double y, int max) {
        ultimaCerca = id;
        lavoro.execute(() -> {
            long t = android.os.SystemClock.elapsedRealtime();
            List<Object[]> l = new ArrayList<>();
            for (Strade s : aperte) for (Strade.Trovata v : s.vicini(categorie, x, y, max)) l.add(new Object[]{s, v});
            rispondi(id, l, x, y, max, t);
        });
    }

    private void rispondi(int id, List<Object[]> l, double x, double y, int max, long t) {
        Collections.sort(l, (a, b) -> Double.compare(((Strade.Trovata) b[1]).punti, ((Strade.Trovata) a[1]).punti));
        StringBuilder o = new StringBuilder("{\"id\":").append(id).append(",\"l\":[");
        for (int i = 0; i < l.size() && i < max; i++) o.append(i == 0 ? "" : ",").append(((Strade) l.get(i)[0]).voceJson((Strade.Trovata) l.get(i)[1], x, y));
        eco.grezzo("trovati", o.append("],\"ms\":").append(android.os.SystemClock.elapsedRealtime() - t).append("}").toString());
    }

    void percorsi(int id, String tappe, double rotta, String modo, boolean noPedaggi, boolean noAutostrade, boolean noTraghetti, boolean solo) {
        ultimoGiro = id;
        lavoro.execute(() -> {
            if (id != ultimoGiro) return;
            long t = android.os.SystemClock.elapsedRealtime();
            String r = "[]", errore = "";
            try {
                JSONArray a = new JSONArray(tappe);
                double[] p = new double[a.length()];
                for (int i = 0; i < p.length; i++) p[i] = a.getDouble(i);
                Strade s = scegli(p);
                if (s == null) errore = aperte.isEmpty() ? "Strade non installate" : "Fuori dalle mappe installate";
                else { r = s.percorsi(p, rotta, modo, noPedaggi, noAutostrade, noTraghetti, solo); if (r.length() < 3) errore = "Percorso non trovato"; }
            } catch (OutOfMemoryError e) { errore = "Memoria insufficiente"; Registro.avviso("Navigatore", "Percorso: memoria insufficiente"); }
            catch (Exception e) { errore = "Percorso non trovato"; Registro.errore("Navigatore", "Percorso", e); }
            if (id != ultimoGiro) return;
            long ms = android.os.SystemClock.elapsedRealtime() - t;
            Registro.info("Navigatore", "Percorso calcolato in " + ms + " ms" + (errore.isEmpty() ? "" : ": " + errore));
            eco.grezzo("percorsi", "{\"id\":" + id + ",\"ms\":" + ms + ",\"errore\":" + Strade.q(errore) + ",\"l\":" + r + "}");
        });
    }
}

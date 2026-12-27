package it.mitos.auto;

import android.content.Context;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** Mappe PMTiles e file stradali in MiToS/mappe. Nome dei file: area-AAAAMMGG.pmtiles e area-AAAAMMGG.strade. */
final class Mappe {
    static final String INDICE = "https://github.com/" + Versioni.REPO + "/releases/download/mappe/mappe.json";
    interface Eco { void evento(String nome, JSONObject d); boolean davanti(); }

    private final Context ctx;
    private final Eco eco;
    private final ExecutorService lavoro = Executors.newSingleThreadExecutor();
    private final Map<String, RandomAccessFile> aperti = new HashMap<>();
    private final Set<String> coda = new LinkedHashSet<>(), fermi = new LinkedHashSet<>();
    private volatile String copia = "";

    Mappe(Context c, Eco e) { ctx = c.getApplicationContext(); eco = e; }

    private File cartella() { return Posti.mappe(ctx); }
    private static boolean nomeValido(String n) { return n != null && n.matches("[a-z0-9-]{1,60}\\.pmtiles"); }
    private static boolean stradeValide(String n) { return n != null && n.matches("[a-z0-9-]{1,60}\\.strade"); }
    private static String area(String file) { return file.replaceFirst("\\.(parte|copia)$", "").replaceFirst("\\.(pmtiles|strade)$", "").replaceFirst("-\\d{8}$", ""); }
    private static boolean nostro(String n) { return n.contains(".pmtiles") || n.contains(".strade"); }

    /** Primo avvio, o app nuova: il Veneto passa dall'APK alla memoria interna, mappa e strade. */
    void primaCopia() {
        lavoro.execute(() -> {
            try {
                boolean atteso = false;
                for (int i = 0; i < 60 && !android.os.Environment.MEDIA_MOUNTED.equals(android.os.Environment.getExternalStorageState()); i++) { atteso = true; Thread.sleep(1000); }
                if (atteso) cambio();
                String[] l = ctx.getAssets().list("mappe");
                if (l != null) for (String x : l) if (nomeValido(x) || stradeValide(x)) copia(x);
            } catch (Exception e) { Registro.errore("Mappe", "Copia non riuscita", e); }
        });
    }

    private void copia(String nome) {
        try {
            String fine = nome.substring(nome.lastIndexOf('.'));
            File dir = cartella(), dst = new File(dir, nome);
            String[] gia = dir.list();
            if (gia != null) for (String x : gia) if (area(x).equals(area(nome)) && x.endsWith(fine) && x.compareTo(nome) >= 0) return;
            long tot;
            try (android.content.res.AssetFileDescriptor fd = ctx.getAssets().openFd("mappe/" + nome)) { tot = fd.getLength(); }
            if (dir.getUsableSpace() < tot + 200_000_000L) throw new IOException("Spazio insufficiente");
            Registro.info("Mappe", "Copia di " + nome + " nella memoria interna");
            File parte = new File(dst.getPath() + ".copia");
            try (InputStream in = ctx.getAssets().open("mappe/" + nome); FileOutputStream o = new FileOutputStream(parte)) {
                byte[] b = new byte[1 << 17];
                long n = 0, ultimo = 0;
                int k;
                while ((k = in.read(b)) > 0) {
                    o.write(b, 0, k);
                    n += k;
                    long ora = System.currentTimeMillis();
                    if (ora - ultimo > 700) { ultimo = ora; avanza(area(nome), n, tot, "copia"); }
                }
                o.getFD().sync();
            }
            copia = "";
            if (parte.length() != tot || !parte.renameTo(dst)) throw new IOException("Copia incompleta");
            togliVecchi(area(nome), nome);
            Registro.info("Mappe", nome + " pronto");
            cambio();
        } catch (Exception e) {
            Registro.errore("Mappe", "Copia di " + nome + " non riuscita", e);
            errore(area(nome), e);
        }
    }

    private void cambio() { try { eco.evento("mappe", new JSONObject().put("cambio", true)); } catch (Exception ignore) {} }

    /** Toglie le altre versioni dello stesso tipo di file per la stessa area. */
    private void togliVecchi(String id, String tieni) {
        String fine = tieni.substring(tieni.lastIndexOf('.'));
        File[] l = cartella().listFiles();
        if (l != null) for (File f : l) if (!f.getName().equals(tieni) && f.getName().contains(fine) && area(f.getName()).equals(id)) { chiudi(f.getName()); f.delete(); }
    }

    JSONArray locali() {
        JSONArray a = new JSONArray();
        File[] l = cartella().listFiles();
        if (l != null) for (File f : l) {
            String n = f.getName();
            if (!nomeValido(n)) continue;
            String st = "";
            long bs = 0;
            for (File g : l) if (stradeValide(g.getName()) && area(g.getName()).equals(area(n))) { st = g.getName(); bs = g.length(); }
            try { a.put(new JSONObject().put("id", area(n)).put("file", n).put("byte", f.length()).put("strade", st).put("byteStrade", bs)); } catch (Exception ignore) {}
        }
        return a;
    }

    JSONObject stato() {
        JSONObject o = new JSONObject();
        try {
            JSONObject parti = new JSONObject();
            File[] l = cartella().listFiles();
            if (l != null) for (File f : l) if (f.getName().endsWith(".pmtiles.parte")) parti.put(area(f.getName()), f.length());
            synchronized (coda) { o.put("coda", new JSONArray(coda)); }
            o.put("locali", locali()).put("parti", parti).put("liberi", cartella().getUsableSpace()).put("copia", copia);
        } catch (Exception ignore) {}
        return o;
    }

    void indice() {
        new Thread(() -> {
            try {
                JSONObject o = new JSONObject(Scarica.testo(INDICE));
                eco.evento("indice", o);
            } catch (Exception e) {
                Registro.avviso("Mappe", "Elenco non letto: " + e);
                try { eco.evento("indice", new JSONObject().put("errore", "Elenco non raggiungibile: controlla la connessione")); } catch (Exception ignore) {}
            }
        }, "indice").start();
    }

    void scarica(String json) {
        final JSONObject m;
        final JSONObject st;
        final String id, file, url, sha;
        final long tot;
        try {
            m = new JSONObject(json);
            id = m.getString("id"); file = m.getString("file"); url = m.getString("url"); sha = m.getString("sha256"); tot = m.getLong("byte");
            st = m.optJSONObject("strade");
            String da = "https://github.com/" + Versioni.REPO + "/releases/download/mappe/";
            if (!nomeValido(file) || !url.startsWith(da) || st != null && (!stradeValide(st.getString("file")) || !st.getString("url").startsWith(da))) throw new IOException("Voce non valida");
        } catch (Exception e) { Registro.errore("Mappe", "Richiesta non valida", e); return; }
        synchronized (coda) { fermi.remove(id); if (!coda.add(id)) return; }
        Registro.info("Mappe", id + ": download richiesto, " + tot / 1000000 + " MB");
        lavoro.execute(() -> {
            try {
                Scarica.Guida g = new Scarica.Guida() {
                    public boolean attivo() { return eco.davanti(); }
                    public boolean annullato() { synchronized (coda) { return fermi.contains(id); } }
                    public void avanzamento(long n, long t, String fase) { avanza(id, n, t, fase); }
                };
                // prima le strade, piccole: servono anche con una mappa già installata
                if (st != null && !new File(cartella(), st.getString("file")).isFile()) {
                    Scarica.file(st.getString("url"), new File(cartella(), st.getString("file")), st.getLong("byte"), st.getString("sha256"), g);
                    togliVecchi(id, st.getString("file"));
                }
                File dst = new File(cartella(), file);
                if (dst.length() != tot) Scarica.file(url, dst, tot, sha, g);
                togliVecchi(id, file); // la versione vecchia si toglie solo adesso
                Registro.info("Mappe", id + ": installata e verificata");
            } catch (Scarica.Annullato e) {
                Registro.info("Mappe", id + ": in pausa");
            } catch (Exception e) {
                Registro.errore("Mappe", id + ": download non riuscito", e);
                errore(id, e);
            } finally {
                synchronized (coda) { coda.remove(id); fermi.remove(id); }
                cambio();
            }
        });
    }

    void pausa(String id) { synchronized (coda) { if (coda.contains(id)) fermi.add(id); } }

    void elimina(String id) {
        pausa(id);
        File[] l = cartella().listFiles();
        if (l != null) for (File f : l) if (nostro(f.getName()) && area(f.getName()).equals(id)) { chiudi(f.getName()); f.delete(); }
        Registro.info("Mappe", id + ": eliminata");
    }

    private void avanza(String id, long n, long tot, String fase) {
        copia = "copia".equals(fase) && n < tot ? id : "";
        try { eco.evento("scarico", new JSONObject().put("id", id).put("fatti", n).put("byte", tot).put("fase", fase)); } catch (Exception ignore) {}
    }

    private void errore(String id, Exception e) {
        copia = "";
        try { eco.evento("scarico", new JSONObject().put("id", id).put("errore", String.valueOf(e.getMessage()))); } catch (Exception ignore) {}
    }

    private void chiudi(String n) {
        synchronized (aperti) {
            RandomAccessFile r = aperti.remove(n);
            if (r != null) try { r.close(); } catch (IOException ignore) {}
        }
    }

    /** Lettura a pezzi per il motore della mappa. */
    byte[] leggi(String nome, long da, int n) throws IOException {
        if (!nomeValido(nome) || da < 0 || n < 0 || n > 16_000_000) throw new IOException("Richiesta non valida");
        synchronized (aperti) {
            RandomAccessFile r = aperti.get(nome);
            if (r == null) aperti.put(nome, r = new RandomAccessFile(new File(cartella(), nome), "r"));
            int q = (int) Math.max(0, Math.min(n, r.length() - da));
            byte[] b = new byte[q];
            r.seek(da);
            r.readFully(b);
            return b;
        }
    }
}

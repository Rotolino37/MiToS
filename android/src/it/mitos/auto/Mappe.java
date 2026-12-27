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

/** Mappe PMTiles in MiToS/mappe. Nome dei file: area-AAAAMMGG.pmtiles. */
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
    private static String area(String file) { return file.replaceFirst("-\\d{8}\\.pmtiles$", "").replace(".pmtiles", ""); }

    /** Primo avvio: il Veneto passa dall'APK alla memoria interna. */
    void primaCopia() {
        lavoro.execute(() -> {
            String nome = null;
            try {
                boolean atteso = false;
                for (int i = 0; i < 60 && !android.os.Environment.MEDIA_MOUNTED.equals(android.os.Environment.getExternalStorageState()); i++) { atteso = true; Thread.sleep(1000); }
                if (atteso) eco.evento("mappe", new JSONObject().put("cambio", true));
                String[] l = ctx.getAssets().list("mappe");
                if (l != null) for (String x : l) if (x.endsWith(".pmtiles")) nome = x;
                if (nome == null) return;
                File dir = cartella(), dst = new File(dir, nome);
                String[] gia = dir.list();
                if (gia != null) for (String x : gia) if (area(x).equals(area(nome)) && x.endsWith(".pmtiles")) return;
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
                if (parte.length() != tot || !parte.renameTo(dst)) throw new IOException("Copia incompleta");
                Registro.info("Mappe", "Mappa del Veneto pronta");
                eco.evento("mappe", new JSONObject().put("cambio", true));
            } catch (Exception e) {
                Registro.errore("Mappe", "Copia della mappa non riuscita", e);
                errore(nome == null ? "" : area(nome), e);
            }
        });
    }

    JSONArray locali() {
        JSONArray a = new JSONArray();
        File[] l = cartella().listFiles();
        if (l != null) for (File f : l) {
            String n = f.getName();
            if (!nomeValido(n)) continue;
            try { a.put(new JSONObject().put("id", area(n)).put("file", n).put("byte", f.length())); } catch (Exception ignore) {}
        }
        return a;
    }

    JSONObject stato() {
        JSONObject o = new JSONObject();
        try {
            JSONObject parti = new JSONObject();
            File[] l = cartella().listFiles();
            if (l != null) for (File f : l) if (f.getName().endsWith(".pmtiles.parte")) parti.put(area(f.getName().replace(".parte", "")), f.length());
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
        final String id, file, url, sha;
        final long tot;
        try {
            m = new JSONObject(json);
            id = m.getString("id"); file = m.getString("file"); url = m.getString("url"); sha = m.getString("sha256"); tot = m.getLong("byte");
            if (!nomeValido(file) || !url.startsWith("https://github.com/" + Versioni.REPO + "/releases/download/mappe/")) throw new IOException("Voce non valida");
        } catch (Exception e) { Registro.errore("Mappe", "Richiesta non valida", e); return; }
        synchronized (coda) { fermi.remove(id); if (!coda.add(id)) return; }
        Registro.info("Mappe", id + ": download richiesto, " + tot / 1000000 + " MB");
        lavoro.execute(() -> {
            try {
                File dst = new File(cartella(), file);
                Scarica.file(url, dst, tot, sha, new Scarica.Guida() {
                    public boolean attivo() { return eco.davanti(); }
                    public boolean annullato() { synchronized (coda) { return fermi.contains(id); } }
                    public void avanzamento(long n, long t, String fase) { avanza(id, n, t, fase); }
                });
                // la versione vecchia della stessa area si toglie solo adesso
                File[] l = cartella().listFiles();
                if (l != null) for (File f : l) if (!f.getName().equals(file) && f.getName().contains(".pmtiles") && area(f.getName().replace(".parte", "").replace(".copia", "")).equals(id)) { chiudi(f.getName()); f.delete(); }
                Registro.info("Mappe", id + ": installata e verificata");
            } catch (Scarica.Annullato e) {
                Registro.info("Mappe", id + ": in pausa");
            } catch (Exception e) {
                Registro.errore("Mappe", id + ": download non riuscito", e);
                errore(id, e);
            } finally {
                synchronized (coda) { coda.remove(id); fermi.remove(id); }
                try { eco.evento("mappe", new JSONObject().put("cambio", true)); } catch (Exception ignore) {}
            }
        });
    }

    void pausa(String id) { synchronized (coda) { if (coda.contains(id)) fermi.add(id); } }

    void elimina(String id) {
        pausa(id);
        File[] l = cartella().listFiles();
        if (l != null) for (File f : l) if (f.getName().contains(".pmtiles") && area(f.getName().replace(".parte", "").replace(".copia", "")).equals(id)) { chiudi(f.getName()); f.delete(); }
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

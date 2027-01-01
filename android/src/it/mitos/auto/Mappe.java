package it.mitos.auto;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** Mappe PMTiles, file stradali e civici ufficiali in MiToS/mappe. Nome dei file: area-AAAAMMGG.pmtiles, .strade e .civici. */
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
    private static boolean civiciValidi(String n) { return n != null && n.matches("[a-z0-9-]{1,60}\\.civici"); }
    /** File piccoli, da prendere prima della mappa. */
    private static boolean datiValidi(String n) { return stradeValide(n) || civiciValidi(n); }
    private static String area(String file) { return file.replaceFirst("\\.(parte|copia)$", "").replaceFirst("\\.(pmtiles|strade|civici)$", "").replaceFirst("-\\d{8}$", ""); }
    private static boolean nostro(String n) { return n.contains(".pmtiles") || n.contains(".strade") || n.contains(".civici"); }

    /** Primo avvio, o app nuova: il Veneto passa dall'APK alla memoria interna, mappa e strade. */
    void primaCopia() {
        lavoro.execute(() -> {
            try {
                boolean atteso = false;
                for (int i = 0; i < 60 && !android.os.Environment.MEDIA_MOUNTED.equals(android.os.Environment.getExternalStorageState()); i++) { atteso = true; Thread.sleep(1000); }
                if (atteso) cambio();
                String[] l = ctx.getAssets().list("mappe");
                if (l != null) for (String x : l) if (nomeValido(x) || datiValidi(x)) copia(x);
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
            String cv = "";
            long bs = 0;
            for (File g : l) if (datiValidi(g.getName()) && area(g.getName()).equals(area(n))) { if (civiciValidi(g.getName())) cv = g.getName(); else st = g.getName(); bs += g.length(); }
            try { a.put(new JSONObject().put("id", area(n)).put("file", n).put("byte", f.length()).put("strade", st).put("civici", cv).put("byteStrade", bs)); } catch (Exception ignore) {}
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
            o.put("locali", locali()).put("parti", parti).put("liberi", cartella().getUsableSpace()).put("copia", copia).put("rete", rete());
        } catch (Exception ignore) {}
        return o;
    }

    private String rete() {
        String[] l = cartella().list();
        if (l != null) for (String x : l) if (stradeValide(x) && area(x).equals("rete")) return x;
        return "";
    }

    // ------------------------------------------------------------ chiavetta
    private volatile boolean chiavetta;

    /** Cerca la cartella MiToS/mappe sulle memorie esterne e copia quello che manca. Si può togliere la chiavetta e riprendere dopo. */
    void chiavetta() {
        if (chiavetta) return;
        chiavetta = true;
        lavoro.execute(() -> {
            try {
                for (File v : volumi()) for (String c : new String[]{"MiToS/mappe", "mappe", ""}) {
                    File d = c.isEmpty() ? v : new File(v, c);
                    File[] l = d.listFiles();
                    if (l == null) continue;
                    JSONObject impronte = impronte(d);
                    List<File> nuovi = new ArrayList<>();
                    // prima le strade, poi le mappe dalla più piccola
                    for (File f : l) if ((nomeValido(f.getName()) || datiValidi(f.getName())) && manca(f)) nuovi.add(f);
                    Collections.sort(nuovi, (a, b) -> datiValidi(a.getName()) != datiValidi(b.getName()) ? datiValidi(a.getName()) ? -1 : 1 : Long.compare(a.length(), b.length()));
                    if (nuovi.isEmpty()) continue;
                    Registro.info("Mappe", "Chiavetta: " + nuovi.size() + " file da copiare");
                    int fatti = 0;
                    for (File f : nuovi) {
                        try { eco.evento("chiavetta", new JSONObject().put("n", ++fatti).put("di", nuovi.size()).put("id", area(f.getName()))); } catch (Exception ignore) {}
                        daChiavetta(f, impronte.optString(f.getName(), ""));
                        cambio();
                    }
                    Registro.info("Mappe", "Chiavetta: copia finita");
                    try { eco.evento("chiavetta", new JSONObject().put("fine", true)); } catch (Exception ignore) {}
                    return;
                }
            } catch (Exception e) {
                Registro.errore("Mappe", "Copia dalla chiavetta interrotta", e);
                try { eco.evento("chiavetta", new JSONObject().put("errore", String.valueOf(e.getMessage()))); } catch (Exception ignore) {}
            } finally { chiavetta = false; copia = ""; }
        });
    }

    private boolean manca(File f) {
        String n = f.getName(), fine = n.substring(n.lastIndexOf('.'));
        String[] gia = cartella().list();
        if (gia != null) for (String x : gia) if (x.endsWith(fine) && area(x).equals(area(n)) && x.compareTo(n) >= 0) return false;
        return true;
    }

    private List<File> volumi() {
        List<File> r = new ArrayList<>();
        android.os.storage.StorageManager s = ctx.getSystemService(android.os.storage.StorageManager.class);
        for (android.os.storage.StorageVolume v : s.getStorageVolumes()) {
            if (v.isPrimary()) continue;
            try {
                File f = android.os.Build.VERSION.SDK_INT >= 30 ? v.getDirectory() : (File) v.getClass().getMethod("getPathFile").invoke(v);
                if (f != null) r.add(f);
            } catch (Exception e) { Registro.avviso("Mappe", "Memoria esterna non letta: " + e); }
        }
        // la radio chiama le chiavette /storage/USB0, USB1...: se Android non le elenca si guardano le cartelle
        List<File> altre = new ArrayList<>();
        File[] l = new File("/storage").listFiles();
        if (l != null) Collections.addAll(altre, l);
        for (int i = 0; i < 4; i++) altre.add(new File("/storage/USB" + i));
        for (File f : altre) if (!f.getName().matches("emulated|self|sdcard0|enc_emulated") && !r.contains(f) && f.isDirectory()) r.add(f);
        return r;
    }

    /** Impronte da mappe.json accanto ai file, se c'è. */
    private static JSONObject impronte(File d) {
        JSONObject r = new JSONObject();
        File f = new File(d, "mappe.json");
        if (!f.isFile() || f.length() > 1_000_000) return r;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int n = 0, k;
            while (n < b.length && (k = in.read(b, n, b.length - n)) > 0) n += k;
            JSONObject o = new JSONObject(new String(b, 0, n, "UTF-8"));
            JSONArray m = o.getJSONArray("mappe");
            for (int i = 0; i < m.length(); i++) {
                JSONObject x = m.getJSONObject(i), s = x.optJSONObject("strade"), v = x.optJSONObject("civici");
                r.put(x.getString("file"), x.getString("sha256"));
                if (s != null) r.put(s.getString("file"), s.getString("sha256"));
                if (v != null) r.put(v.getString("file"), v.getString("sha256"));
            }
            JSONObject t = o.optJSONObject("rete");
            if (t != null) r.put(t.getString("file"), t.getString("sha256"));
        } catch (Exception e) { Registro.avviso("Mappe", "mappe.json della chiavetta non letto: " + e); }
        return r;
    }

    private void daChiavetta(File f, String sha) throws Exception {
        String n = f.getName();
        long tot = f.length();
        File dst = new File(cartella(), n), parte = new File(dst.getPath() + ".copia");
        if (cartella().getUsableSpace() < tot + 300_000_000L) throw new IOException("Spazio insufficiente per " + n);
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        try (FileInputStream in = new FileInputStream(f); FileOutputStream o = new FileOutputStream(parte)) {
            byte[] b = new byte[1 << 18];
            long fatti = 0, ultimo = 0;
            int k;
            while ((k = in.read(b)) > 0) {
                while (!eco.davanti()) Thread.sleep(1000); // con CarPlay davanti la copia aspetta
                if (fatti == 0 && !new String(b, 0, 7, "US-ASCII").equals(nomeValido(n) ? "PMTiles" : "MITOSTR")) throw new IOException("File non valido: " + n);
                md.update(b, 0, k);
                o.write(b, 0, k);
                fatti += k;
                long ora = System.currentTimeMillis();
                if (ora - ultimo > 700) { ultimo = ora; avanza(area(n), fatti, tot, "copia"); }
            }
            o.getFD().sync();
        } catch (IOException e) { parte.delete(); throw e; }
        StringBuilder h = new StringBuilder();
        for (byte x : md.digest()) h.append(String.format("%02x", x));
        if (parte.length() != tot || !sha.isEmpty() && !sha.equalsIgnoreCase(h.toString())) { parte.delete(); throw new IOException("Copia non corretta: " + n); }
        if (!parte.renameTo(dst)) throw new IOException("File non spostabile: " + n);
        togliVecchi(area(n), n);
        Registro.info("Mappe", n + " copiato dalla chiavetta" + (sha.isEmpty() ? "" : " e verificato"));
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
        final JSONObject st, cv;
        final String id, file, url, sha;
        final long tot;
        try {
            m = new JSONObject(json);
            id = m.getString("id");
            st = m.optJSONObject("strade");
            cv = m.optJSONObject("civici");
            boolean sole = "rete".equals(id); // le strade principali non hanno una mappa
            file = sole ? "" : m.getString("file"); url = sole ? "" : m.getString("url"); sha = sole ? "" : m.getString("sha256"); tot = sole ? st.getLong("byte") : m.getLong("byte");
            String da = "https://github.com/" + Versioni.REPO + "/releases/download/mappe/";
            if (!sole && (!nomeValido(file) || !url.startsWith(da)) || st != null && (!stradeValide(st.getString("file")) || !st.getString("url").startsWith(da))
                || cv != null && (!civiciValidi(cv.getString("file")) || !cv.getString("url").startsWith(da))) throw new IOException("Voce non valida");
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
                // prima strade e civici, piccoli: servono anche con una mappa già installata
                for (JSONObject d : new JSONObject[]{st, cv}) if (d != null && !new File(cartella(), d.getString("file")).isFile()) {
                    Scarica.file(d.getString("url"), new File(cartella(), d.getString("file")), d.getLong("byte"), d.getString("sha256"), g);
                    togliVecchi(id, d.getString("file"));
                }
                if (!file.isEmpty()) {
                    File dst = new File(cartella(), file);
                    if (dst.length() != tot) Scarica.file(url, dst, tot, sha, g);
                    togliVecchi(id, file); // la versione vecchia si toglie solo adesso
                }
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

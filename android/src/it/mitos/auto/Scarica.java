package it.mitos.auto;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/** Scaricamento con ripresa: il file resta .parte finché dimensione e impronta non tornano. */
final class Scarica {
    interface Guida {
        /** Vero finché si può usare la rete: falso con CarPlay o un'altra app davanti. */
        boolean attivo();
        boolean annullato();
        void avanzamento(long fatti, long totale, String fase);
    }

    static final class Annullato extends IOException { Annullato() { super("Annullato"); } }

    static void file(String url, File dst, long byteAttesi, String sha, Guida g) throws Exception {
        File parte = new File(dst.getPath() + ".parte");
        long manca = byteAttesi - parte.length();
        if (dst.getParentFile().getUsableSpace() < manca + 200_000_000L && manca > 0)
            throw new IOException("Spazio insufficiente");
        int errori = 0;
        while (parte.length() < byteAttesi) {
            aspetta(g);
            try {
                long prima = parte.length();
                pezzo(url, parte, byteAttesi, g);
                if (parte.length() > prima) errori = 0;
            } catch (Annullato e) {
                throw e;
            } catch (IOException e) {
                if (++errori > 8) throw e;
                Registro.avviso("Rete", "Ripresa dopo errore: " + e.getMessage());
                for (int i = 0; i < Math.min(30, errori * 3) * 2; i++) {
                    if (g.annullato()) throw new Annullato();
                    Thread.sleep(500);
                }
            }
        }
        if (parte.length() != byteAttesi) { parte.delete(); throw new IOException("Dimensione non corretta"); }
        String h = impronta(parte, byteAttesi, g);
        if (!h.equalsIgnoreCase(sha)) { parte.delete(); throw new IOException("Impronta non corretta: file scartato"); }
        dst.delete();
        if (!parte.renameTo(dst)) throw new IOException("File non spostabile");
    }

    private static void aspetta(Guida g) throws Exception {
        boolean detto = false;
        while (!g.attivo()) {
            if (g.annullato()) throw new Annullato();
            if (!detto) { Registro.info("Rete", "Download fermo: MiToS non è davanti"); detto = true; }
            Thread.sleep(1000);
        }
        if (g.annullato()) throw new Annullato();
    }

    private static void pezzo(String url, File parte, long tot, Guida g) throws Exception {
        long da = parte.length();
        HttpURLConnection c = apri(url, da);
        try {
            int s = c.getResponseCode();
            if (s == 416) { parte.delete(); throw new IOException("Ripresa rifiutata"); }
            if (s != 200 && s != 206) throw new IOException("Risposta " + s);
            if (s == 200) da = 0;
            try (InputStream in = c.getInputStream(); RandomAccessFile out = new RandomAccessFile(parte, "rw")) {
                out.setLength(da);
                out.seek(da);
                byte[] b = new byte[65536];
                long ultimo = 0, n = da;
                int l;
                while ((l = in.read(b)) > 0) {
                    out.write(b, 0, l);
                    n += l;
                    if (n > tot) throw new IOException("File più lungo del previsto");
                    if (g.annullato()) throw new Annullato();
                    if (!g.attivo()) return;
                    long ora = System.currentTimeMillis();
                    if (ora - ultimo > 1000) { ultimo = ora; g.avanzamento(n, tot, "scarico"); }
                }
                g.avanzamento(n, tot, "scarico");
            }
        } finally {
            c.disconnect();
        }
    }

    private static HttpURLConnection apri(String url, long da) throws IOException {
        if (!url.startsWith("https://")) throw new IOException("Indirizzo non sicuro");
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", "MiToS/" + Versioni.NATIVO_NOME);
        c.setRequestProperty("Accept-Encoding", "identity");
        if (da > 0) c.setRequestProperty("Range", "bytes=" + da + "-");
        return c;
    }

    static String testo(String url) throws IOException {
        HttpURLConnection c = apri(url + "?t=" + System.currentTimeMillis(), 0); // l'indice va letto fresco, non dalla cache
        c.setUseCaches(false);
        try {
            if (c.getResponseCode() != 200) throw new IOException("Risposta " + c.getResponseCode());
            try (InputStream in = c.getInputStream()) {
                java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
                byte[] b = new byte[8192];
                int l;
                while ((l = in.read(b)) > 0) { o.write(b, 0, l); if (o.size() > 1_000_000) throw new IOException("Risposta troppo lunga"); }
                return o.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }

    static String impronta(File f, long tot, Guida g) throws Exception {
        MessageDigest m = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[1 << 17];
            long n = 0, ultimo = 0;
            int l;
            while ((l = in.read(b)) > 0) {
                m.update(b, 0, l);
                n += l;
                if (g != null) {
                    if (g.annullato()) throw new Annullato();
                    long ora = System.currentTimeMillis();
                    if (ora - ultimo > 1000) { ultimo = ora; g.avanzamento(n, tot, "verifica"); }
                }
            }
        }
        StringBuilder s = new StringBuilder();
        for (byte x : m.digest()) s.append(String.format("%02x", x));
        return s.toString();
    }

    private Scarica() {}
}

package it.mitos.auto;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.json.JSONObject;

/**
 * Pagina, script e immagini. Versione 0 = quella dentro l'APK. Le altre stanno in files/contenuti/N.
 * Una versione nuova deve dichiararsi pronta entro il primo avvio, altrimenti si torna alla precedente.
 */
final class Contenuti {
    private final Context ctx;
    private final SharedPreferences p;
    private final File base;
    private final int inApk;
    private volatile int inUso; // versione della pagina aperta: resta quella finché non si ricarica

    Contenuti(Context c) {
        ctx = c.getApplicationContext();
        p = ctx.getSharedPreferences("contenuti", Context.MODE_PRIVATE);
        base = new File(ctx.getFilesDir(), "contenuti");
        inApk = numero(leggiAsset("web/versione.json"));
        // un APK più recente dei contenuti scaricati li sostituisce
        int a = p.getInt("attuale", 0);
        if (a != 0 && (a <= inApk || !cartella(a).isDirectory())) {
            p.edit().putInt("attuale", 0).putInt("precedente", 0).putInt("prova", -1).commit();
            Posti.elimina(base);
        }
    }

    private static int numero(String json) {
        try { return new JSONObject(json).getInt("contenuti"); } catch (Exception e) { return 0; }
    }

    private String leggiAsset(String n) {
        try (InputStream in = ctx.getAssets().open(n)) {
            byte[] b = new byte[in.available()];
            int o = 0, l;
            while (o < b.length && (l = in.read(b, o, b.length - o)) > 0) o += l;
            return new String(b, 0, o, "UTF-8");
        } catch (IOException e) { return "{}"; }
    }

    private File cartella(int n) { return new File(base, String.valueOf(n)); }

    synchronized int numeroAttuale() { int a = p.getInt("attuale", 0); return a == 0 ? inApk : a; }
    synchronized int numeroPrecedente() { int x = p.getInt("precedente", -1); return x < 0 ? -1 : x == 0 ? inApk : x; }
    synchronized boolean haPrecedente() { return p.getInt("precedente", -1) >= 0 && p.getInt("precedente", -1) != p.getInt("attuale", 0); }
    /** Vero se c'è una versione installata che la pagina aperta non usa ancora. */
    synchronized boolean inAttesa() { return inUso != p.getInt("attuale", 0); }
    synchronized int scartata() { return p.getInt("scartata", 0); }

    String nome() {
        try {
            int a = p.getInt("attuale", 0);
            if (a == 0) return new JSONObject(leggiAsset("web/versione.json")).optString("nome");
            try (InputStream in = new FileInputStream(new File(cartella(a), "versione.json"))) {
                byte[] b = new byte[4096];
                int l = in.read(b);
                return new JSONObject(new String(b, 0, Math.max(0, l), "UTF-8")).optString("nome");
            }
        } catch (Exception e) { return "?"; }
    }

    /** All'avvio della pagina: se la versione in prova non era arrivata in fondo, si torna indietro. */
    synchronized void primaDelCarico() { controllaProva(); inUso = p.getInt("attuale", 0); }

    private void controllaProva() {
        int prova = p.getInt("prova", -1), a = p.getInt("attuale", 0);
        if (prova < 0 || prova != a) return;
        int t = p.getInt("tentativi", 0);
        if (t >= 1) {
            Registro.avviso("Aggiornamenti", "Versione " + a + " non partita: torno alla precedente");
            indietro();
        } else p.edit().putInt("tentativi", t + 1).commit();
    }

    synchronized boolean inProva() { return inUso == p.getInt("attuale", 0) && p.getInt("prova", -1) == p.getInt("attuale", 0) && p.getInt("prova", -1) > 0; }

    synchronized void pronta() {
        if (inUso != p.getInt("attuale", 0)) return; // è ancora la pagina vecchia
        if (p.getInt("prova", -1) >= 0) Registro.info("Aggiornamenti", "Contenuti " + numeroAttuale() + " confermati");
        p.edit().putInt("prova", -1).putInt("tentativi", 0).commit();
    }

    synchronized boolean indietro() {
        int prec = p.getInt("precedente", -1), a = p.getInt("attuale", 0);
        if (prec < 0 || prec == a || (prec != 0 && !cartella(prec).isDirectory())) return false;
        p.edit().putInt("attuale", prec).putInt("precedente", -1).putInt("scartata", a).putInt("prova", -1).putInt("tentativi", 0).commit();
        Registro.info("Aggiornamenti", "Ripristinata la versione " + numeroAttuale());
        if (a != 0) Posti.elimina(cartella(a));
        return true;
    }

    /** Estrae lo zip già verificato e lo rende attuale. La versione in uso diventa la precedente. */
    synchronized void installa(File zip, int n) throws IOException {
        File tmp = new File(base, n + ".nuovo"), dst = cartella(n);
        Posti.elimina(tmp);
        if (!tmp.mkdirs()) throw new IOException("Cartella non creata");
        String radice = tmp.getCanonicalPath() + File.separator;
        long tot = 0;
        try (ZipInputStream z = new ZipInputStream(new BufferedInputStream(new FileInputStream(zip)))) {
            ZipEntry e;
            byte[] b = new byte[65536];
            while ((e = z.getNextEntry()) != null) {
                File f = new File(tmp, e.getName());
                if (!f.getCanonicalPath().startsWith(radice)) throw new IOException("Percorso non valido nello zip");
                if (e.isDirectory()) { f.mkdirs(); continue; }
                f.getParentFile().mkdirs();
                try (FileOutputStream o = new FileOutputStream(f)) {
                    int l;
                    while ((l = z.read(b)) > 0) {
                        o.write(b, 0, l);
                        if ((tot += l) > 100_000_000L) throw new IOException("Contenuti troppo grandi");
                    }
                    o.getFD().sync();
                }
            }
        }
        if (!new File(tmp, "index.html").isFile() || !new File(tmp, "versione.json").isFile()) throw new IOException("Contenuti incompleti");
        Posti.elimina(dst);
        if (!tmp.renameTo(dst)) throw new IOException("Contenuti non spostabili");
        int a = p.getInt("attuale", 0), vecchia = p.getInt("precedente", -1);
        p.edit().putInt("precedente", a).putInt("attuale", n).putInt("prova", n).putInt("tentativi", 0).commit();
        if (vecchia > 0 && vecchia != a && vecchia != n && vecchia != inUso) Posti.elimina(cartella(vecchia));
        Registro.info("Aggiornamenti", "Contenuti " + n + " installati, conservata la versione " + numeroPrecedente());
    }

    InputStream apri(String percorso) throws IOException {
        int a = inUso;
        if (a == 0) return ctx.getAssets().open("web/" + percorso);
        File f = new File(cartella(a), percorso);
        if (!f.getCanonicalPath().startsWith(cartella(a).getCanonicalPath() + File.separator)) throw new IOException("Percorso non valido");
        return new FileInputStream(f);
    }
}

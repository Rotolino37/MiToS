package it.mitos.auto;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.provider.Settings;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Aggiornamenti dalla release più recente della repo. Mai con un'altra app davanti. */
final class Aggiorna {
    static final String INDICE = Versioni.INDICE;
    private static final String BASE = Versioni.BASE;
    private final Context ctx;
    private final Contenuti cont;
    private final Mappe.Eco eco;
    private final ExecutorService lavoro = Executors.newSingleThreadExecutor();
    private volatile JSONObject ultimo;
    private volatile boolean occupato;

    Aggiorna(Context c, Contenuti k, Mappe.Eco e) { ctx = c.getApplicationContext(); cont = k; eco = e; }

    private final Scarica.Guida guida(final String cosa) {
        return new Scarica.Guida() {
            public boolean attivo() { return eco.davanti(); }
            public boolean annullato() { return false; }
            public void avanzamento(long n, long t, String fase) { dici("scarico", cosa, n, t, null); }
        };
    }

    private void dici(String stato, String cosa, long n, long t, String testo) {
        try {
            JSONObject o = new JSONObject().put("stato", stato).put("cosa", cosa).put("fatti", n).put("byte", t);
            if (testo != null) o.put("testo", testo);
            if (ultimo != null) o.put("nuovo", ultimo);
            eco.evento("aggiorna", o);
        } catch (Exception ignore) {}
    }

    /** Controlla e, per i contenuti, scarica e prepara. La pagina decide quando riavviarsi. */
    void controlla(final boolean aMano) {
        if (occupato) return;
        occupato = true;
        lavoro.execute(() -> {
            try {
                JSONObject o = new JSONObject(Scarica.testo(INDICE));
                ultimo = o;
                JSONObject c = o.getJSONObject("contenuti"), a = o.getJSONObject("apk");
                int n = c.getInt("n");
                boolean nativo = a.getInt("n") > Versioni.NATIVO, nuovi = n > cont.numeroAttuale() && c.optInt("nativo_min", 1) <= Versioni.NATIVO;
                if (nuovi && n == cont.scartata() && !aMano) { Registro.info("Aggiornamenti", "Contenuti " + n + " già scartati: non li riprovo da solo"); nuovi = false; }
                Registro.info("Aggiornamenti", "Release " + o.optString("nome") + ": contenuti " + (nuovi ? "nuovi" : "aggiornati") + ", app " + (nativo ? "nuova" : "aggiornata"));
                if (nuovi) {
                    controllaUrl(c.getString("url"));
                    File z = new File(ctx.getCacheDir(), "contenuti-" + n + ".zip");
                    Scarica.file(c.getString("url"), z, c.getLong("byte"), c.getString("sha256"), guida("contenuti"));
                    cont.installa(z, n);
                    z.delete();
                    dici("pronto", "contenuti", 1, 1, o.optString("nome"));
                } else if (cont.inAttesa()) dici("pronto", "contenuti", 1, 1, o.optString("nome"));
                else dici(nativo ? "app" : "aggiornato", "", 0, 0, o.optString("nome"));
            } catch (Exception e) {
                Registro.avviso("Aggiornamenti", "Controllo non riuscito: " + e);
                dici("errore", "", 0, 0, e instanceof java.io.FileNotFoundException || String.valueOf(e.getMessage()).contains("404") ? "Nessuna release pubblicata" : "Non riuscito: " + e.getMessage());
            } finally { occupato = false; }
        });
    }

    private static void controllaUrl(String u) throws IOException { if (!u.startsWith(BASE)) throw new IOException("Indirizzo non previsto"); }

    boolean puoInstallare() { return ctx.getPackageManager().canRequestPackageInstalls(); }

    /** Scarica l'APK e apre la conferma di Android: senza root il tocco su Installa resta necessario. */
    void installaApk(final android.app.Activity act) {
        if (!puoInstallare()) {
            Registro.info("Aggiornamenti", "Serve il permesso di installare app");
            act.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.getPackageName())));
            return;
        }
        final JSONObject o = ultimo;
        if (o == null || occupato) { Registro.avviso("Aggiornamenti", occupato ? "Un'altra operazione è in corso" : "Prima serve un controllo"); return; }
        occupato = true;
        lavoro.execute(() -> {
            try {
                JSONObject a = o.getJSONObject("apk");
                controllaUrl(a.getString("url"));
                File f = new File(ctx.getCacheDir(), "MiToS-" + a.getInt("n") + ".apk");
                Scarica.file(a.getString("url"), f, a.getLong("byte"), a.getString("sha256"), guida("app"));
                Registro.info("Aggiornamenti", "App scaricata e verificata: chiedo conferma ad Android");
                dici("conferma", "app", 1, 1, o.optString("nome"));
                sessione(f);
            } catch (Exception e) {
                Registro.errore("Aggiornamenti", "App non scaricata", e);
                dici("errore", "app", 0, 0, String.valueOf(e.getMessage()));
            } finally { occupato = false; }
        });
    }

    /** APK scelto da chi guida nella pagina File: decide sempre la conferma di Android. */
    void installaFile(final android.app.Activity act, String p) {
        if (!puoInstallare()) { act.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.getPackageName()))); return; }
        lavoro.execute(() -> {
            try { sessione(Archivio.lecito(p), null); } catch (Exception e) { Registro.errore("App", "Installazione da file", e); }
        });
    }

    private void sessione(File f) throws IOException { sessione(f, ctx.getPackageName()); }
    private void sessione(File f, String pacchetto) throws IOException {
        PackageInstaller pi = ctx.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        if (pacchetto != null) sp.setAppPackageName(pacchetto);
        int id = pi.createSession(sp);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(f); OutputStream out = s.openWrite("mitos", 0, f.length())) {
                byte[] b = new byte[65536];
                int l;
                while ((l = in.read(b)) > 0) out.write(b, 0, l);
                s.fsync(out);
            }
            Intent i = new Intent(ctx, InstallaRicevitore.class);
            s.commit(PendingIntent.getBroadcast(ctx, id, i, PendingIntent.FLAG_UPDATE_CURRENT).getIntentSender());
        }
    }
}

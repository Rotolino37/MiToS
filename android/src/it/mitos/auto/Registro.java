package it.mitos.auto;

import android.content.Context;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Registro unico di pagina e parte nativa: ultime righe in memoria, un file al giorno, sette giorni. */
final class Registro {
    private static final int MAX = 1500, GIORNI = 7;
    private static final ArrayDeque<String> righe = new ArrayDeque<>();
    private static final StringBuilder attesa = new StringBuilder();
    private static File cartella;
    private static Context ctx;

    static void avvia(Context c) {
        ctx = c.getApplicationContext();
        Thread t = new Thread(() -> {
            while (true) {
                try { Thread.sleep(5000); } catch (InterruptedException e) { return; }
                scarica();
            }
        }, "registro");
        t.setDaemon(true);
        t.start();
        info("Sistema", "MiToS nativo " + Versioni.NATIVO_NOME + " avviato");
    }

    static void info(String mod, String msg) { riga("I", mod, msg); }
    static void avviso(String mod, String msg) { riga("W", mod, msg); }

    static void errore(String mod, String msg, Throwable e) {
        StringWriter w = new StringWriter();
        if (e != null) e.printStackTrace(new PrintWriter(w));
        riga("E", mod, msg + (e == null ? "" : "\n" + w));
    }

    static synchronized void riga(String liv, String mod, String msg) {
        String s = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ITALY).format(new Date()) + " " + liv + " [" + mod + "] " + msg;
        android.util.Log.println("E".equals(liv) ? 6 : "W".equals(liv) ? 5 : 4, "MiToS", "[" + mod + "] " + msg);
        righe.addLast(s);
        while (righe.size() > MAX) righe.removeFirst();
        if (attesa.length() < 500000) attesa.append(s).append('\n');
    }

    static synchronized List<String> ultime(int n) {
        List<String> l = new ArrayList<>(righe);
        return l.subList(Math.max(0, l.size() - n), l.size());
    }

    static void scarica() {
        String s;
        synchronized (Registro.class) {
            if (attesa.length() == 0) return;
            s = attesa.toString();
            attesa.setLength(0);
        }
        try {
            File dove = new File(Posti.radice(ctx), "log"); // cambia dopo il primo consenso alla memoria
            if (!dove.equals(cartella) || !cartella.canWrite()) {
                cartella = dove;
                if (!cartella.isDirectory() && !cartella.mkdirs()) return;
                pulisci();
            }
            File f = new File(cartella, "mitos-" + new SimpleDateFormat("yyyy-MM-dd", Locale.ITALY).format(new Date()) + ".log");
            if (f.length() > 5_000_000) return;
            try (Writer w = new OutputStreamWriter(new FileOutputStream(f, true), "UTF-8")) { w.write(s); }
        } catch (Exception e) {
            android.util.Log.w("MiToS", "registro non scritto", e);
        }
    }

    private static void pulisci() {
        File[] l = cartella.listFiles();
        if (l == null) return;
        long limite = System.currentTimeMillis() - GIORNI * 86400000L;
        for (File f : l) if (f.getName().startsWith("mitos-") && f.lastModified() < limite) f.delete();
    }

    private Registro() {}
}

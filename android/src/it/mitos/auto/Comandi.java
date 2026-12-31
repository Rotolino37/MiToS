package it.mitos.auto;

import android.os.Handler;
import android.os.Looper;
import java.util.ArrayDeque;
import java.util.Deque;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Comandi di prova dalla pagina di controllo. Quelli pronti partono subito e leggono soltanto, salvo il ripristino del launcher.
 * Quelli liberi partono subito e senza alcun filtro, per scelta del proprietario: a proteggere la pagina sono il PIN e lo spegnimento a tempo.
 * Coordinate, numeri di telefono e indirizzi sono coperti nel rapporto; nella pagina si vedono solo nelle risposte dei comandi liberi.
 */
final class Comandi implements Debug.Azioni {
    /** Codice, nome, comando. */
    static final String[][] PRONTI = {
        {"launcher", "Rimetti MiToS come launcher", ""},
        {"schermata", "Schermata", "screencap -p /sdcard/MiToS/schermata.png"},
        {"davanti", "App davanti", "dumpsys activity activities | grep -E 'mResumedActivity|mFocusedStack|Stack #|Hist #'"},
        {"audio", "Audio e sorgente", "getprop sys.app_id; dumpsys audio | grep -A14 'Audio Focus stack'; dumpsys media_session | grep -E 'package=|state='; ps -A | grep -iE 'radio|syu.bt'"},
        {"memoria", "Memoria", "head -5 /proc/meminfo; dumpsys -t 60 meminfo | sed -n '/by process/,/by OOM/p' | head -45"},
        {"gps", "GPS", "settings get secure location_providers_allowed; dumpsys location | head -70"},
        {"carplay", "CarPlay", "getprop sys.carlink.type; dumpsys activity activities | grep -E 'Stack #|mResumedActivity|carlink'; dumpsys package com.syu.carlink | grep -E 'versionName'"},
        {"syu", "Proprietà della radio", "getprop | grep -iE 'syu|fyt|lsec|adb|app_id'"},
        {"registro", "Registro di Android", "logcat -d -v time -t 600 | grep -viE 'bt|phone|pbap|contact|dial|call|name|sms' | tail -250"},
    };
    private final MainActivity a;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Deque<JSONObject> esiti = new ArrayDeque<>();
    private int numero;
    /** Quanto l'ADB interno resta acceso: di fatto nessun limite per il singolo comando. */
    private static final int LIBERO = Adb.MINUTI * 60000;

    Comandi(MainActivity m) { a = m; }

    /** Chi ha già visto l'ultima risposta non le riceve di nuovo: possono essere lunghe e la pagina chiede ogni 3 secondi. */
    @Override public JSONObject stato(int visto) {
        JSONObject o = a.adb.stato();
        try {
            JSONArray p = new JSONArray(), e = new JSONArray();
            for (String[] q : PRONTI) p.put(new JSONArray().put(q[0]).put(q[1]));
            boolean nuovi;
            synchronized (esiti) { nuovi = esiti.isEmpty() || esiti.peekFirst().optInt("n") != visto; if (nuovi) for (JSONObject x : esiti) e.put(x); }
            o.put("pronti", p);
            if (nuovi) o.put("esiti", e);
        } catch (Exception ignore) {}
        return o;
    }

    @Override public String rapporto() {
        StringBuilder b = new StringBuilder();
        synchronized (esiti) { for (JSONObject x : esiti) b.append("\n\nCOMANDO ").append(x.optString("ora")).append("  ").append(copri(x.optString("nome"))).append('\n').append(copri(x.optString("testo"))); }
        return b.toString();
    }

    @Override public String fai(String azione, String testo) {
        if (azione.equals("accendi")) { h.post(() -> a.adb.accendi()); return null; }
        if (azione.equals("spegni")) { h.post(() -> a.adb.spegni("dalla pagina di controllo")); return null; }
        if (azione.equals("ferma")) { a.adb.fermaComando(); return null; }
        if (!a.adb.acceso()) return "Accendi prima l'ADB interno";
        if (azione.equals("pronto")) {
            for (String[] q : PRONTI) if (q[0].equals(testo)) {
                Registro.info("ADB", "Comando pronto: " + q[1]);
                if (q[0].equals("schermata")) { if (a.inChiamata()) return "Durante una chiamata no: si vedrebbero nome e numero"; a.adb.comando(q[2], 20000, r -> fotografa(q[1], r)); }
                else if (q[0].equals("launcher")) h.post(() -> a.rimettiLauncher(r -> scrivi(q[1], r)));
                else a.adb.comando(q[2], 30000, r -> scrivi(q[1], r));
                return null;
            }
            return "Comando sconosciuto";
        }
        if (!azione.equals("libero")) return "Azione sconosciuta";
        final String c = testo.trim();
        if (c.isEmpty()) return "Comando vuoto";
        if (c.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 60000) return "Oltre 60 KB il servizio di debug non lo accetta: copialo in un file e lancialo con sh";
        Registro.info("ADB", "Comando libero dalla pagina di controllo");
        a.tieniAdb();
        a.adb.comando(c, LIBERO, r -> scrivi(c, r, false, true));
        return null;
    }

    /** L'immagine resta in memoria finché MiToS è aperto: il file si cancella subito. */
    private volatile byte[] foto;
    @Override public byte[] foto() { return foto; }
    private void fotografa(String nome, String r) {
        java.io.File f = new java.io.File(Posti.radice(a), "schermata.png");
        try (java.io.DataInputStream in = new java.io.DataInputStream(new java.io.FileInputStream(f))) {
            byte[] b = new byte[(int) f.length()];
            in.readFully(b);
            foto = b;
            scrivi(nome, "", true, false);
        } catch (Exception e) { scrivi(nome, "Non riuscita. " + r); }
        f.delete();
    }

    private void scrivi(String nome, String testo) { scrivi(nome, testo, false, false); }
    private void scrivi(String nome, String testo, boolean conFoto, boolean intero) {
        String t = (intero ? testo : copri(testo)).trim();
        int max = intero ? 200000 : 40000;
        try {
            JSONObject o = new JSONObject().put("n", ++numero).put("ora", new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ITALY).format(new java.util.Date()))
                .put("nome", nome).put("testo", t.isEmpty() ? "Fatto, nessuna risposta" : t.length() > max ? t.substring(0, max) + "\n(tagliato)" : t).put("foto", conFoto);
            synchronized (esiti) { esiti.addFirst(o); int k = 0; for (JSONObject x : esiti) k += x.optString("testo").length(); while (esiti.size() > 12 || k > 600000 && esiti.size() > 1) k -= esiti.removeLast().optString("testo").length(); }
        } catch (Exception ignore) {}
    }

    static String copri(String s) {
        return s.replaceAll("-?\\d{1,3}[.,]\\d{4,}", "#").replaceAll("(?<![\\w.:=@/-])\\+?\\d{9,14}(?![\\w.:])", "#").replaceAll("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}", "#");
    }
}

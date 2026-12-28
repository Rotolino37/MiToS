package it.mitos.auto;

import android.os.Handler;
import android.os.Looper;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Comandi di prova dalla pagina di controllo. Quelli pronti partono subito e leggono soltanto, salvo il ripristino del launcher.
 * Quelli liberi vanno confermati uno per uno sullo schermo della radio. Coordinate, numeri di telefono e indirizzi sono coperti.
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
        {"finestre", "Finestre libere", "settings get global enable_freeform_support; settings get global force_resizable_activities; pm list features | grep -i window; dumpsys activity activities | grep -E 'Stack #|mResumedActivity|isInStackLocked|freeform'; dumpsys package com.syu.carlink | grep -iE 'versionName|resiz' "},
        {"syu", "Proprietà della radio", "getprop | grep -iE 'syu|fyt|lsec|adb|app_id'"},
        {"registro", "Registro di Android", "logcat -d -v time -t 600 | grep -viE 'bt|phone|pbap|contact|dial|call|name|sms' | tail -250"},
    };
    /** Mai: CANbus, MCU, risoluzione, disinstallazioni, cancellazioni di dati. Vale anche con la conferma sullo schermo. */
    private static final Pattern VIETATI = Pattern.compile("canbus|\\bmcu|\\bwm\\s+(size|density|overscan)|uninstall|pm\\s+clear|\\bmkfs|\\bdd\\b|\\brm\\b|format|recovery|bootloader|fastboot|remount|factory|MASTER_CLEAR|wipe", Pattern.CASE_INSENSITIVE);
    private final MainActivity a;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Deque<JSONObject> esiti = new ArrayDeque<>();
    private int numero, attesa;
    private String libero;

    Comandi(MainActivity m) { a = m; }

    @Override public JSONObject stato() {
        JSONObject o = a.adb.stato();
        try {
            JSONArray p = new JSONArray(), e = new JSONArray();
            for (String[] q : PRONTI) p.put(new JSONArray().put(q[0]).put(q[1]));
            synchronized (esiti) { for (JSONObject x : esiti) e.put(x); }
            o.put("pronti", p).put("esiti", e);
        } catch (Exception ignore) {}
        return o;
    }

    @Override public String rapporto() {
        StringBuilder b = new StringBuilder();
        synchronized (esiti) { for (JSONObject x : esiti) b.append("\n\nCOMANDO ").append(x.optString("ora")).append("  ").append(x.optString("nome")).append('\n').append(x.optString("testo")); }
        return b.toString();
    }

    @Override public String fai(String azione, String testo) {
        if (azione.equals("accendi")) { h.post(() -> a.adb.accendi()); return null; }
        if (azione.equals("spegni")) { h.post(() -> a.adb.spegni("dalla pagina di controllo")); return null; }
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
        if (testo.trim().isEmpty() || testo.length() > 1500) return "Comando vuoto o troppo lungo";
        if (VIETATI.matcher(testo).find()) return "Comando bloccato: tocca parti della radio che MiToS non modifica";
        if (!a.davanti()) return "Apri MiToS sulla radio: il comando va confermato sullo schermo";
        h.post(() -> {
            libero = testo.trim();
            attesa = ++numero;
            int mio = attesa;
            try { a.evento("chiede", new JSONObject().put("id", mio).put("testo", libero)); } catch (Exception ignore) {}
            h.postDelayed(() -> { if (attesa == mio) risposta(mio, false); }, 60000);
        });
        return null;
    }

    void risposta(int id, boolean si) {
        if (id != attesa || libero == null) return;
        final String c = libero;
        attesa = 0;
        libero = null;
        a.evento("chiede", new JSONObject());
        if (!si) { scrivi(c, "Non confermato sulla radio"); return; }
        Registro.info("ADB", "Comando libero confermato");
        a.adb.comando(c, 30000, r -> scrivi(c, r));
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
            scrivi(nome, "", true);
        } catch (Exception e) { scrivi(nome, "Non riuscita. " + r, false); }
        f.delete();
    }

    private void scrivi(String nome, String testo) { scrivi(nome, testo, false); }
    private void scrivi(String nome, String testo, boolean conFoto) {
        String t = copri(testo).trim();
        try {
            JSONObject o = new JSONObject().put("n", ++numero).put("ora", new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ITALY).format(new java.util.Date()))
                .put("nome", nome).put("testo", t.isEmpty() ? "Fatto, nessuna risposta" : t.length() > 40000 ? t.substring(0, 40000) + "\n(tagliato)" : t).put("foto", conFoto);
            synchronized (esiti) { esiti.addFirst(o); while (esiti.size() > 12) esiti.removeLast(); }
        } catch (Exception ignore) {}
    }

    static String copri(String s) {
        return s.replaceAll("-?\\d{1,3}[.,]\\d{4,}", "#").replaceAll("(?<![\\w.:=@/-])\\+?\\d{9,14}(?![\\w.:])", "#").replaceAll("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}", "#");
    }
}

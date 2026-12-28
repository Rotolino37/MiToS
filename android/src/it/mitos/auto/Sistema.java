package it.mitos.auto;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.net.Uri;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Environment;
import android.os.StatFs;
import android.provider.Settings;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Impostazioni di Android con la maschera di MiToS. Solo le voci elencate qui: risoluzione, MCU, CANbus e modello dell'auto non ci sono.
 * Quelle protette si scrivono dopo l'approvazione dell'ADB interno. Nomi delle reti e password non finiscono nel registro.
 */
@SuppressWarnings("deprecation")
final class Sistema {
    private static final String[] ANIMAZIONI = {Settings.Global.WINDOW_ANIMATION_SCALE, Settings.Global.TRANSITION_ANIMATION_SCALE, Settings.Global.ANIMATOR_DURATION_SCALE};
    private static final String FINESTRE = "enable_freeform_support", MISURE = "force_resizable_activities";
    private static final Map<String, String> PAGINE = new HashMap<>();
    static {
        PAGINE.put("svil", Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
        PAGINE.put("lingua", Settings.ACTION_LOCALE_SETTINGS);
        PAGINE.put("tastiera", Settings.ACTION_INPUT_METHOD_SETTINGS);
        PAGINE.put("data", Settings.ACTION_DATE_SETTINGS);
        PAGINE.put("wifi", Settings.ACTION_WIFI_SETTINGS);
        PAGINE.put("casa", Settings.ACTION_HOME_SETTINGS);
        PAGINE.put("memoria", Settings.ACTION_INTERNAL_STORAGE_SETTINGS);
        PAGINE.put("android", Settings.ACTION_SETTINGS);
    }
    private final MainActivity a;
    private final ContentResolver cr;
    private final WifiManager wifi;
    private boolean ascolta;

    Sistema(MainActivity m) { a = m; cr = m.getApplicationContext().getContentResolver(); wifi = (WifiManager) m.getApplicationContext().getSystemService(Context.WIFI_SERVICE); }

    private boolean protette() { return a.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED; }
    private float scala(String k) { return Settings.Global.getFloat(cr, k, 1f); }

    JSONObject leggi() {
        JSONObject o = new JSONObject();
        try {
            ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
            ((ActivityManager) a.getSystemService(Context.ACTIVITY_SERVICE)).getMemoryInfo(m);
            StatFs s = new StatFs(Environment.getDataDirectory().getPath());
            int pos = Settings.Secure.getInt(cr, Settings.Secure.LOCATION_MODE, 0);
            o.put("protette", protette()).put("modifica", Settings.System.canWrite(a))
                .put("wifi", wifi != null && wifi.isWifiEnabled())
                .put("suoni", Settings.System.getInt(cr, Settings.System.SOUND_EFFECTS_ENABLED, 0) == 1)
                .put("oraauto", Settings.Global.getInt(cr, Settings.Global.AUTO_TIME, 0) == 1)
                .put("posizione", pos == 0 ? "Spenta" : pos == 1 ? "Solo GPS" : "GPS e reti")
                .put("animazioni", scala(ANIMAZIONI[1]) == 0 ? "Spente" : scala(ANIMAZIONI[1]) < 1 ? "0.5x" : "1x")
                .put("debugusb", Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, 0) == 1)
                .put("finestre", Settings.Global.getInt(cr, FINESTRE, 0) == 1)
                .put("finestreAttive", a.getPackageManager().hasSystemFeature("android.software.freeform_window_management") || Settings.Global.getInt(cr, FINESTRE, 0) == 1 && avviataDopo())
                .put("lingua", a.getResources().getConfiguration().getLocales().get(0).getDisplayName())
                .put("fuso", java.util.TimeZone.getDefault().getID())
                .put("ram", m.availMem / 1048576).put("scarsa", m.lowMemory)
                .put("libero", s.getAvailableBytes()).put("totale", s.getTotalBytes());
            JSONArray u = new JSONArray();
            File[] l = new File("/storage").listFiles();
            if (l != null) for (File f : l) if (!f.getName().equals("emulated") && !f.getName().equals("self") && f.getTotalSpace() > 0) u.put(new JSONObject().put("n", f.getName()).put("libero", f.getUsableSpace()).put("totale", f.getTotalSpace()));
            o.put("chiavette", u);
            if (wifi != null && wifi.isWifiEnabled()) {
                WifiInfo w = wifi.getConnectionInfo();
                if (w != null && w.getNetworkId() != -1) o.put("rete", nudo(w.getSSID())).put("segnale", WifiManager.calculateSignalLevel(w.getRssi(), 4)).put("ip", String.valueOf(Debug.ip()));
            }
        } catch (Exception e) { Registro.errore("Sistema", "Lettura impostazioni", e); }
        return o;
    }

    /** Le finestre libere valgono dal riavvio dopo la scelta. */
    private boolean avviataDopo() { return a.getSharedPreferences("sistema", 0).getLong("finestre", Long.MAX_VALUE) < System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime(); }

    /** Vuoto se fatto, altrimenti il motivo. */
    String imposta(String k, String v) {
        boolean si = "1".equals(v);
        try {
            switch (k) {
                case "wifi": return wifi != null && wifi.setWifiEnabled(si) ? "" : "Il Wi-Fi non risponde";
                case "suoni":
                    if (!Settings.System.canWrite(a)) { a.apriPagina(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + a.getPackageName()))); return "Consenti a MiToS la modifica delle impostazioni, poi ripeti"; }
                    Settings.System.putInt(cr, Settings.System.SOUND_EFFECTS_ENABLED, si ? 1 : 0);
                    return "";
                case "oraauto": case "posizione": case "animazioni": case "debugusb": case "finestre":
                    if (!protette()) return "Serve l'ADB interno: accendilo una volta da Opzioni sviluppatore";
                    break;
                default: return "Voce sconosciuta";
            }
            if (k.equals("oraauto")) Settings.Global.putInt(cr, Settings.Global.AUTO_TIME, si ? 1 : 0);
            if (k.equals("posizione")) Settings.Secure.putInt(cr, Settings.Secure.LOCATION_MODE, "Spenta".equals(v) ? 0 : "Solo GPS".equals(v) ? 1 : 3);
            if (k.equals("animazioni")) for (String q : ANIMAZIONI) Settings.Global.putFloat(cr, q, "Spente".equals(v) ? 0f : "0.5x".equals(v) ? .5f : 1f);
            if (k.equals("debugusb")) Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, si ? 1 : 0);
            if (k.equals("finestre")) {
                Settings.Global.putInt(cr, FINESTRE, si ? 1 : 0);
                Settings.Global.putInt(cr, MISURE, si ? 1 : 0);
                a.getSharedPreferences("sistema", 0).edit().putLong("finestre", si ? System.currentTimeMillis() : Long.MAX_VALUE).apply();
            }
            Registro.info("Sistema", "Impostazione di Android: " + k + " " + v);
            return "";
        } catch (Exception e) { Registro.errore("Sistema", "Impostazione " + k, e); return "Android non lo permette"; }
    }

    boolean pagina(String k) { String p = PAGINE.get(k); return p != null && a.impostazione(p); }

    // ---------- Wi-Fi ----------

    private static String nudo(String s) { return s == null ? "" : s.length() > 1 && s.startsWith("\"") && s.endsWith("\"") ? s.substring(1, s.length() - 1) : s; }

    private final BroadcastReceiver novita = new BroadcastReceiver() { @Override public void onReceive(Context c, Intent i) { a.evento("reti", new JSONObject()); } };
    /** Si ascolta solo mentre la pagina delle reti è aperta. */
    void reti(boolean si) {
        if (wifi == null) return;
        if (si && !ascolta) {
            IntentFilter f = new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
            f.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
            f.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
            a.registerReceiver(novita, f);
            ascolta = true;
        }
        if (si) wifi.startScan();
        if (!si && ascolta) { a.unregisterReceiver(novita); ascolta = false; }
    }

    JSONArray elencoReti() {
        JSONArray r = new JSONArray();
        if (wifi == null || !wifi.isWifiEnabled()) return r;
        try {
            Map<String, Integer> note = new HashMap<>();
            List<WifiConfiguration> c = wifi.getConfiguredNetworks();
            if (c != null) for (WifiConfiguration w : c) note.put(nudo(w.SSID), w.networkId);
            Map<String, ScanResult> viste = new HashMap<>();
            for (ScanResult s : wifi.getScanResults()) if (s.SSID != null && !s.SSID.isEmpty() && (viste.get(s.SSID) == null || viste.get(s.SSID).level < s.level)) viste.put(s.SSID, s);
            List<ScanResult> l = new ArrayList<>(viste.values());
            l.sort((x, y) -> y.level - x.level);
            String ora = wifi.getConnectionInfo() == null || wifi.getConnectionInfo().getNetworkId() == -1 ? "" : nudo(wifi.getConnectionInfo().getSSID());
            for (ScanResult s : l) r.put(new JSONObject().put("n", s.SSID).put("s", WifiManager.calculateSignalLevel(s.level, 4)).put("chiusa", s.capabilities.contains("WPA") || s.capabilities.contains("WEP")).put("wep", s.capabilities.contains("WEP")).put("nota", note.containsKey(s.SSID)).put("ora", s.SSID.equals(ora)));
        } catch (Exception e) { Registro.errore("Sistema", "Elenco reti", e); }
        return r;
    }

    String collega(String nome, String chiave) {
        if (wifi == null) return "Wi-Fi assente";
        int id = -1;
        List<WifiConfiguration> c = wifi.getConfiguredNetworks();
        if (c != null) for (WifiConfiguration w : c) if (nudo(w.SSID).equals(nome)) id = w.networkId;
        if (id == -1 || !chiave.isEmpty()) {
            WifiConfiguration w = new WifiConfiguration();
            w.SSID = "\"" + nome + "\"";
            if (chiave.isEmpty()) w.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
            else { if (chiave.length() < 8) return "La password ha almeno 8 caratteri"; w.preSharedKey = "\"" + chiave + "\""; }
            if (id != -1) { w.networkId = id; id = wifi.updateNetwork(w); } else id = wifi.addNetwork(w);
        }
        if (id == -1) return "Rete non accettata: usa la pagina originale";
        wifi.disconnect();
        boolean ok = wifi.enableNetwork(id, true) && wifi.reconnect();
        Registro.info("Sistema", ok ? "Wi-Fi: collegamento chiesto" : "Wi-Fi: collegamento rifiutato");
        return ok ? "" : "Collegamento rifiutato";
    }

    String dimentica(String nome) {
        List<WifiConfiguration> c = wifi == null ? null : wifi.getConfiguredNetworks();
        if (c != null) for (WifiConfiguration w : c) if (nudo(w.SSID).equals(nome)) return wifi.removeNetwork(w.networkId) ? "" : "Creata dalle impostazioni di Android: toglila da lì";
        return "Rete non trovata";
    }

    // ---------- app ----------

    /** Parti della radio, di Android e motore web: mai nell'elenco, neanche se risultano installate a parte. */
    private static final java.util.regex.Pattern FISSE = java.util.regex.Pattern.compile("^(com\\.(syu|fyt|lsec|sprd|android|unisoc)|android|it\\.mitos)(\\..*)?$|^com\\.google\\.android\\.(gms|gsf|webview).*");
    private static boolean libere(ApplicationInfo i) { return (i.flags & ApplicationInfo.FLAG_SYSTEM) == 0 && !FISSE.matcher(i.packageName).matches(); }

    /** App aggiunte dall'utente: quelle di fabbrica non si toccano da qui. */
    JSONArray app() {
        JSONArray r = new JSONArray();
        PackageManager pm = a.getPackageManager();
        List<Object[]> l = new ArrayList<>();
        for (ApplicationInfo i : pm.getInstalledApplications(0)) if (libere(i)) l.add(new Object[] {String.valueOf(i.loadLabel(pm)), i});
        l.sort((x, y) -> ((String) x[0]).compareToIgnoreCase((String) y[0]));
        for (Object[] q : l) try {
            ApplicationInfo i = (ApplicationInfo) q[1];
            r.put(new JSONObject().put("n", q[0]).put("p", i.packageName).put("v", pm.getPackageInfo(i.packageName, 0).versionName).put("b", new File(i.sourceDir).length()));
        } catch (Exception ignore) {}
        return r;
    }
    private boolean utente(String p) { try { return libere(a.getPackageManager().getApplicationInfo(p, 0)); } catch (Exception e) { return false; } }
    boolean azione(String p, String f) {
        if (!utente(p)) return false;
        if (f.equals("togli")) return a.apriPagina(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + p)));
        if (f.equals("info")) return a.apriPagina(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + p)));
        return false;
    }
    /** Chiude in sottofondo solo le app aggiunte dall'utente: quelle della radio, di sistema e il motore web restano. */
    int libera() {
        ActivityManager m = (ActivityManager) a.getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo x = new ActivityManager.MemoryInfo();
        m.getMemoryInfo(x);
        long prima = x.availMem;
        for (ApplicationInfo i : a.getPackageManager().getInstalledApplications(0)) if (libere(i)) m.killBackgroundProcesses(i.packageName);
        m.getMemoryInfo(x);
        return (int) Math.max(0, (x.availMem - prima) / 1048576);
    }

    // ---------- CarPlay in finestra, prova ----------

    /** Finestra libera di Android 8.1 sulla parte destra: MiToS resta visibile a sinistra. */
    String carplayFinestra() {
        Intent i = a.getPackageManager().getLaunchIntentForPackage("com.syu.carlink");
        if (i == null) return "Car Link non trovato";
        try {
            android.util.DisplayMetrics d = new android.util.DisplayMetrics();
            a.getWindowManager().getDefaultDisplay().getRealMetrics(d);
            ActivityOptions o = ActivityOptions.makeBasic().setLaunchBounds(new Rect(d.widthPixels * 7 / 20, 0, d.widthPixels, d.heightPixels));
            String modo = "bordi";
            try { ActivityOptions.class.getMethod("setLaunchStackId", int.class).invoke(o, 2); modo = "finestra libera"; } catch (Exception e) {
                try { ActivityOptions.class.getMethod("setLaunchWindowingMode", int.class).invoke(o, 5); modo = "finestra libera"; } catch (Exception ignore) {}
            }
            Registro.info("CarPlay", "Prova in finestra: " + modo);
            a.carplayInFinestra(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), o);
            return "";
        } catch (Exception e) { Registro.errore("CarPlay", "Prova in finestra", e); return "Android ha rifiutato la finestra"; }
    }
}

package it.mitos.auto;

import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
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
    private static final Map<String, String> PAGINE = new HashMap<>();
    static {
        PAGINE.put("svil", Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
        PAGINE.put("tastiera", Settings.ACTION_INPUT_METHOD_SETTINGS);
        PAGINE.put("wifi", Settings.ACTION_WIFI_SETTINGS);
        PAGINE.put("memoria", Settings.ACTION_INTERNAL_STORAGE_SETTINGS);
        PAGINE.put("android", Settings.ACTION_SETTINGS);
    }
    static final String SERVE = "Serve l'ADB interno: accendilo una volta da Opzioni sviluppatore";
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
            o.put("sopra", Settings.canDrawOverlays(a)).put("protette", protette()).put("modifica", Settings.System.canWrite(a))
                .put("wifi", wifi != null && wifi.isWifiEnabled())
                .put("suoni", Settings.System.getInt(cr, Settings.System.SOUND_EFFECTS_ENABLED, 0) == 1)
                .put("oraauto", Settings.Global.getInt(cr, Settings.Global.AUTO_TIME, 0) == 1)
                .put("posizione", pos == 0 ? "Spenta" : pos == 1 ? "Solo GPS" : "GPS e reti")
                .put("animazioni", scala(ANIMAZIONI[1]) == 0 ? "Spente" : scala(ANIMAZIONI[1]) < 1 ? "0.5x" : "1x")
                .put("debugusb", Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, 0) == 1)
                .put("tocchi", Settings.System.getInt(cr, "show_touches", 0) == 1).put("puntatore", Settings.System.getInt(cr, "pointer_location", 0) == 1)
                .put("sveglia", Settings.Global.getInt(cr, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, 0) != 0).put("verifica", Settings.Global.getInt(cr, "verifier_verify_adb_installs", 1) == 1)
                .put("ore24", android.text.format.DateFormat.is24HourFormat(a)).put("fusoauto", Settings.Global.getInt(cr, Settings.Global.AUTO_TIME_ZONE, 0) == 1)
                .put("caratteri", Math.round(Settings.System.getFloat(cr, Settings.System.FONT_SCALE, 1f) * 100) + "%")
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

    /** Vuoto se fatto, altrimenti il motivo. */
    String imposta(String k, String v) {
        boolean si = "1".equals(v);
        try {
            switch (k) {
                case "wifi": return wifi != null && wifi.setWifiEnabled(si) ? "" : "Il Wi-Fi non risponde";
                case "suoni": case "ore24": case "tocchi": case "puntatore": case "caratteri":
                    if (!Settings.System.canWrite(a)) { a.apriPagina(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + a.getPackageName()))); return "Consenti a MiToS la modifica delle impostazioni, poi ripeti"; }
                    if (k.equals("suoni")) Settings.System.putInt(cr, Settings.System.SOUND_EFFECTS_ENABLED, si ? 1 : 0);
                    else if (k.equals("ore24")) Settings.System.putString(cr, Settings.System.TIME_12_24, si ? "24" : "12");
                    else if (k.equals("caratteri")) { float x = Integer.parseInt(v.replace("%", "")) / 100f; if (x < .8f || x > 1.35f) return "Misura non valida"; Settings.System.putFloat(cr, Settings.System.FONT_SCALE, x); }
                    else return a.conAdb("settings put system " + (k.equals("tocchi") ? "show_touches " : "pointer_location ") + (si ? 1 : 0), x -> a.evento("sistema", new JSONObject())); // voci nascoste: Android le lascia scrivere solo da ADB
                    return "";
                case "oraauto": case "posizione": case "animazioni": case "debugusb": case "fusoauto": case "sveglia": case "verifica":
                    if (!protette()) return SERVE;
                    break;
                default: return "Voce sconosciuta";
            }
            if (k.equals("oraauto")) Settings.Global.putInt(cr, Settings.Global.AUTO_TIME, si ? 1 : 0);
            if (k.equals("posizione")) Settings.Secure.putInt(cr, Settings.Secure.LOCATION_MODE, "Spenta".equals(v) ? 0 : "Solo GPS".equals(v) ? 1 : 3);
            if (k.equals("animazioni")) for (String q : ANIMAZIONI) Settings.Global.putFloat(cr, q, "Spente".equals(v) ? 0f : "0.5x".equals(v) ? .5f : 1f);
            if (k.equals("debugusb")) Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, si ? 1 : 0);
            if (k.equals("fusoauto")) Settings.Global.putInt(cr, Settings.Global.AUTO_TIME_ZONE, si ? 1 : 0);
            if (k.equals("sveglia")) Settings.Global.putInt(cr, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, si ? 7 : 0);
            if (k.equals("verifica")) Settings.Global.putInt(cr, "verifier_verify_adb_installs", si ? 1 : 0);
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

    // ---------- data, fuso, lingua, tastiera ----------

    /** Fuso orario o ora a mano: Android li cambia solo da ADB. */
    String orologio(String fuso, long quando) {
        if (fuso != null && !fuso.isEmpty()) {
            if (!java.util.Arrays.asList(java.util.TimeZone.getAvailableIDs()).contains(fuso)) return "Fuso sconosciuto";
            return a.conAdb("settings put global auto_time_zone 0; cmd alarm set-timezone " + fuso + " || service call alarm 3 s16 " + fuso, r -> { java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(fuso)); a.evento("sistema", new JSONObject()); });
        }
        if (quando < 1767225600000L || quando > 4102444800000L) return "Data non valida";
        final long chiesto = android.os.SystemClock.elapsedRealtime();
        return a.conAdb("settings put global auto_time 0", r -> a.adb.comando("cmd alarm set-time " + (quando + android.os.SystemClock.elapsedRealtime() - chiesto), 15000, x -> a.evento("sistema", new JSONObject())));
    }

    /** Permesso di coprire lo schermo: serve a non far vedere la schermata originale della radio mentre si apre in sottofondo. */
    String sopra() {
        if (a.adb.autorizzato()) return a.conAdb("appops set " + a.getPackageName() + " SYSTEM_ALERT_WINDOW allow", r -> a.evento("sistema", new JSONObject()));
        return a.apriPagina(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + a.getPackageName()))) ? "" : "Pagina assente su questa radio";
    }

    JSONObject lingue() {
        JSONObject o = new JSONObject();
        try {
            JSONArray l = new JSONArray(), t = new JSONArray();
            for (String c : new String[] {"it-IT", "en-GB", "de-CH", "de-DE", "fr-CH", "fr-FR", "es-ES", "pt-PT", "sq-AL"}) { java.util.Locale x = java.util.Locale.forLanguageTag(c); String n = x.getDisplayName(x); l.put(new JSONObject().put("c", c).put("n", n.substring(0, 1).toUpperCase(x) + n.substring(1)).put("ora", c.equals(a.getResources().getConfiguration().getLocales().get(0).toLanguageTag()))); }
            android.view.inputmethod.InputMethodManager m = (android.view.inputmethod.InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
            String ora = Settings.Secure.getString(cr, Settings.Secure.DEFAULT_INPUT_METHOD);
            for (android.view.inputmethod.InputMethodInfo i : m.getInputMethodList()) t.put(new JSONObject().put("c", i.getId()).put("n", String.valueOf(i.loadLabel(a.getPackageManager()))).put("ora", i.getId().equals(ora)));
            o.put("lingue", l).put("tastiere", t);
        } catch (Exception e) { Registro.errore("Sistema", "Lingue", e); }
        return o;
    }
    String tastiera(String id) {
        if (!protette()) return SERVE;
        android.view.inputmethod.InputMethodManager m = (android.view.inputmethod.InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
        for (android.view.inputmethod.InputMethodInfo i : m.getInputMethodList()) if (i.getId().equals(id)) {
            String l = Settings.Secure.getString(cr, Settings.Secure.ENABLED_INPUT_METHODS);
            if (l == null) l = "";
            boolean c = false;
            for (String x : l.split(":")) if (x.split(";")[0].equals(id)) c = true;
            if (!c) Settings.Secure.putString(cr, Settings.Secure.ENABLED_INPUT_METHODS, l.isEmpty() ? id : l + ":" + id);
            Settings.Secure.putString(cr, Settings.Secure.DEFAULT_INPUT_METHOD, id);
            return "";
        }
        return "Tastiera non trovata";
    }
    String lingua(String c) {
        final java.util.Locale l = java.util.Locale.forLanguageTag(c);
        if (l.getLanguage().isEmpty()) return "Lingua sconosciuta";
        String p = "android.permission.CHANGE_CONFIGURATION";
        if (a.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED) return cambiaLingua(l);
        return a.conAdb("pm grant " + a.getPackageName() + " " + p, r -> a.avviso(cambiaLingua(l)));
    }
    private String cambiaLingua(java.util.Locale l) {
        try { Class.forName("com.android.internal.app.LocalePicker").getMethod("updateLocale", java.util.Locale.class).invoke(null, l); return ""; }
        catch (Exception e) { Registro.avviso("Sistema", "Lingua: " + e); return "Android non lo permette: usa la pagina originale"; }
    }

    /** Dati della radio, senza numeri di serie. */
    JSONObject radio() {
        JSONObject o = new JSONObject();
        try {
            long s = android.os.SystemClock.elapsedRealtime() / 60000;
            o.put("Modello", android.os.Build.MODEL).put("Android", android.os.Build.VERSION.RELEASE + ", livello " + android.os.Build.VERSION.SDK_INT).put("Aggiornamenti di sicurezza", String.valueOf(android.os.Build.VERSION.SECURITY_PATCH))
                .put("Versione del sistema", android.os.Build.DISPLAY).put("Kernel", System.getProperty("os.version")).put("Processore", android.os.Build.HARDWARE + ", " + Runtime.getRuntime().availableProcessors() + " core, " + android.os.Build.SUPPORTED_ABIS[0])
                .put("Accesa da", s < 60 ? s + " min" : s < 2880 ? s / 60 + " h " + s % 60 + " min" : s / 1440 + " giorni");
            for (String p : new String[] {"com.syu.ms", "com.syu.canbus", "com.syu.carlink", "com.syu.bt", "com.syu.radio"}) try { o.put(p, a.getPackageManager().getPackageInfo(p, 0).versionName); } catch (Exception ignore) {}
        } catch (Exception ignore) {}
        return o;
    }

    // ---------- app ----------

    /** Parti della radio, di Android e motore web: mai nell'elenco, neanche se risultano installate a parte. */
    private static final java.util.regex.Pattern FISSE = java.util.regex.Pattern.compile("^(com\\.(syu|fyt|lsec|sprd|android|unisoc)|android|it\\.mitos)(\\..*)?$|^com\\.google\\.android\\.(gms|gsf|webview).*");
    private static boolean libere(ApplicationInfo i) { return (i.flags & ApplicationInfo.FLAG_SYSTEM) == 0 && !FISSE.matcher(i.packageName).matches(); }

    /** Senza queste la radio non funziona: niente arresto né disattivazione. */
    private static final java.util.regex.Pattern VITALI = java.util.regex.Pattern.compile("^(android|it\\.mitos.*|com\\.syu\\.(ms|ps|ss|us|canbus|carlink|bt|radio|steer|eq|settings)|com\\.(sprd|unisoc|spreadtrum|fyt|lsec)\\..*|com\\.android\\.(systemui|settings|phone|providers\\..*|bluetooth.*|packageinstaller|shell|server\\..*|externalstorage|webview|chrome|certinstaller|defcontainer|location\\.fused|inputdevices|keychain|nfc|se|wallpaper.*|launcher.*|vpndialogs|inputmethod\\..*)|com\\.google\\.android\\.(webview|gms|gsf|packageinstaller|ext\\..*|inputmethod\\..*))$");
    private boolean vitale(ApplicationInfo i) {
        String t = Settings.Secure.getString(cr, Settings.Secure.DEFAULT_INPUT_METHOD);
        boolean icona = a.getPackageManager().getLaunchIntentForPackage(i.packageName) != null;
        return VITALI.matcher(i.packageName).matches() || t != null && t.startsWith(i.packageName + "/") || (i.flags & ApplicationInfo.FLAG_SYSTEM) != 0 && !icona && i.enabled;
    }

    /** Tutte le app: "u" aggiunta da chi guida, "s" della radio, "x" disattivata. Quelle di sistema senza schermata non compaiono. */
    JSONArray app() {
        JSONArray r = new JSONArray();
        PackageManager pm = a.getPackageManager();
        List<Object[]> l = new ArrayList<>();
        for (ApplicationInfo i : pm.getInstalledApplications(0)) if (libere(i) || !i.enabled || pm.getLaunchIntentForPackage(i.packageName) != null) l.add(new Object[] {String.valueOf(i.loadLabel(pm)), i});
        l.sort((x, y) -> ((String) x[0]).compareToIgnoreCase((String) y[0]));
        for (Object[] q : l) try {
            ApplicationInfo i = (ApplicationInfo) q[1];
            if (i.packageName.equals(a.getPackageName())) continue;
            r.put(new JSONObject().put("n", q[0]).put("p", i.packageName).put("g", !i.enabled ? "x" : libere(i) ? "u" : "s").put("v", pm.getPackageInfo(i.packageName, 0).versionName).put("b", new File(i.sourceDir).length()));
        } catch (Exception ignore) {}
        return r;
    }
    private ApplicationInfo trova(String p) { try { return a.getPackageManager().getApplicationInfo(p, 0); } catch (Exception e) { return null; } }

    JSONObject dettagli(String p) {
        JSONObject o = new JSONObject();
        ApplicationInfo i = trova(p);
        if (i == null) return o;
        PackageManager pm = a.getPackageManager();
        try {
            android.content.pm.PackageInfo q = pm.getPackageInfo(p, PackageManager.GET_PERMISSIONS);
            JSONArray per = new JSONArray();
            if (q.requestedPermissions != null) for (int k = 0; k < q.requestedPermissions.length; k++) try {
                android.content.pm.PermissionInfo x = pm.getPermissionInfo(q.requestedPermissions[k], 0);
                if ((x.protectionLevel & 15) == android.content.pm.PermissionInfo.PROTECTION_DANGEROUS) per.put(new JSONObject().put("c", x.name).put("n", String.valueOf(x.loadLabel(pm))).put("si", (q.requestedPermissionsFlags[k] & android.content.pm.PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0));
            } catch (Exception ignore) {}
            o.put("n", String.valueOf(i.loadLabel(pm))).put("p", p).put("v", q.versionName).put("b", new File(i.sourceDir).length()).put("data", q.firstInstallTime).put("agg", q.lastUpdateTime)
                .put("acceso", i.enabled).put("utente", libere(i)).put("vitale", vitale(i)).put("apri", pm.getLaunchIntentForPackage(p) != null).put("ferma", (i.flags & ApplicationInfo.FLAG_STOPPED) != 0).put("permessi", per).put("adb", a.adb.autorizzato());
        } catch (Exception e) { Registro.errore("App", "Dettagli", e); }
        return o;
    }

    /** Pagine e conferme di Android: la disinstallazione la conferma sempre lui. */
    boolean azione(String p, String f) {
        ApplicationInfo i = trova(p);
        if (i == null) return false;
        if (f.equals("togli")) return libere(i) && a.apriPagina(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + p)));
        if (f.equals("info")) return a.apriPagina(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + p)));
        return false;
    }

    /** Arresto, disattivazione reversibile e permessi. Le parti vitali della radio sono escluse. */
    void comandoApp(String p, String f, String x) {
        ApplicationInfo i = trova(p);
        if (i == null || !p.matches("[A-Za-z0-9_.]{3,150}")) return;
        String c;
        boolean v = vitale(i);
        if (f.equals("attiva")) c = "pm enable --user 0 " + p;
        else if (v) { a.avviso("Serve alla radio: non si tocca"); return; }
        else if (f.equals("ferma")) c = "am force-stop " + p;
        else if (f.equals("disattiva")) c = "pm disable-user --user 0 " + p;
        else if (f.equals("permesso") && x.matches("[+-][A-Za-z0-9_.]{5,120}")) c = "pm " + (x.charAt(0) == '+' ? "grant " : "revoke ") + p + " " + x.substring(1);
        else return;
        Registro.info("App", f + " " + p);
        String e = a.conAdb(c, r -> {
            String t = r.trim();
            a.avviso(t.contains("Exception") || t.contains("Error") ? "Android ha rifiutato" : "");
            a.evento("app", new JSONObject());
        });
        if (!e.isEmpty()) a.avviso(e);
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
}

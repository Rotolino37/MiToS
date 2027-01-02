package it.mitos.auto;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** Guscio: una WebView a schermo intero, i dati nativi e nient'altro. Con un'altra app davanti si ferma tutto. */
public class MainActivity extends Activity implements Mappe.Eco {
    static final String OSPITE = "mitos.invalid", PAGINA = "https://" + OSPITE + "/index.html";
    private final Handler h = new Handler(Looper.getMainLooper());
    private static MainActivity viva;
    private WebView web;
    private volatile boolean davanti;
    private boolean caricata, casa, ripresa, doppia;
    Contenuti contenuti;
    Mappe mappe;
    Auto auto;
    Gps gps;
    Aggiorna aggiorna;
    Debug debug;
    Naviga naviga;
    Radio radio;
    Suono suono;
    Adb adb;
    Comandi comandi;
    Sistema sistema;
    Viaggio viaggio;
    Archivio archivio;
    Lettore lettore;
    Ricollega ricollega;
    Vivavoce vivavoce;
    Volume volume;
    private Bip bip;
    void bip(int n, int hz, int vol) { h.post(() -> { if (bip != null && davanti) bip.suona(n, hz, vol, sorgente); }); }
    Chiamata chiamata;
    private boolean chiamateNostre, inChiamata;
    boolean inChiamata() { return inChiamata; }
    void voce(boolean si, boolean abbassa) { h.post(() -> suono.voce(si, abbassa)); }
    void nota(String m) { h.post(() -> suono.nota(m)); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        // Una sola copia: Android tiene separate quella da launcher e quella aperta dall'icona
        MainActivity altra = viva;
        if (altra != null && !altra.isFinishing()) {
            if (predefinito() && !getIntent().hasCategory(Intent.CATEGORY_HOME)) {
                doppia = true;
                Porta.apri(this, false);
                finish();
                return;
            }
            altra.finishAndRemoveTask();
        }
        viva = this;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        contenuti = new Contenuti(this);
        mappe = new Mappe(this, this);
        aggiorna = new Aggiorna(this, contenuti, this);
        gps = new Gps(this, this);
        adb = new Adb(this, si -> auto != null && auto.adbRete(si), () -> evento("adb", adb.stato()));
        comandi = new Comandi(this);
        sistema = new Sistema(this);
        viaggio = new Viaggio(this);
        archivio = new Archivio(this);
        lettore = new Lettore(this, this, () -> { suono.chiesta(10); auto.comando(0, 0, new int[] {10}, null); });
        debug = new Debug(this::stato, comandi);
        suono = new Suono(this, new Suono.Mano() {
            public boolean comando(int m, int c, int[] v) { return auto.comando(m, c, v, null); }
            public void radio() { MainActivity.this.radio.prepara(); }
        });
        ricollega = new Ricollega(this, m -> auto.comando(2, 24, null, new String[] {m}));
        vivavoce = new Vivavoce(this, h, new Vivavoce.Eco() {
            public void audio(int n) { try { evento("audioChiamata", new JSONObject().put("n", n)); } catch (Exception ignore) {} }
            public void siri(String t) { try { evento("siri", new JSONObject().put("t", t)); } catch (Exception ignore) {} }
        });
        bip = new Bip(this, h);
        volume = new Volume(this, h, n -> auto.comando(4, 0, new int[] {n}, null));
        chiamata = new Chiamata(this, h, new Chiamata.Mano() {
            public boolean comando(int c) { return auto.comando(2, c, null, null); }
            public void apri() { Porta.apri(MainActivity.this, false); }
            public void fallita() { barraVecchia(true); }
        });
        auto = new Auto(this, new Auto.Eco() {
            public void segnale(String m, int c, int[] v, String[] s) {
                if (v != null && v.length > 0) {
                    if ("bt".equals(m) && c == 9) { telefono(v[0]); suono.telefono(v[0]); ricollega.stato(v[0]); }
                    else if ("bt".equals(m) && c == 13) suono.riproduzione(v[0]);
                    else if ("bt".equals(m) && c == 31) ricollega.acceso(v[0] == 1);
                    else if ("main".equals(m) && c == 0) { if (v[0] != sorgente) { sorgente = v[0]; volume.zitto(2000); } suono.sorgente(v[0]); }
                    else if ("main".equals(m) && c == 50) { suono.quadro(v[0]); if (v[0] != 0 && spento >= 0) volume.zitto(20000); quadro(v[0] != 0); ricollega.quadro(v[0] != 0); }
                    else if ("main".equals(m) && c == 159) chiamataCarplay(v[0] == 1);
                    else if ("canbus".equals(m) && c >= 99) viaggio.segnale(c, v[0]);
                    else if ("sound".equals(m)) volume.segnale(c, v[0]);
                }
                if ("bt".equals(m) && c == 8 && s != null && s.length > 0) chiamata.chi(s.length > 1 ? s[0] : "", s[s.length > 1 ? 1 : 0]);
                if ("bt".equals(m) && c == 6 && s != null && s.length > 0 && s[0] != null) ricollega.indirizzo(s[0]);
                if ("main".equals(m) && c == 138) cima(s != null && s.length > 0 && s[0] != null ? s[0] : "");
                try { evento("auto", new JSONObject().put("m", m).put("c", c).put("v", new JSONArray(v == null ? new int[0] : v)).put("s", s == null ? null : new JSONArray(s))); } catch (Exception ignore) {}
            }
            public void rubrica(int n, boolean salvata) { try { evento("rubrica", new JSONObject().put("n", n).put("salvata", salvata)); } catch (Exception ignore) {} }
            public void tasto(String da, int n) { MainActivity.this.tasto(da, n); }
            public void collegato(boolean si) { if (si) { adb.residuo(); auto.viaggio(viaggio.attivo()); } try { evento("collegato", new JSONObject().put("si", si)); } catch (Exception ignore) {} }
        });
        auto.viaggio(viaggio.attivo());
        naviga = new Naviga(this, this::grezzo);
        naviga.aggiorna();
        radio = new Radio(this);
        telo = new Telo(this, h, "CarPlay");
        android.content.IntentFilter f = new android.content.IntentFilter(Intent.ACTION_MEDIA_MOUNTED);
        f.addDataScheme("file");
        registerReceiver(memorie, f);
        creaWeb();
        if (manca()) requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
        else { mappe.primaCopia(); mappe.chiavetta(); }
    }

    private boolean manca() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
            || checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED;
    }

    @Override public void onRequestPermissionsResult(int r, String[] p, int[] e) {
        Registro.info("Sistema", "Permessi: posizione " + ok(Manifest.permission.ACCESS_FINE_LOCATION) + ", memoria " + ok(Manifest.permission.WRITE_EXTERNAL_STORAGE));
        mappe.primaCopia();
        naviga.aggiorna();
        mappe.chiavetta();
        if (davanti) gps.avvia();
    }
    private String ok(String p) { return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED ? "sì" : "no"; }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void creaWeb() {
        contenuti.primaDelCarico();
        caricata = false;
        WebView.setWebContentsDebuggingEnabled((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0);
        web = new WebView(this);
        web.setBackgroundColor(ripresa ? Color.BLACK : Color.TRANSPARENT); // al primo avvio si vede la foto di avvio finché la pagina non è pronta
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        web.setLongClickable(false);
        web.setOnLongClickListener(v -> true);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setTextZoom(100); // la radio ha i caratteri di sistema a 1,25
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true); // scelta di un file .pmtiles
        s.setGeolocationEnabled(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportZoom(false);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        web.addJavascriptInterface(new Ponte(this), "MiToSNativo");
        web.setWebViewClient(new Cliente());
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onConsoleMessage(ConsoleMessage m) {
                if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) Registro.riga("E", "Pagina", m.message() + " (" + m.lineNumber() + ")");
                return true;
            }
        });
        setContentView(web);
        intero();
        web.loadUrl(ripresa ? PAGINA + "?ripresa" : PAGINA);
        ripresa = true;
        if (contenuti.inProva()) h.postDelayed(scaduta, 30000);
    }

    /** Contenuti nuovi che non arrivano a dichiararsi pronti: si torna indietro senza aspettare il riavvio. */
    private final Runnable scaduta = () -> {
        if (!contenuti.inProva()) return;
        if (!davanti) { h.postDelayed(this.scaduta2(), 40000); return; }
        Registro.avviso("Aggiornamenti", "La versione nuova non risponde");
        if (contenuti.indietro()) ricarica();
    };
    private Runnable scaduta2() { return scaduta; }

    void ricarica() {
        h.post(() -> {
            h.removeCallbacks(scaduta);
            WebView v = web;
            creaWeb();
            if (v != null) { v.stopLoading(); v.destroy(); }
            if (davanti) web.onResume();
        });
    }

    private void intero() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }
    @Override public void onWindowFocusChanged(boolean f) { super.onWindowFocusChanged(f); if (f) intero(); }

    @Override protected void onResume() {
        super.onResume();
        if (doppia) return;
        davanti = true;
        volume.togli();
        chiamata.togli();
        ricollega.davanti();
        if (web == null) creaWeb();
        web.onResume();
        web.resumeTimers();
        radio.tornato();
        if (telo.steso()) { h.removeCallbacks(scopri); h.postDelayed(scopri, 400); } // il tempo di ridisegnare la pagina
        auto.avvia();
        gps.avvia();
        suono.davanti(true);
        adb.controlla();
        launcherPerso();
        barraVecchia(!nostre());
        evento("davanti", new JSONObject());
        accensione();
        aCasa();
    }

    /** Se la pagina sta ancora caricando, si aspetta che sia pronta. */
    private void aCasa() { if (casa && caricata) { casa = false; evento("casa", new JSONObject()); } }

    /** Tasto Home, di Android o della radio. */
    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        casa = i.hasCategory(Intent.CATEGORY_HOME) && !i.getBooleanExtra("resta", false) || i.getBooleanExtra("casa", false);
    }

    private ComponentName launcher() {
        android.content.pm.ResolveInfo r = getPackageManager().resolveActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY);
        return r == null ? null : new ComponentName(r.activityInfo.packageName, r.activityInfo.name);
    }
    boolean predefinito() { ComponentName c = launcher(); return c != null && getPackageName().equals(c.getPackageName()); }

    /** Un aggiornamento può togliere a MiToS il posto di launcher. Con l'ADB interno approvato se lo riprende, altrimenti lo dice. */
    private boolean perso, ripreso;
    private void launcherPerso() {
        SharedPreferences p = getSharedPreferences("launcher", 0);
        if (predefinito()) { perso = false; p.edit().putInt("app", Versioni.NATIVO).apply(); return; }
        int era = p.getInt("app", 0);
        if (era == 0) try { // prima volta con questo controllo: conta l'aggiornamento appena fatto
            android.content.pm.PackageInfo q = getPackageManager().getPackageInfo(getPackageName(), 0);
            if (q.lastUpdateTime - q.firstInstallTime > 60000 && Math.abs(System.currentTimeMillis() - q.lastUpdateTime) < 1800000) era = -1;
        } catch (Exception ignore) {}
        perso = era != 0 && era != Versioni.NATIVO;
        if (!perso || ripreso) return;
        ripreso = true;
        Registro.avviso("Sistema", "MiToS non è più il launcher dopo l'aggiornamento");
        h.postDelayed(() -> { if (adb.autorizzato()) rimettiLauncher(e -> { if (perso) diLauncher(); }); else diLauncher(); }, 8000);
    }
    /** Una volta per aggiornamento: se la scelta non interessa, resta la voce nelle impostazioni. */
    private void diLauncher() {
        if (!davanti) { ripreso = false; return; }
        if (perso) getSharedPreferences("launcher", 0).edit().putInt("app", Versioni.NATIVO).apply();
        try { evento("launcher", new JSONObject().put("perso", perso)); } catch (Exception ignore) {} }
    void rimettiLauncher(Adb.Esito e) {
        boolean nostro = !adb.acceso();
        if (nostro) adb.accendi();
        h.postDelayed(new Runnable() {
            int n;
            @Override public void run() {
                if (!adb.acceso()) {
                    if (++n < 60 && !"errore".equals(adb.stato().optString("fase"))) h.postDelayed(this, 500); else e.fatto("ADB interno non disponibile");
                    return;
                }
                adb.comando("cmd package set-home-activity " + getPackageName() + "/.MainActivity", 15000, r -> {
                    if (nostro) adb.spegni("launcher rimesso");
                    Registro.info("Sistema", "Launcher: " + r.trim());
                    launcherPerso();
                    if (predefinito()) { perso = false; diLauncher(); }
                    e.fatto(r);
                });
            }
        }, 500);
    }
    boolean impostazione(String azione) { return apriPagina(new Intent(azione)); }
    boolean apriPagina(Intent q) {
        final Intent i = q.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (getPackageManager().resolveActivity(i, 0) == null) return false;
        h.post(() -> { try { startActivity(i); } catch (Exception e) { Registro.errore("App", String.valueOf(i.getAction()), e); } });
        return true;
    }
    private int sorgente = -1;
    /** Car Link davanti. Appena aperto non risulta ancora: vale anche la richiesta fatta da qui. */
    boolean carplayAperto() { return !davanti && (CARPLAY.equals(cima) || android.os.SystemClock.elapsedRealtime() - apertoCp < 20000); }
    private long apertoCp = -99999;
    /** Livello del microfono: prima la strada di com.syu.ms, poi l'ADB interno. Si dice sempre il valore riletto. */
    void microfono(int n) {
        if (n < 1 || n > 3) return;
        auto.microfono(n);
        h.postDelayed(() -> {
            if (Auto.microfono() == n) { microfonoDetto(n); return; }
            String no = conAdb("setprop " + Auto.MICROFONO + " " + n, r -> microfonoDetto(n));
            if (!no.isEmpty()) microfonoDetto(n);
        }, 700);
    }
    private void microfonoDetto(int chiesto) {
        int n = Auto.microfono();
        Registro.info("Telefono", "Microfono, livello chiesto " + chiesto + ", letto " + n);
        try { evento("microfono", new JSONObject().put("n", n).put("ok", n == chiesto)); } catch (Exception ignore) {}
    }
    // ---------- assistente e tasti al volante ----------

    /** Vuoto se la richiesta è partita. Con CarPlay attivo ci pensa Car Link, da solo. */
    String siri() {
        if (Auto.carplay() != 0) return "Con CarPlay usa il tasto al volante";
        if (inChiamata || cpChiamata) return "Prima chiudi la chiamata";
        return vivavoce.siri();
    }
    void siriVolante(boolean si) { getSharedPreferences("siri", 0).edit().putBoolean("volante", si).apply(); }
    private boolean prova;
    private long tastoPrima = -99999;
    void provaTasti(boolean si) { prova = si; auto.tasti(si); }
    private void tasto(String da, int n) {
        boolean nostro = "main.133".equals(da) && n == Auto.ASSISTENTE;
        if (nostro || prova) Registro.info("Tasti", da + " = " + n + (Auto.carplay() != 0 ? ", CarPlay" : ""));
        if (prova) try { evento("tasto", new JSONObject().put("da", da).put("n", n)); } catch (Exception ignore) {}
        if (!nostro || prova || Auto.carplay() != 0 || CARPLAY.equals(cima) && !davanti || !getSharedPreferences("siri", 0).getBoolean("volante", true)) return;
        long t = android.os.SystemClock.elapsedRealtime();
        if (t - tastoPrima < 700) return; // rimbalzo
        tastoPrima = t;
        String no = siri();
        if (!no.isEmpty() && davanti) avviso(no);
    }
    @Override public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        if (prova && e.getAction() == android.view.KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) tasto("Android " + android.view.KeyEvent.keyCodeToString(e.getKeyCode()).replace("KEYCODE_", ""), e.getKeyCode());
        return super.dispatchKeyEvent(e);
    }

    /** Un comando libero in arrivo: l'ADB acceso solo per un'altra voce non si deve spegnere adesso. */
    void tieniAdb() { h.removeCallbacks(chiudiAdb); }
    void radioPronta() { evento("radioPronta", new JSONObject()); }

    /** Il launcher della radio resta installato e si apre da qui. */
    boolean launcherRadio() {
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        ComponentName scelto = null;
        for (android.content.pm.ResolveInfo r : getPackageManager().queryIntentActivities(home, 0)) {
            String p = r.activityInfo.packageName;
            if (p.equals(getPackageName()) || p.equals("com.android.settings")) continue;
            if (scelto == null || p.equals("com.android.launcher21")) scelto = new ComponentName(p, r.activityInfo.name);
        }
        if (scelto == null) return false;
        final Intent i = home.setComponent(scelto).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        h.post(() -> { try { startActivity(i); } catch (Exception e) { Registro.errore("App", "Launcher della radio", e); } });
        return true;
    }

    /** Chiavetta con le mappe: la copia parte da sola. */
    private final android.content.BroadcastReceiver memorie = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context c, Intent i) { h.postDelayed(() -> mappe.chiavetta(), 2000); }
    };

    /** Le chiamate le mostra MiToS, nella pagina o nel riquadro sopra le altre app: a com.syu.ms si chiede di non aprire la sua schermata. */
    void chiamate(boolean si) { h.post(() -> { chiamateNostre = si; chiamata.nostra(si); barraVecchia(!nostre()); }); }
    private boolean nostre() { return chiamateNostre && (davanti || chiamata.puo()); }
    void coloriSopra(int ac, int s2, int tx) { volume.colori(ac, s2, tx); chiamata.colori(ac, s2, tx); }
    /** Solo a com.syu.ms: lo stesso messaggio, letto da com.syu.ss, sposta l'audio al telefono e ferma radio e musica. */
    private void barraVecchia(boolean si) {
        sendBroadcast(new Intent("com.android.ecar.send").setPackage("com.syu.ms").putExtra("ecarSendKey", si ? "HideCallUI" : "BluetoothMakeCall"));
    }

    // ---------- quadro ----------

    private long acceso = -1, spento = -1;
    private boolean suonava;
    /**
     * La radio a quadro spento dorme e al risveglio mostra l'ultima immagine: allo spegnimento la pagina mette già l'intro,
     * e all'accensione la fa partire. Le pause brevissime dell'avviamento non contano.
     */
    private void quadro(boolean si) {
        long t = android.os.SystemClock.elapsedRealtime();
        if (!si) {
            if (spento < 0) spento = t;
            suonava = lettore.stato().optBoolean("suona");
            lettore.pausa();
            evento("spento", new JSONObject());
            return;
        }
        if (spento < 0) return;
        boolean vera = t - spento > 5000;
        spento = -1;
        if (suonava) h.postDelayed(() -> lettore.tasto("play", 0), vera ? 6000 : 500);
        suonava = false;
        if (!vera) { evento("riacceso", new JSONObject()); return; }
        acceso = t;
        auto.risincronizza();
        accensione();
    }
    /** Una volta per accensione, e solo se MiToS è davanti da subito: tornando più tardi da un'altra app l'intro darebbe fastidio. */
    private void accensione() {
        if (acceso < 0 || !davanti || !caricata) return;
        long da = android.os.SystemClock.elapsedRealtime() - acceso;
        acceso = -1;
        if (da < 10000) try { evento("accensione", new JSONObject().put("da", da)); } catch (Exception ignore) {}
        else evento("riacceso", new JSONObject());
    }

    // ---------- comandi che Android accetta solo da ADB ----------

    void avviso(String t) { if (t != null && !t.isEmpty()) try { evento("avviso", new JSONObject().put("t", t)); } catch (Exception ignore) {} }
    /** Accende l'ADB interno solo per questo comando. Vuoto se è partito, altrimenti il motivo. */
    String conAdb(String c, Adb.Esito e) {
        if (!adb.autorizzato()) return Sistema.SERVE;
        h.post(() -> {
            boolean nostro = !adb.acceso();
            if (nostro) adb.accendi();
            h.postDelayed(new Runnable() {
                int n;
                @Override public void run() {
                    if (!adb.acceso()) {
                        if (++n < 60 && !"errore".equals(adb.stato().optString("fase"))) h.postDelayed(this, 500); else avviso("ADB interno non disponibile");
                        return;
                    }
                    adb.comando(c, 15000, r -> { e.fatto(r); if (nostro) { h.removeCallbacks(chiudiAdb); h.postDelayed(chiudiAdb, 20000); } }); // aperto ancora un poco: spesso ne segue un altro
                }
            }, nostro ? 500 : 0);
        });
        return "";
    }
    private final Runnable chiudiAdb = () -> adb.spegni("comando eseguito");

    // ---------- chiamate di CarPlay ----------

    static final String CARPLAY = "com.syu.carlink";
    private Telo telo;
    private long copertoDa;
    private String cima = "", primaDi = "";
    private boolean cpChiamata;
    private long difendi;
    private int ritorni;
    private boolean fuoriDaCarplay() { return !getSharedPreferences("carplay", 0).getBoolean("chiamate", false); }
    void carplayChiamate(boolean apre) { getSharedPreferences("carplay", 0).edit().putBoolean("chiamate", apre).apply(); }

    /** Car Link si porta davanti a ogni chiamata. Se chi guida non era in CarPlay, si torna subito dov'era. */
    private void chiamataCarplay(boolean si) {
        if (si == cpChiamata) return;
        cpChiamata = si;
        suono.chiamataCarplay(si);
        boolean fuori = davanti || !CARPLAY.equals(cima);
        Registro.info("CarPlay", si ? "Chiamata" + (fuori ? ", CarPlay non era aperto" : "") : "Chiamata terminata");
        if (si && fuori && fuoriDaCarplay()) {
            difendi = android.os.SystemClock.elapsedRealtime() + 8000;
            ritorni = 0;
            primaDi = davanti ? "" : cima;
            copri();
            for (long ms : new long[] {900, 2000, 3500}) h.postDelayed(this::respingi, ms);
        } else if (!si) {
            difendi = 0;
            scopri.run();
            String p = primaDi;
            primaDi = "";
            if (!p.isEmpty() && !p.equals(getPackageName()) && davanti) h.postDelayed(() -> { if (davanti && !cpChiamata) apri(p); }, 1200); // si torna all'app di prima
        }
    }
    private boolean difeso() { return cpChiamata && android.os.SystemClock.elapsedRealtime() < difendi; }
    /**
     * Car Link avvisa della chiamata e subito dopo apre la sua schermata: nessuna opzione lo evita. Il telo la nasconde
     * finché MiToS non è tornato davanti. Se Car Link non si apre, si toglie da solo.
     */
    private void copri() {
        if (telo.steso()) return;
        if (!Telo.permesso(this)) { Registro.info("CarPlay", "Senza il permesso di coprire lo schermo CarPlay si vede per un attimo"); return; }
        long da = android.os.SystemClock.elapsedRealtime();
        telo.stendi(davanti, "Chiamata su iPhone", 150, () -> {
            if (!telo.steso()) return;
            copertoDa = android.os.SystemClock.elapsedRealtime();
            Registro.info("CarPlay", "Schermo coperto in " + (copertoDa - da) + " ms");
        });
        h.removeCallbacks(scopri);
        h.postDelayed(scopri, davanti ? 1200 : 4000);
    }
    private final Runnable scopri = () -> {
        boolean era = telo.steso();
        telo.togli();
        if (era) Registro.info("CarPlay", "Schermo scoperto dopo " + (android.os.SystemClock.elapsedRealtime() - copertoDa) + " ms");
    };
    private void cima(String p) {
        cima = p;
        radio.cima(p);
        if (!davanti && !p.isEmpty() && !p.equals(CARPLAY) && !p.equals(getPackageName())) scopri.run(); // un'altra app aperta apposta non va coperta
        if (CARPLAY.equals(p)) h.postDelayed(this::respingi, 120);
    }
    private void respingi() {
        if (davanti || !cpChiamata || ritorni >= 4 || !CARPLAY.equals(cima) || android.os.SystemClock.elapsedRealtime() > difendi) return;
        ritorni++;
        Registro.info("CarPlay", "Aperto dalla chiamata: torno a MiToS");
        Porta.apri(this, false);
    }
    /** com.syu.ms dimentica la richiesta alla fine di ogni chiamata: si ripete. */
    private void telefono(int stato) {
        boolean ora = stato >= 3 && stato != 6;
        chiamata.stato(stato);
        if (inChiamata && !ora && chiamateNostre) for (long ms : new long[]{400, 1500, 4000}) h.postDelayed(() -> { if (nostre()) barraVecchia(false); }, ms);
        inChiamata = ora;
        if (ora) radio.togli(); // il telo non deve coprire la chiamata
    }

    /** CarPlay o un'altra app davanti: pagina, GPS, segnali e rete fermi. */
    @Override protected void onPause() {
        if (doppia) { super.onPause(); return; }
        evento("dietro", new JSONObject());
        davanti = false;
        gps.ferma();
        sistema.reti(false);
        prova = false;
        auto.dietro(); // restano solo sorgente audio e stato del telefono
        suono.davanti(false);
        barraVecchia(!nostre());
        chiamata.aggiorna();
        if (web != null) { web.onPause(); web.pauseTimers(); }
        Registro.scarica();
        super.onPause();
        radio.coperto();
        if (difeso()) { copri(); h.removeCallbacks(scopri); h.postDelayed(scopri, 4000); }
        if (cpChiamata) h.postDelayed(this::respingi, 350);
    }

    @Override protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        if (viva == this) viva = null;
        if (debug == null) { super.onDestroy(); return; } // copia mai nata
        debug.ferma("chiusura");
        try { unregisterReceiver(memorie); } catch (Exception ignore) {}
        radio.chiudi();
        telo.togli();
        volume.togli();
        chiamata.togli();
        barraVecchia(true);
        ricollega.ferma();
        vivavoce.chiudi();
        suono.ferma();
        bip.fine();
        lettore.chiudi();
        adb.chiusura();
        auto.ferma();
        if (web != null) { web.resumeTimers(); web.destroy(); web = null; }
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (web == null) return;
        web.evaluateJavascript("(function(){try{if(S.view==='home')return 'esci';hwBack();return ''}catch(e){return 'esci'}})()", r -> { if ((r == null || r.contains("esci")) && !predefinito()) moveTaskToBack(true); });
    }

    @Override public void onTrimMemory(int l) {
        super.onTrimMemory(l);
        if (l >= TRIM_MEMORY_RUNNING_LOW && web != null) {
            if (l != TRIM_MEMORY_UI_HIDDEN) Registro.avviso("Prestazioni", "Memoria scarsa, livello " + l);
            web.evaluateJavascript("window.nat&&nat('memoria',{})", null);
        }
    }

    @Override public void evento(String nome, JSONObject d) {
        if ("mappe".equals(nome) && naviga != null) naviga.aggiorna();
        grezzo(nome, d.toString());
    }
    private void grezzo(String nome, String json) {
        final String js = "window.nat&&nat(" + JSONObject.quote(nome) + "," + json.replace("\u2028", " ").replace("\u2029", " ") + ")";
        h.post(() -> { if (web != null && davanti && caricata) web.evaluateJavascript(js, null); });
    }
    @Override public boolean davanti() { return davanti; }

    boolean apri(String p) {
        Intent i = getPackageManager().getLaunchIntentForPackage(p);
        if (i == null) { Registro.avviso("App", "Non installata: " + p); return false; }
        h.post(() -> { try { difendi = 0; scopri.run(); if (p.equals(CARPLAY)) { apertoCp = android.os.SystemClock.elapsedRealtime(); suono.apreCarplay(); } startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception e) { Registro.errore("App", "Apertura di " + p, e); } });
        return true;
    }

    JSONObject stato() { return stato(true); }
    /** La memoria usata da MiToS richiede decimi di secondo: solo per la pagina di controllo. */
    JSONObject stato(boolean tutto) {
        JSONObject o = new JSONObject();
        try {
            ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
            ((ActivityManager) getSystemService(ACTIVITY_SERVICE)).getMemoryInfo(m);
            android.os.Debug.MemoryInfo mia = new android.os.Debug.MemoryInfo();
            if (tutto) android.os.Debug.getMemoryInfo(mia);
            String motore = "?";
            if (Build.VERSION.SDK_INT >= 26) { android.content.pm.PackageInfo w = WebView.getCurrentWebViewPackage(); if (w != null) motore = w.packageName + " " + w.versionName; }
            o.put("sistema", new JSONObject()
                .put("Versione", contenuti.nome()).put("Contenuti", contenuti.numeroAttuale()).put("App", Versioni.NATIVO_NOME)
                .put("Android", Build.VERSION.RELEASE).put("Motore web", motore)
                .put("RAM libera, MB", m.availMem / 1048576).put("RAM dichiarata, MB", m.totalMem / 1048576).put("Memoria scarsa", m.lowMemory ? "sì" : "no")
                .put("RAM di MiToS, MB", tutto ? mia.getTotalPss() / 1024 : JSONObject.NULL)
                .put("Spazio libero, MB", getFilesDir().getUsableSpace() / 1048576)
                .put("Accesa da, minuti", android.os.SystemClock.elapsedRealtime() / 60000)
                .put("GPS", gps.stato()).put("Audio", suono.stato()).put("Launcher", predefinito() ? "MiToS" : "altro").put("MiToS davanti", davanti ? "sì" : "no"));
            if (!tutto) o.getJSONObject("sistema").remove("RAM di MiToS, MB");
            o.put("accesa", android.os.SystemClock.elapsedRealtime() / 60000).put("nativo", Versioni.NATIVO).put("contenuti", contenuti.numeroAttuale()).put("nome", contenuti.nome())
                .put("precedente", contenuti.haPrecedente() ? contenuti.numeroPrecedente() : 0).put("installare", aggiorna.puoInstallare()).put("launcher", predefinito()).put("launcherPerso", perso);
            o.put("auto", auto.tutto());
            JSONArray l = mappe.locali();
            o.put("mappe", l);
        } catch (Exception e) { Registro.errore("Sistema", "Stato", e); }
        return o;
    }

    private final class Cliente extends WebViewClient {
        private final Map<String, String> testate = new HashMap<>();
        { testate.put("Cache-Control", "no-store"); }

        private WebResourceResponse risposta(int cod, String frase, String tipo, java.io.InputStream in) {
            boolean testo = tipo.startsWith("text/") || tipo.endsWith("json") || tipo.endsWith("javascript");
            return new WebResourceResponse(tipo, testo ? "utf-8" : null, cod, frase, testate, in);
        }

        @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
            Uri u = r.getUrl();
            if (!OSPITE.equals(u.getHost())) {
                if ("https".equals(u.getScheme()) || "http".equals(u.getScheme())) return risposta(403, "Forbidden", "text/plain", new ByteArrayInputStream(new byte[0]));
                return null; // data: e blob:
            }
            String p = u.getPath() == null ? "" : u.getPath().replaceFirst("^/+", "");
            try {
                if (p.startsWith("mappe/")) {
                    byte[] b = mappe.leggi(p.substring(6), Long.parseLong(u.getQueryParameter("da")), Integer.parseInt(u.getQueryParameter("n")));
                    return risposta(200, "OK", "application/octet-stream", new ByteArrayInputStream(b));
                }
                if (p.startsWith("file/")) return archivio.servi(p.substring(5), r.getRequestHeaders());
                if (p.startsWith("icone/")) return risposta(200, "OK", "image/png", new ByteArrayInputStream(Icone.png(MainActivity.this, p.substring(6))));
                if (p.isEmpty()) p = "index.html";
                if (p.contains("..")) throw new FileNotFoundException(p);
                return risposta(200, "OK", tipo(p), contenuti.apri(p));
            } catch (Exception e) {
                if (!p.equals("favicon.ico") && !p.startsWith("file/")) Registro.avviso("Sistema", "Non trovato: " + p);
                return risposta(404, "Not Found", "text/plain", new ByteArrayInputStream(new byte[0]));
            }
        }

        private String tipo(String p) {
            String e = p.substring(p.lastIndexOf('.') + 1);
            switch (e) {
                case "html": return "text/html";
                case "js": return "text/javascript";
                case "css": return "text/css";
                case "json": return "application/json";
                case "webp": return "image/webp";
                case "png": return "image/png";
                case "svg": return "image/svg+xml";
                case "woff2": return "font/woff2";
                default: return "application/octet-stream";
            }
        }

        @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
            Uri u = r.getUrl();
            if (OSPITE.equals(u.getHost()) && "https".equals(u.getScheme())) return false;
            if (r.isForMainFrame() && ("https".equals(u.getScheme()) || "http".equals(u.getScheme()))) {
                Intent i = new Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                String f = "net.slions.fulguris.full.fdroid";
                if (getPackageManager().getLaunchIntentForPackage(f) != null) i.setPackage(f);
                try { startActivity(i); } catch (Exception e) { Registro.avviso("App", "Nessun browser per il collegamento"); }
            }
            return true;
        }

        @Override public void onPageFinished(WebView v, String url) {
            if (v != web) return;
            caricata = true;
            h.postDelayed(() -> { getWindow().setBackgroundDrawableResource(android.R.color.black); if (web != null) web.setBackgroundColor(Color.BLACK); }, 1500);
            Registro.info("Sistema", "Pagina caricata, contenuti " + contenuti.numeroAttuale());
            if (davanti) { evento("davanti", new JSONObject()); auto.ridiTelefono(); accensione(); aCasa(); }
        }

        /** Con 1 GB di RAM Android può chiudere il motore web: si riparte invece di cadere. */
        @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
            Registro.riga("E", "Sistema", d.didCrash() ? "Motore web caduto" : "Motore web chiuso per mancanza di memoria");
            // con CarPlay davanti non si ricarica nulla: la pagina rinasce al ritorno
            if (v == web && !davanti) { web = null; caricata = false; h.removeCallbacks(scaduta); setContentView(new View(MainActivity.this)); v.destroy(); }
            else if (v == web) ricarica(); else v.destroy();
            return true;
        }
    }
}

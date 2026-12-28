package it.mitos.auto;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.view.PixelCopy;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;

/**
 * Il chip radio lo pilota com.syu.radio, e solo finché la sua schermata esiste: senza, i comandi si perdono e non tornano dati.
 * MiToS la apre una volta dietro un telo, torna subito davanti e la lascia viva in sottofondo.
 */
final class Radio {
    private static final String P = "com.syu.radio";
    private final MainActivity a;
    private final Handler h = new Handler(Looper.getMainLooper());
    private boolean legato, viva, apro;
    private View telo;

    /** Il legame tiene vivo il processo e avvisa se cade. */
    private final ServiceConnection filo = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName n, IBinder b) {}
        @Override public void onServiceDisconnected(ComponentName n) { viva = false; Registro.avviso("Radio", "com.syu.radio chiusa"); }
    };

    /** Stereo e ricezione locale: com.syu.radio li dice solo così, e solo quando la sua schermata è stata creata. */
    private final BroadcastReceiver dati = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (apro && !a.davanti()) { h.removeCallbacks(torna); h.postDelayed(torna, 250); }
            try {
                org.json.JSONObject o = new org.json.JSONObject();
                if (i.hasExtra("loc")) o.put("loc", i.getBooleanExtra("loc", false));
                if (i.hasExtra("st")) o.put("st", i.getBooleanExtra("st", false));
                a.evento("radioDati", o);
            } catch (Exception ignore) {}
        }
    };

    Radio(MainActivity m) { a = m; m.registerReceiver(dati, new IntentFilter("com.syu.radio.data")); }

    private void lega() {
        if (legato) return;
        try {
            legato = a.bindService(new Intent("com.syu.radio.keepAlive").setClassName(P, P + ".broadcast.MyService"), filo, Context.BIND_AUTO_CREATE);
            if (!legato) a.unbindService(filo);
        } catch (Exception e) { Registro.avviso("Radio", "Servizio: " + e); }
    }

    /** Vero se la schermata c'è già: i comandi si possono mandare subito. Altrimenti la apre e avvisa quando è pronta. */
    boolean prepara() {
        lega();
        if (viva) return true;
        schermata();
        return false;
    }

    /** La schermata originale si apre dietro un telo e MiToS torna davanti appena quella è comparsa. */
    boolean schermata() {
        if (apro || !a.davanti()) return false; // con un'altra app davanti non si mostra nulla
        lega();
        Intent i = new Intent(Intent.ACTION_MAIN).setClassName(P, P + ".act.ActRadio").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        if (a.getPackageManager().resolveActivity(i, 0) == null) { Registro.avviso("Radio", "com.syu.radio non trovata"); return false; }
        apro = true;
        fotografa(() -> h.postDelayed(() -> { try { a.startActivity(i); } catch (Exception e) { apro = false; togli(); Registro.errore("Radio", "Avvio", e); } }, 60));
        h.postDelayed(tardi, 6500);
        return false;
    }
    private final Runnable tardi = () -> { if (apro) fine(); }, torna = this::fine;

    /** com.syu.ms dice quale app è davanti: quando è la radio, la sua schermata esiste. */
    void cima(String p) {
        if (!apro || !P.equals(p)) return;
        h.removeCallbacks(torna);
        h.postDelayed(torna, 500);
    }
    /** MiToS è passato dietro: se nessuno dice che la schermata è pronta, si aspetta. Tornando prima, Android non la creerebbe affatto. */
    void coperto() { if (apro) { h.removeCallbacks(torna); h.postDelayed(torna, 3000); } }

    private void fine() {
        if (!apro) return;
        apro = false;
        h.removeCallbacks(tardi);
        h.removeCallbacks(torna);
        viva = !a.davanti();
        if (viva) { Registro.info("Radio", "Schermata originale aperta e tenuta in sottofondo"); Porta.apri(a, false); }
        else Registro.avviso("Radio", "La schermata originale non si è aperta");
        h.postDelayed(this::togli, 700);
        h.postDelayed(a::radioPronta, 500);
    }
    /** MiToS è di nuovo davanti: il telo si toglie quando ha ridisegnato. */
    void tornato() { if (!apro) h.postDelayed(this::togli, 250); }
    /** Nessun dato dalla radio: la schermata è stata chiusa da Android, va riaperta. */
    void persa() { viva = false; }

    /** Il telo è la fotografia di quello che c'è sullo schermo: chi guida non vede nulla. Senza il permesso si vede per un attimo la schermata originale. */
    private void fotografa(Runnable poi) {
        if (telo != null || !Settings.canDrawOverlays(a)) { poi.run(); return; }
        View v = a.getWindow().getDecorView();
        final boolean[] fatto = {false};
        final Runnable senza = () -> { if (fatto[0]) return; fatto[0] = true; stendi(null); poi.run(); };
        h.postDelayed(senza, 500);
        try {
            Bitmap b = Bitmap.createBitmap(Math.max(1, v.getWidth()), Math.max(1, v.getHeight()), Bitmap.Config.RGB_565);
            PixelCopy.request(a.getWindow(), b, r -> { if (fatto[0]) return; fatto[0] = true; stendi(r == PixelCopy.SUCCESS ? b : null); poi.run(); }, h);
        } catch (Exception e) { senza.run(); }
    }
    private void stendi(Bitmap b) {
        ImageView t = new ImageView(a);
        t.setScaleType(ImageView.ScaleType.FIT_XY);
        t.setBackgroundColor(0xff0e0e10);
        if (b != null) t.setImageBitmap(b);
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1, -1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.OPAQUE);
        try { a.getSystemService(WindowManager.class).addView(t, p); telo = t; } catch (Exception e) { Registro.avviso("Radio", "Telo: " + e); }
    }
    void togli() {
        if (telo == null) return;
        try { a.getSystemService(WindowManager.class).removeViewImmediate(telo); } catch (Exception ignore) {}
        telo = null;
    }

    void chiudi() {
        h.removeCallbacksAndMessages(null);
        try { a.unregisterReceiver(dati); } catch (Exception ignore) {}
        togli();
        if (legato) try { a.unbindService(filo); } catch (Exception ignore) {}
        legato = false;
    }
}

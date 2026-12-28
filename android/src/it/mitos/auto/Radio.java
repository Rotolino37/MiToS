package it.mitos.auto;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

/**
 * Il chip radio lo pilota com.syu.radio: MiToS gli passa i comandi tramite com.syu.ms, ma il suo motore va acceso.
 * Si accende dal suo servizio, senza schermata; se non basta, la schermata si apre dietro un telo per un attimo.
 */
final class Radio {
    private static final String P = "com.syu.radio";
    private final MainActivity a;
    private final Handler h = new Handler(Looper.getMainLooper());
    private boolean legato, collegato, motore, chiesto;
    private View telo;

    private final ServiceConnection filo = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName n, IBinder b) { collegato = true; if (chiesto) h.postDelayed(() -> avvia(3), 150); }
        @Override public void onServiceDisconnected(ComponentName n) { motore = collegato = false; Registro.avviso("Radio", "com.syu.radio chiusa"); }
    };

    Radio(MainActivity m) { a = m; }

    /** Accende il motore della radio. Vero se era già acceso: i comandi si possono mandare subito. */
    boolean prepara() {
        if (!legato) try {
            legato = a.bindService(new Intent("com.syu.radio.keepAlive").setClassName(P, P + ".broadcast.MyService"), filo, Context.BIND_AUTO_CREATE);
            if (!legato) a.unbindService(filo);
        } catch (Exception e) { Registro.avviso("Radio", "Servizio: " + e); }
        if (motore) return true;
        if (a.getSharedPreferences("suono", 0).getBoolean("schermata", false)) return schermata();
        if (chiesto) return false;
        chiesto = true;
        if (collegato) avvia(3);
        else h.postDelayed(() -> { if (chiesto && !collegato) { chiesto = false; schermata(); } }, 4000);
        return false;
    }

    /** Lo stesso avvio che la radio usa per i comandi vocali: accende il chip senza mostrare nulla. Android lo accetta solo a servizio già collegato. */
    private void avvia(int prove) {
        if (motore || !chiesto) return;
        try {
            motore = a.startService(new Intent("com.syu.radio.msgservice").setClassName(P, P + ".broadcast.MyService").putExtra("data", "mitos")) != null;
        } catch (Exception e) {
            if (prove > 1) { h.postDelayed(() -> avvia(prove - 1), 500); return; }
            Registro.avviso("Radio", "Avvio nascosto: " + e);
        }
        chiesto = false;
        if (!motore) { schermata(); return; }
        Registro.info("Radio", "Motore avviato senza schermata");
        h.postDelayed(a::radioPronta, 1500);
    }

    /** Ripiego: la schermata originale si apre per un attimo dietro un telo, poi torna MiToS sulla pagina in cui era. */
    boolean schermata() {
        if (!a.davanti()) return false; // con un'altra app davanti non si mostra nulla
        Intent i = new Intent(Intent.ACTION_MAIN).setClassName(P, P + ".act.ActRadio").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        if (a.getPackageManager().resolveActivity(i, 0) == null) { Registro.avviso("Radio", "com.syu.radio non trovata"); return false; }
        Registro.info("Radio", "Motore avviato con la schermata originale");
        stendi("Radio");
        h.postDelayed(() -> { try { a.startActivity(i); motore = true; } catch (Exception e) { Registro.errore("Radio", "Avvio", e); } }, 60);
        h.postDelayed(() -> Porta.apri(a, false), 1300);
        h.postDelayed(this::togli, 2000);
        return false;
    }

    /** Copre lo schermo finché MiToS non torna davanti. Senza permesso si vede per un attimo la vecchia schermata. */
    void stendi(String testo) {
        if (telo != null || !Settings.canDrawOverlays(a)) return;
        TextView t = new TextView(a);
        t.setText(testo);
        t.setTextColor(Color.WHITE);
        t.setTextSize(30);
        t.setGravity(Gravity.CENTER);
        t.setBackgroundColor(0xff0e0e10);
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
        togli();
        if (legato) try { a.unbindService(filo); } catch (Exception ignore) {}
        legato = false;
    }
}

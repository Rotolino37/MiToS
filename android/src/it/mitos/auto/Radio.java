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
 * Il chip radio lo pilota com.syu.radio: MiToS gli passa i comandi tramite com.syu.ms, ma la sua schermata deve esistere.
 * Alla prima richiesta si apre dietro un telo per un attimo, poi resta in sottofondo.
 */
final class Radio {
    interface Ritorno { void torna(); }
    private static final String P = "com.syu.radio";
    private final MainActivity a;
    private final Handler h = new Handler(Looper.getMainLooper());
    private boolean legato, schermata;
    private View telo;

    private final ServiceConnection filo = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName n, IBinder b) {}
        @Override public void onServiceDisconnected(ComponentName n) { schermata = false; Registro.avviso("Radio", "com.syu.radio chiusa"); }
    };

    Radio(MainActivity m) { a = m; }

    /** Vero se la schermata della radio c'era già: i comandi si possono mandare subito. */
    boolean prepara() {
        if (!legato) try {
            legato = a.bindService(new Intent("com.syu.radio.keepAlive").setClassName(P, P + ".broadcast.MyService"), filo, Context.BIND_AUTO_CREATE);
            if (!legato) a.unbindService(filo);
        } catch (Exception e) { Registro.avviso("Radio", "Servizio: " + e); }
        if (schermata) return true;
        Intent i = new Intent(Intent.ACTION_MAIN).setClassName(P, P + ".act.ActRadio").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        if (a.getPackageManager().resolveActivity(i, 0) == null) { Registro.avviso("Radio", "com.syu.radio non trovata"); return false; }
        stendi("Radio");
        h.postDelayed(() -> { try { a.startActivity(i); schermata = true; } catch (Exception e) { Registro.errore("Radio", "Avvio", e); } }, 60);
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

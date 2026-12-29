package it.mitos.auto;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * Il chip radio lo pilota com.syu.radio, e solo finché la sua schermata esiste: senza, i comandi si perdono e non tornano dati.
 * MiToS la apre una volta dietro un telo, torna subito davanti e la lascia viva in sottofondo.
 */
final class Radio {
    private static final String P = "com.syu.radio";
    private final MainActivity a;
    private final Handler h = new Handler(Looper.getMainLooper());
    private boolean legato, viva, apro;
    private final Telo telo;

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

    Radio(MainActivity m) { a = m; telo = new Telo(m, h, "Radio"); m.registerReceiver(dati, new IntentFilter("com.syu.radio.data")); }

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

    /** Chi guida non vede nulla. Senza il permesso si vede per un attimo la schermata originale. */
    private void fotografa(Runnable poi) { telo.stendi(true, "Radio", 500, poi); }
    void togli() { telo.togli(); }

    void chiudi() {
        h.removeCallbacksAndMessages(null);
        try { a.unregisterReceiver(dati); } catch (Exception ignore) {}
        togli();
        if (legato) try { a.unbindService(filo); } catch (Exception ignore) {}
        legato = false;
    }
}

package it.mitos.auto;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import java.util.List;

/**
 * Vivavoce Bluetooth della radio visto da Android (BluetoothHeadsetClient, profilo 16, fuori dall'SDK).
 * Due soli usi: richiamare Siri sull'iPhone e sapere se l'audio della chiamata è in auto. Le chiamate restano di com.syu.ms.
 * Nel codice pubblico di Android 8.1 startVoiceRecognition è vuoto e risponde sempre no: funziona solo se il produttore lo ha riscritto.
 * Nel registro mai nomi o indirizzi.
 */
final class Vivavoce {
    interface Eco { void audio(int n); void siri(String testo); }
    private static final int PROFILO = 16;
    private static final String BASE = "android.bluetooth.headsetclient.profile.action.", EXTRA_VOCE = "android.bluetooth.headsetclient.extra.VOICE_RECOGNITION";
    private final Context ctx;
    private final Handler h;
    private final Eco eco;
    private volatile BluetoothProfile client;
    private volatile int audio = -1;
    private boolean attiva, attesa, ascolta;
    private final Runnable muta = this::muta;
    private void muta() {
        if (!attesa) return;
        attesa = false;
        Registro.avviso("Siri", "Nessuna conferma dal telefono");
        eco.siri("Siri non ha risposto");
    }

    Vivavoce(Context c, Handler q, Eco e) {
        ctx = c.getApplicationContext();
        h = q;
        eco = e;
        try {
            IntentFilter f = new IntentFilter(BASE + "AG_EVENT");
            f.addAction(BASE + "AUDIO_STATE_CHANGED");
            ctx.registerReceiver(fatti, f);
            ascolta = true;
        } catch (Exception x) { Registro.avviso("Siri", "Ascolto del vivavoce: " + x); }
        lega();
    }

    private void lega() {
        try {
            BluetoothAdapter b = BluetoothAdapter.getDefaultAdapter();
            if (b == null || client != null) return;
            b.getProfileProxy(ctx, new BluetoothProfile.ServiceListener() {
                @Override public void onServiceConnected(int p, BluetoothProfile q) { client = q; }
                @Override public void onServiceDisconnected(int p) { client = null; audio = -1; }
            }, PROFILO);
        } catch (Exception e) { Registro.avviso("Siri", "Vivavoce di Android non disponibile: " + e); }
    }

    private BluetoothDevice telefono() {
        BluetoothProfile p = client;
        if (p == null) return null;
        List<BluetoothDevice> l = p.getConnectedDevices();
        return l == null || l.isEmpty() ? null : l.get(0);
    }
    private Object chiama(String nome, BluetoothDevice d) throws Exception { return client.getClass().getMethod(nome, BluetoothDevice.class).invoke(client, d); }

    /** 0 sul telefono, 1 in passaggio, 2 in auto, -1 non si sa. */
    int audio() {
        try {
            BluetoothDevice d = telefono();
            if (d == null) return -1;
            return audio = ((Number) chiama("getAudioState", d)).intValue();
        } catch (Exception e) { return audio; }
    }

    /** Apre Siri, o la chiude se è aperta. Vuoto se la richiesta è partita, altrimenti il motivo. */
    String siri() {
        try {
            if (client == null) { lega(); return "Vivavoce non pronto, riprova tra poco"; }
            BluetoothDevice d = telefono();
            if (d == null) return "Collega prima il telefono al Bluetooth";
            boolean chiudi = attiva, ok = Boolean.TRUE.equals(chiama(chiudi ? "stopVoiceRecognition" : "startVoiceRecognition", d));
            Registro.info("Siri", (chiudi ? "Chiusura" : "Apertura") + (ok ? " chiesta" : " rifiutata dalla radio"));
            if (!ok) { attiva = false; return "La radio non ha accettato la richiesta"; }
            h.post(() -> { h.removeCallbacks(muta); attesa = !chiudi; if (attesa) h.postDelayed(muta, 6000); });
            if (chiudi) attiva = false;
            return "";
        } catch (Exception e) {
            Throwable t = e.getCause() == null ? e : e.getCause();
            Registro.avviso("Siri", "Richiesta non riuscita: " + t.getClass().getSimpleName());
            return "Questa radio non permette di richiamare Siri";
        }
    }

    private final BroadcastReceiver fatti = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if ((BASE + "AUDIO_STATE_CHANGED").equals(i.getAction())) {
                int n = i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                if (n == audio && !attesa) return;
                audio = n;
                Registro.info("Telefono", "Audio " + (n == 2 ? "in auto" : n == 1 ? "in passaggio" : "sul telefono"));
                if (n == 2 && attesa) risposta(true); else if (n == 0 && attiva) risposta(false);
                eco.audio(n);
            } else if (i.hasExtra(EXTRA_VOCE)) {
                boolean si = i.getIntExtra(EXTRA_VOCE, 0) == 1;
                Registro.info("Siri", si ? "Aperta" : "Chiusa");
                risposta(si);
            }
        }
    };
    private void risposta(boolean si) {
        attiva = si;
        if (si) { attesa = false; h.removeCallbacks(muta); }
    }

    void chiudi() {
        h.removeCallbacks(muta);
        if (ascolta) try { ctx.unregisterReceiver(fatti); } catch (Exception ignore) {}
        try { if (client != null) BluetoothAdapter.getDefaultAdapter().closeProfileProxy(PROFILO, client); } catch (Exception ignore) {}
        client = null;
    }
}

package it.mitos.auto;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Handler;

/**
 * Bip degli avvisi. Non passano dalla pagina: il motore web usa il canale della musica di Android, che com.syu.ms tiene a zero
 * quando la sorgente non è un'app (letto nel registro della radio con la musica Bluetooth: canale 3 a 0 su 15, canale 4 a 7 su 7).
 * Si suona sul canale che in quel momento è più alto. Nessun cambio di sorgente e nessuna richiesta di audio: la musica non si ferma.
 */
final class Bip {
    private static final int HZ = 44100, ATTESA = 120, DURA = 170, PASSO = 240, CODA = 80;
    /** A parità di livello vince il primo: la sveglia è il canale su cui passa anche la musica Bluetooth. */
    private static final int[] CANALI = {AudioManager.STREAM_ALARM, AudioManager.STREAM_SYSTEM, AudioManager.STREAM_MUSIC, AudioManager.STREAM_NOTIFICATION};
    private static final String[] NOMI = {"sveglia", "sistema", "musica", "notifiche"};
    private final AudioManager am;
    private final Handler h;
    private AudioTrack pista;
    private int alzato = -1, prima, messo;
    private final Runnable fine = this::fine;

    Bip(Context c, Handler q) { am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE); h = q; }

    /** n bip alla frequenza data, volume 0-100. */
    void suona(int n, int hz, int volume, int sorgente) {
        fine();
        if (am == null || volume <= 0) return;
        try {
            int k = 0;
            StringBuilder livelli = new StringBuilder();
            for (int i = 0; i < CANALI.length; i++) {
                if (livello(i) > livello(k)) k = i;
                livelli.append(i == 0 ? "" : ", ").append(NOMI[i]).append(' ').append(am.getStreamVolume(CANALI[i])).append('/').append(am.getStreamMaxVolume(CANALI[i]));
            }
            if (livello(k) <= 0) { // tutti a zero: si alza la sveglia per la durata del bip, poi torna com'era
                k = 0;
                prima = am.getStreamVolume(CANALI[0]);
                am.setStreamVolume(CANALI[0], am.getStreamMaxVolume(CANALI[0]), 0);
                messo = am.getStreamVolume(CANALI[0]);
                alzato = CANALI[0];
            }
            short[] s = onda(Math.max(1, Math.min(5, n)), Math.max(200, Math.min(4000, hz)), Math.min(100, volume));
            pista = new AudioTrack(new AudioAttributes.Builder().setLegacyStreamType(CANALI[k]).build(),
                new AudioFormat.Builder().setSampleRate(HZ).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
                s.length * 2, AudioTrack.MODE_STATIC, AudioManager.AUDIO_SESSION_ID_GENERATE);
            pista.write(s, 0, s.length);
            pista.play();
            Registro.info("Audio", "Bip " + n + " su " + NOMI[k] + (alzato >= 0 ? ", alzata" : "") + ", sorgente " + sorgente + " (" + livelli + ")");
            h.postDelayed(fine, s.length * 1000L / HZ + 400);
        } catch (Exception e) { Registro.errore("Audio", "Bip non riuscito", e); fine(); }
    }

    private float livello(int i) { return am.isStreamMute(CANALI[i]) ? 0 : am.getStreamVolume(CANALI[i]) / (float) Math.max(1, am.getStreamMaxVolume(CANALI[i])); }

    /** Un po' di silenzio davanti: l'uscita audio ferma può tagliare i primi istanti. La terza armonica fa emergere il bip dal rumore di marcia. */
    private static short[] onda(int n, int hz, int volume) {
        short[] s = new short[HZ / 1000 * (ATTESA + PASSO * (n - 1) + DURA + CODA)];
        int lungo = HZ / 1000 * DURA, bordo = HZ / 1000 * 8;
        double a = 32767 * .9 * volume / 100;
        for (int b = 0; b < n; b++) for (int i = 0, da = HZ / 1000 * (ATTESA + PASSO * b); i < lungo; i++) {
            double t = 2 * Math.PI * hz * i / HZ, inv = Math.min(1, Math.min(i, lungo - i) / (double) bordo);
            s[da + i] = (short) (a * inv * (Math.sin(t) * .8 + Math.sin(3 * t) * .2));
        }
        return s;
    }

    void fine() {
        h.removeCallbacks(fine);
        if (pista != null) { try { pista.release(); } catch (Exception ignore) {} pista = null; }
        if (alzato >= 0) {
            int c = alzato;
            alzato = -1;
            try { if (am.getStreamVolume(c) == messo) am.setStreamVolume(c, prima, 0); } catch (Exception ignore) {} // se nel frattempo l'ha cambiato la radio, vale il suo
        }
    }
}

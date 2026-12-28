package it.mitos.auto;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Musica da chiavetta e memoria interna. Suona da qui e non dalla pagina, così continua con un'altra app davanti. */
final class Lettore {
    interface Mano { void sorgente(); }
    private final Context ctx;
    private final Mappe.Eco eco;
    private final Mano mano;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final List<String> lista = new ArrayList<>();
    private final AudioFocusRequest fuoco;
    private MediaPlayer mp;
    private int i, errori;
    private boolean pronto, suona, sospesa, haFuoco;
    private String titolo = "", artista = "";

    Lettore(Context c, Mappe.Eco e, Mano m) {
        ctx = c;
        eco = e;
        mano = m;
        fuoco = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributi()).setOnAudioFocusChangeListener(this::fuoco, h).build();
    }
    private static AudioAttributes attributi() { return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(); }

    private void fuoco(int n) {
        if (n == AudioManager.AUDIOFOCUS_GAIN) { if (sospesa) { sospesa = false; parti(); } }
        else if (n == AudioManager.AUDIOFOCUS_LOSS) { haFuoco = false; sospesa = false; pausa(); }
        else if (suona) { sospesa = true; ferma(); } // avviso o chiamata: poi riprende
    }

    /** Elenco dei brani in JSON e brano da cui partire. */
    void apri(String json, int da) {
        lista.clear();
        try { JSONArray a = new JSONArray(json); for (int k = 0; k < a.length() && k < 2000; k++) lista.add(a.getString(k)); } catch (Exception e) { return; }
        errori = 0;
        carica(da);
    }

    private void carica(int k) {
        if (lista.isEmpty()) return;
        i = (k % lista.size() + lista.size()) % lista.size();
        libera();
        titolo = new File(lista.get(i)).getName().replaceFirst("\\.[A-Za-z0-9]+$", "");
        artista = "";
        try {
            File f = Archivio.lecito(lista.get(i));
            final String nome = f.getPath();
            final int mio = i;
            mp = new MediaPlayer();
            mp.setAudioAttributes(attributi());
            mp.setWakeMode(ctx, android.os.PowerManager.PARTIAL_WAKE_LOCK);
            mp.setDataSource(nome);
            mp.setOnPreparedListener(m -> { if (m != mp) return; pronto = true; errori = 0; parti(); });
            mp.setOnCompletionListener(m -> { if (m == mp) carica(i + 1); });
            mp.setOnErrorListener((m, w, x) -> { if (m == mp) guasto(); return true; });
            mp.prepareAsync();
            new Thread(() -> {
                String t = null, r = null;
                MediaMetadataRetriever q = new MediaMetadataRetriever();
                try { q.setDataSource(nome); t = q.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE); r = q.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST); } catch (Exception ignore) {}
                try { q.release(); } catch (Exception ignore) {}
                final String ft = t, fr = r;
                h.post(() -> { if (mio != i || lista.isEmpty()) return; if (ft != null && !ft.trim().isEmpty()) titolo = ft.trim(); if (fr != null) artista = fr.trim(); dici(); });
            }, "titoli").start();
            dici();
        } catch (Exception e) { guasto(); }
    }
    private void guasto() {
        Registro.avviso("File", "Brano non riproducibile");
        libera();
        if (++errori < Math.min(5, lista.size())) h.postDelayed(() -> carica(i + 1), 300); else { suona = false; dici(); }
    }

    private void parti() {
        if (mp == null || !pronto) return;
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (!haFuoco) haFuoco = am == null || am.requestAudioFocus(fuoco) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        if (!haFuoco) { dici(); return; } // chiamata in corso
        mano.sorgente();
        try { mp.start(); suona = true; } catch (IllegalStateException e) { guasto(); return; }
        batti();
    }
    private void ferma() { if (mp != null && pronto && suona) try { mp.pause(); } catch (IllegalStateException ignore) {} suona = false; h.removeCallbacks(battito); dici(); }

    void pausa() { sospesa = false; if (suona) ferma(); }
    void tasto(String t, int n) {
        if (lista.isEmpty()) return;
        if (t.equals("play")) { if (suona) pausa(); else if (mp == null) carica(i); else parti(); }
        else if (t.equals("dopo")) carica(i + 1);
        else if (t.equals("prima")) { if (mp != null && pronto && mp.getCurrentPosition() > 4000) { mp.seekTo(0); dici(); } else carica(i - 1); }
        else if (t.equals("vai") && mp != null && pronto) { mp.seekTo(Math.max(0, Math.min(mp.getDuration() - 500, n))); dici(); }
        else if (t.equals("scegli")) carica(n);
        else if (t.equals("chiudi")) chiudi();
    }

    private final Runnable battito = this::batti;
    private void batti() { h.removeCallbacks(battito); dici(); if (suona) h.postDelayed(battito, 1000); }
    private void dici() { eco.evento("lettore", stato()); }
    JSONObject stato() {
        JSONObject o = new JSONObject();
        try {
            o.put("c", !lista.isEmpty());
            if (!lista.isEmpty()) o.put("suona", suona).put("t", titolo).put("a", artista).put("i", i).put("n", lista.size()).put("p", mp != null && pronto ? mp.getCurrentPosition() / 1000 : 0).put("d", mp != null && pronto ? Math.max(0, mp.getDuration()) / 1000 : 0).put("f", lista.get(i));
        } catch (Exception ignore) {}
        return o;
    }

    private void libera() { h.removeCallbacks(battito); pronto = false; suona = false; if (mp != null) { try { mp.release(); } catch (Exception ignore) {} mp = null; } }
    void chiudi() {
        libera();
        lista.clear();
        sospesa = false;
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (haFuoco && am != null) am.abandonAudioFocusRequest(fuoco);
        haFuoco = false;
        dici();
    }
}

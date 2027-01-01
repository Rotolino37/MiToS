package it.mitos.auto;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

/**
 * Radio e musica Bluetooth continuano con le altre app davanti. Si fermano solo a vicenda, con CarPlay o quando lo chiede chi guida.
 * Una chiamata o un'app con audio proprio le mettono in pausa: poi riprende quella di prima.
 * Sorgenti di com.syu.ms: 0 nessuna, 1 radio, 2 telefono, 3 musica Bluetooth, 10 CarPlay e altre app, 15 chiamata di CarPlay.
 */
final class Suono {
    interface Mano { boolean comando(int m, int c, int[] v); void radio(); }
    private static final int RADIO = 1, TELEFONO = 2, MUSICA = 3, ALTRE = 10;
    private final Context ctx;
    private final Mano mano;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final SharedPreferences pref;
    private int voluta, ora = -1, telefono, tentativi, quadro = 1;
    private boolean carplay, davanti, attesa, suonato, quadroVisto, chiamataCp, caduto;
    private final java.util.ArrayDeque<Long> riprese = new java.util.ArrayDeque<>();
    private long spento = -99999, primo;
    private final Runnable riprendi = this::riprendi, tardi = () -> attesa = false, pausa = this::pausa, suona = this::suona;
    /** La sorgente è rimasta sulla musica, ma il telefono al ricollegamento è fermo. */
    private void suona() { if (voluta == MUSICA && ora == MUSICA && quadro != 0 && !carplay && !inChiamata()) { Registro.info("Audio", "Riprendo la musica del telefono"); mano.comando(0, 0, new int[] {MUSICA}); h.postDelayed(() -> { if (voluta == MUSICA && !inChiamata()) mano.comando(2, 27, null); }, 700); } }
    private void pausa() {
        if (ora != MUSICA || telefono < 2 || quadro == 0) return;
        pref.edit().putBoolean("pausa", true).apply();
        if (suonato) attesa = false; // messa in pausa da chi guida dopo l'accensione: se il Bluetooth cade un attimo non deve ripartire
    }

    Suono(Context c, Mano m) {
        ctx = c;
        mano = m;
        pref = c.getSharedPreferences("suono", 0);
        voluta = pref.getInt("voluta", 0);
        // solo dopo una vera accensione: riaprendo MiToS la radio non deve partire da sola
        long acceso = SystemClock.elapsedRealtime();
        boolean gia = Math.abs(System.currentTimeMillis() - acceso - pref.getLong("avvio", 0)) < 60000;
        pref.edit().putLong("avvio", System.currentTimeMillis() - acceso).apply();
        if (!gia && acceso < 240000 && voluta != 0 && pref.getBoolean("riprendi", true)) accensione();
        else if (acceso < 240000 && !gia) vuole(0);
    }

    void scelta(boolean si) { pref.edit().putBoolean("riprendi", si).apply(); }

    /** Pausa dal telefono: se dura, alla prossima accensione la musica non riparte. Allo spegnimento lo stato cade da solo, e non conta. */
    void riproduzione(int n) {
        h.removeCallbacks(pausa);
        suonando = n == 1;
        sente();
        if (n == 1) { suonato = true; pref.edit().putBoolean("pausa", false).apply(); } else h.postDelayed(pausa, 6000);
    }

    private void accensione() {
        if (voluta == MUSICA && pref.getBoolean("pausa", false)) return;
        attesa = true;
        suonato = false;
        tentativi = 0;
        h.removeCallbacks(riprendi);
        h.removeCallbacks(tardi);
        h.postDelayed(riprendi, 5000);
        h.postDelayed(tardi, 120000); // il telefono può collegarsi anche dopo un minuto
        Registro.info("Audio", "Accensione: riprendo " + nome(voluta));
    }

    private static String nome(int n) { return n == RADIO ? "la radio" : n == MUSICA ? "la musica" : "nulla"; }
    private void vuole(int n) { if (voluta != n) { voluta = n; pref.edit().putInt("voluta", n).apply(); } }
    private boolean inChiamata() { return chiamataCp || telefono >= 3 && telefono != 6; }

    /** Comando dato dalla pagina: 0 vuol dire "spegni", non "è finita". */
    void chiesta(int n) {
        attesa = false;
        carplay = false;
        tentativi = 0;
        h.removeCallbacks(riprendi);
        if (n == 0) spento = SystemClock.elapsedRealtime();
        vuole(n == RADIO || n == MUSICA ? n : 0);
    }

    void sorgente(int n) {
        int prima = ora;
        ora = n;
        if (prima != n) Registro.info("Audio", "Sorgente " + n + (davanti ? "" : ", MiToS dietro") + (carplay ? ", CarPlay" : ""));
        h.removeCallbacks(riprendi);
        sente();
        if (prima == MUSICA && (n == ALTRE || n == 0) && voluta == MUSICA && !carplay && !inChiamata() && SystemClock.elapsedRealtime() - bassaDa < 3000) {
            rinuncia("la radio cambia sorgente");
            tentativi = 0;
            h.postDelayed(riprendi, 1500);
            return;
        }
        if (n == RADIO || n == MUSICA) { if (n == voluta) tentativi = 0; carplay = false; if (!attesa) vuole(n); else if (n == voluta) attesa = false; }
        else if (n == ALTRE && carplay) vuole(0);
        else if (n == 0 && voluta != 0 && prima != ALTRE && prima != -1 && SystemClock.elapsedRealtime() - spento > 3000) h.postDelayed(riprendi, 1500);
        // sorgente al telefono senza una chiamata: qualcuno l'ha chiesta per errore. Si aspetta, perché lo stato della chiamata vera può arrivare dopo
        else if (n == TELEFONO && voluta != 0 && prima != -1 && !attesa) h.postDelayed(riprendi, 2500);
    }

    private static boolean collegato(int n) { return n >= 2 && n != 6; }
    void telefono(int n) {
        boolean era = inChiamata(), torna = caduto && collegato(n);
        if (n == 0) caduto = true; else if (torna) caduto = false;
        telefono = n;
        if (era && !inChiamata() && voluta != 0) { tentativi = 0; h.removeCallbacks(riprendi); h.postDelayed(riprendi, 3000); }
        // telefono tornato: riprende la musica che suonava quando si è perso, a meno che fosse in pausa
        else if ((torna || attesa && n == 2) && voluta == MUSICA && Auto.carplay() == 0 && (attesa || !pref.getBoolean("pausa", false))) { tentativi = 0; h.removeCallbacks(riprendi); h.postDelayed(ora == MUSICA ? suona : riprendi, 2500); }
    }

    /** Chiamata che passa da CarPlay: alla fine riprende quello che si ascoltava. */
    void chiamataCarplay(boolean si) {
        boolean era = inChiamata();
        chiamataCp = si;
        h.removeCallbacks(riprendi);
        if (era && !inChiamata() && voluta != 0) { tentativi = 0; h.postDelayed(riprendi, 3000); }
    }

    /** Quadro: da spento non si riprende nulla, alla riaccensione senza riavvio sì. */
    void quadro(int n) {
        if (n != 0) quadroVisto = true;
        if (quadro == n || !quadroVisto) return; // uno zero senza un uno prima può voler dire "dato assente"
        quadro = n;
        Registro.info("Audio", n == 0 ? "Quadro spento" : "Quadro acceso");
        h.removeCallbacks(riprendi);
        if (n != 0 && voluta != 0 && pref.getBoolean("riprendi", true)) accensione();
    }

    void apreCarplay() {
        h.removeCallbacks(riprendi);
        attesa = false;
        carplay = true;
        vuole(0);
        if (ora == RADIO || ora == MUSICA) mano.comando(0, 0, new int[] {0});
    }

    void davanti(boolean si) {
        davanti = si;
        sente();
        if (!si) return;
        carplay = false;
        if (ora == RADIO) mano.radio(); // se nel frattempo Android ha chiuso la schermata della radio, si riapre
        // un'altra app teneva l'audio: se ha smesso, torna quello che si ascoltava
        if (voluta != 0 && ora == ALTRE) { tentativi = 0; h.removeCallbacks(riprendi); h.postDelayed(riprendi, 1200); }
    }

    private void riprendi() {
        if (voluta == 0 || ora == voluta || carplay || quadro == 0 || inChiamata()) return;
        if (voluta == MUSICA && telefono < 2) return; // telefono assente: ci si riprova quando si collega
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (ora == ALTRE && (!davanti || am != null && am.isMusicActive())) return;
        long t = SystemClock.elapsedRealtime();
        if (tentativi == 0 || t - primo > 60000) { primo = t; tentativi = 0; }
        while (!riprese.isEmpty() && t - riprese.peekFirst() > 60000) riprese.removeFirst();
        if (riprese.size() >= 8) { Registro.avviso("Audio", "Troppe riprese in un minuto: mi fermo"); return; } // due app che si contendono l'audio
        riprese.addLast(t);
        if (++tentativi > 3) { Registro.avviso("Audio", "Non riesco a riprendere " + nome(voluta)); return; }
        Registro.info("Audio", "Riprendo " + nome(voluta) + ", tentativo " + tentativi);
        boolean ok = mano.comando(0, 0, new int[] {voluta});
        if (ok && voluta == RADIO) mano.radio();
        if (ok && voluta == MUSICA) h.postDelayed(() -> { if (voluta == MUSICA && !inChiamata()) mano.comando(2, 27, null); }, 700);
        h.postDelayed(riprendi, 6000);
    }

    // ---------- musica che va avanti ma non si sente ----------

    private boolean suonando, sentito, parla;
    private int attivi, zitti, rimedi;
    private long primoRimedio, bassaDa = -99999;
    private final Runnable ascolta = this::ascolta;
    private void sente() {
        h.removeCallbacks(ascolta);
        attivi = zitti = 0;
        if (davanti && suonando && ora == MUSICA && quadro != 0 && !carplay && !inChiamata()) h.postDelayed(ascolta, 5000);
    }
    /**
     * Il telefono suona e la sorgente è giusta, ma Android non riproduce nulla: il Bluetooth ha perso il diritto all'audio e scarta la musica.
     * Il comando Play glielo fa richiedere. Vale solo se su questa radio la musica è già risultata attiva: altrimenti il dato non è affidabile.
     */
    private void ascolta() {
        if (!davanti || !suonando || ora != MUSICA || quadro == 0 || carplay || inChiamata()) return;
        h.postDelayed(ascolta, 5000);
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null || parla) return;
        if (am.isMusicActive()) { zitti = 0; if (++attivi >= 3) sentito = true; return; }
        attivi = 0;
        if (!sentito || ++zitti < 2) return;
        zitti = 0;
        long t = SystemClock.elapsedRealtime();
        if (t - primoRimedio > 600000) { primoRimedio = t; rimedi = 0; }
        if (++rimedi > 3) return;
        Registro.avviso("Audio", "La musica va avanti ma non si sente: la richiedo, tentativo " + rimedi);
        if (t - bassaDa < 20000) rinuncia("la musica è rimasta muta");
        suona();
    }

    // ---------- musica più bassa durante le indicazioni ----------

    private final AudioFocusRequest abbassa = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setOnAudioFocusChangeListener(f -> {}).build();
    private boolean bassa;
    private final Runnable rialza = this::rialza;
    /** Chiede ad Android di abbassare la musica del telefono. Se la radio reagisce male si rinuncia per sempre, da soli. */
    void voce(boolean si, boolean abbassare) {
        parla = si;
        h.removeCallbacks(rialza);
        if (!si) { h.postDelayed(rialza, 300); return; }
        h.postDelayed(rialza, 20000); // se la fine della frase non arriva
        if (bassa || !abbassare || ora != MUSICA || voluta != MUSICA || !suonando || carplay || inChiamata() || pref.getBoolean("nonAbbassare", false)) return;
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        bassaDa = SystemClock.elapsedRealtime();
        bassa = am != null && am.requestAudioFocus(abbassa) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }
    private void rialza() {
        parla = false;
        h.removeCallbacks(rialza);
        if (!bassa) return;
        bassa = false;
        bassaDa = SystemClock.elapsedRealtime();
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am != null) am.abandonAudioFocusRequest(abbassa);
    }
    private void rinuncia(String perche) {
        rialza();
        bassaDa = -99999;
        pref.edit().putBoolean("nonAbbassare", true).apply();
        Registro.avviso("Audio", "Musica non più abbassata durante le indicazioni: " + perche);
    }

    /** Fotografia dell'audio all'avvio della guida: serve a capire dal registro chi zittisce la musica. */
    void nota(String motivo) { for (long ms : new long[] {0, 4000, 15000}) h.postDelayed(() -> nota(motivo, ms), ms); }
    private void nota(String motivo, long ms) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        Registro.info("Audio", "Nota, " + motivo + " +" + ms / 1000 + " s: " + stato() + ", telefono " + telefono + ", suono attivo " + (am.isMusicActive() ? "sì" : "no")
            + ", volume Android " + am.getStreamVolume(AudioManager.STREAM_MUSIC) + "/" + am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) + (am.isStreamMute(AudioManager.STREAM_MUSIC) ? " muto" : "") + ", modo " + am.getMode());
    }

    String stato() { return nome(voluta) + ", sorgente " + ora + (carplay ? ", CarPlay" : "") + (attesa ? ", in attesa" : ""); }
    void ferma() { rialza(); h.removeCallbacksAndMessages(null); }
}

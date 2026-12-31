package it.mitos.auto;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

/**
 * Ricollega il telefono al Bluetooth della radio quando si perde da solo: al rientro nel raggio e dopo l'avvio di CarPlay.
 * CarPlay viene prima: mentre si collega non si tenta nulla, dopo si fanno due tentativi e basta.
 * Mai a quadro spento, a Bluetooth spento, durante una ricerca o se è stato chi guida a scollegare.
 * L'indirizzo del telefono resta sulla radio, mai nel registro.
 */
final class Ricollega {
    interface Mano { boolean collega(String indirizzo); }
    /** Attese in secondi. Il primo quarto d'ora spesso, poi di rado; dopo circa due ore si smette. */
    private static final int[] ATTESE = {20, 20, 30, 30};
    private static final int TENTATIVI = 75, CARPLAY = 2;
    private final Mano mano;
    private final MainActivity a;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final SharedPreferences pref;
    private int stato = -1, fatti, attese, fattiCp, cadutePresto;
    private boolean quadro = true, quadroVisto, spento, manuale, cp, su, iniziato;
    private long fermoFino, collegatoDa, cpDa;
    private final Runnable giro = this::giro;

    Ricollega(MainActivity m, Mano q) { a = m; mano = q; pref = m.getSharedPreferences("ricollega", Context.MODE_PRIVATE); }

    void scelte(boolean raggio, boolean carplay) { pref.edit().putBoolean("raggio", raggio).putBoolean("carplay", carplay).apply(); }
    private boolean collegato() { return stato >= 2 && stato != 6; }

    /** Indirizzo del telefono collegato, così come lo scrive la radio. */
    void indirizzo(String s) {
        String m = nudo(s);
        if (m.length() != 12 || m.matches("0+") || s.equals(pref.getString("telefono", ""))) return;
        pref.edit().putString("telefono", s).apply();
        Registro.info("Bluetooth", "Telefono riconosciuto, indirizzo di " + s.length() + " caratteri");
    }
    static String nudo(String s) { return s == null ? "" : s.replaceAll("[^0-9A-Fa-f]", "").toUpperCase(java.util.Locale.ROOT); }

    void stato(int n) {
        stato = n;
        if (collegato()) {
            if (!su) {
                if (fatti + fattiCp > 0) Registro.info("Bluetooth", "Telefono ricollegato");
                collegatoDa = SystemClock.elapsedRealtime();
            }
            su = iniziato = true;
            ferma();
            fatti = 0;
            manuale = false;
            return;
        }
        if (n != 0) return; // in collegamento o in abbinamento: si vede come finisce
        if (su) {
            su = false;
            // se con CarPlay cade subito due volte, insistere lo disturberebbe
            if (fattiCp > 0 && SystemClock.elapsedRealtime() - collegatoDa < 60000) cadutePresto++;
            Registro.info("Bluetooth", manuale ? "Telefono scollegato a mano" : "Telefono perso");
            fatti = attese = 0;
            fra(8);
        } else if (!iniziato) { iniziato = true; fra(40); } // appena accesi il telefono di solito si collega da solo
    }

    void quadro(boolean si) {
        if (si) quadroVisto = true;
        if (quadro == si || !quadroVisto) return; // uno zero senza un uno prima può voler dire "dato assente"
        quadro = si;
        ferma();
        if (!si) return;
        manuale = false;
        fatti = attese = fattiCp = cadutePresto = 0;
        if (!collegato()) fra(40);
    }

    /** Comandi dati a mano dalla pagina. */
    void pagina(int c, int[] v, String[] t) {
        int n = v == null || v.length == 0 ? -1 : v[0];
        long ora = SystemClock.elapsedRealtime();
        if (c == 13 && n == 1) { manuale = true; ferma(); }
        else if (c == 29) acceso(n != 0);
        else if (c == 20) fermoFino = n == 1 ? ora + 45000 : ora + 3000;
        else if (c == 24) { manuale = false; fermoFino = ora + 30000; }
        else if (c == 40 && t != null && t.length > 0 && nudo(t[0]).equals(nudo(pref.getString("telefono", "")))) { pref.edit().remove("telefono").apply(); ferma(); }
    }
    void acceso(boolean si) { spento = !si; if (!si) ferma(); }

    /** Di nuovo in MiToS: se si stava aspettando CarPlay, si riprende. */
    void davanti() { if (stato == 0 && !manuale && quadro && !spento) { h.removeCallbacks(giro); fra(10); } }

    void ferma() { h.removeCallbacks(giro); }
    private void fra(int s) { h.removeCallbacks(giro); h.postDelayed(giro, s * 1000L); }

    private void giro() {
        String m = pref.getString("telefono", "");
        if (collegato() || manuale || spento || !quadro || m.isEmpty()) return;
        long ora = SystemClock.elapsedRealtime();
        if (ora < fermoFino) { fra(5); return; }
        boolean c = Auto.carplay() != 0;
        if (c != cp) { cp = c; cpDa = ora; if (!c) fatti = fattiCp = cadutePresto = 0; }
        if (c) {
            if (!pref.getBoolean("carplay", true) || fattiCp >= CARPLAY || cadutePresto >= 2) { fra(60); return; } // si aspetta che CarPlay finisca
            if (ora - cpDa < 10000) { fra(10); return; } // il tempo di stabilizzarsi
            fattiCp++;
            tenta(m, fattiCp, "con CarPlay collegato");
            fra(25);
            return;
        }
        // CarPlay aperto ma non ancora collegato: usa lui il Bluetooth, si guarda ogni 5 secondi per 2 minuti, poi di rado
        if (a.carplayAperto()) { fra(attese++ < 24 ? 5 : 60); return; }
        attese = 0;
        if (!pref.getBoolean("raggio", true)) { if (pref.getBoolean("carplay", true)) fra(30); return; }
        if (fatti >= TENTATIVI) return;
        tenta(m, ++fatti, "");
        fra(fatti <= ATTESE.length ? ATTESE[fatti - 1] : fatti < 18 ? 60 : 120);
    }

    private void tenta(String m, int n, String come) {
        // un tentativo su due con le sole cifre, se la radio scrive l'indirizzo con i separatori
        if (n <= 4 || n % 10 == 0) Registro.info("Bluetooth", "Ricollego il telefono, tentativo " + n + (come.isEmpty() ? "" : ", " + come));
        mano.collega(n % 2 == 0 ? nudo(m) : m);
    }
}

package it.mitos.auto;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Collegamento a com.syu.ms: segnali dell'auto, radio FM, Bluetooth del telefono, sorgente audio.
 * Codici ricavati dall'APK 26.1202: toolkit 1 = modulo; modulo 1 = comando, 3 = ascolta, 4 = smetti; ascoltatore 1 = dato.
 * Al CANbus non si inviano mai comandi: passano solo quelli elencati in AMMESSI.
 * Nomi e numeri del telefono: rubrica e ultime chiamate stanno nella memoria privata dell'app, mai nel registro o nella pagina di controllo.
 */
final class Auto {
    interface Eco { void segnale(String modulo, int codice, int[] v, String[] s); void rubrica(int n, boolean salvata); void tasto(String da, int n); void collegato(boolean si); }
    private static final String TK = "com.syu.ipc.IRemoteToolkit", MO = "com.syu.ipc.IRemoteModule", CB = "com.syu.ipc.IModuleCallback";
    private static final int PRINCIPALE = 0, RADIO = 1, BT = 2, SUONO = 4, CANBUS = 7;
    private static final int[] MODULI = {PRINCIPALE, RADIO, BT, CANBUS, SUONO};
    private static final String[] NOMI = {"main", "radio", "bt", "canbus", "sound"};
    /** Principale: 0 sorgente audio, 4 luci, 12 retromarcia, 32 e 33 luminosità di giorno e di notte, 50 quadro, 133 tasto passato a Car Link, 138 app davanti, 159 chiamata in corso da CarPlay, 165 app all'accensione, 166 e 167 avvio automatico di CarPlay. */
    private static final int[] COD_PRINCIPALE = {0, 4, 12, 32, 33, 50, 133, 138, 159, 165, 166, 167};
    private static final int[] COD_RADIO = {0, 1, 3, 4, 6, 9, 13, 14, 15, 16, 19, 20, 21, 22, 23, 27};
    private static final int[] COD_BT = {0, 1, 2, 5, 6, 7, 8, 9, 12, 13, 15, 16, 20, 22, 24, 25, 26, 28, 29, 31, 32, 33, 34, 36, 42, 49};
    /** Suono: 2 volume, 3 muto, 8 bilanciamento, 9 bassi e alti, 10 preimpostazione, 11 loudness, 25 finestra originale del volume visibile, 57 volume secondo la velocità. */
    private static final int[] COD_SUONO = {2, 3, 8, 9, 10, 11, 25, 57};
    /** Con un'altra app davanti restano solo sorgente audio, volume, quadro, tasto dell'assistente, app davanti, telefono, Bluetooth acceso e, se c'è un viaggio in corso, i suoi chilometri e consumi. */
    private boolean fondo(int i, int c) { return i == 0 && (c == 0 || c == 50 || c == 133 || c == 138 || c == 159) || i == 2 && (c == 6 || c == 8 || c == 9 || c == 31) || i == 4 && (c == 2 || c == 3 || c == 25) || i == 3 && viaggio && (c == 99 || c == 101 || c == 102 || c >= 104 && c <= 108); }
    private volatile boolean viaggio;
    private static final java.util.Set<Integer> AMMESSI = new java.util.HashSet<>(Arrays.asList(
        0, 11, 12, 133, 165, 166, 167, // sorgente audio, luminosità di giorno e di notte, rispondi e riaggancia di CarPlay, app all'accensione, avvio automatico di CarPlay
        1000, 1001, 1003, 1004, 1005, 1006, 1007, 1008, 1009, 1010, 1013, 1016, 1017, 1018, // radio: memorie, passi, ricerca, scansione, frequenza, RDS, stereo, locale. Traffico e AF com.syu.radio non li accetta da fuori
        2000, 2001, 2002, 2003, 2005, 2006, 2007, 2008, 2009, 2010, 2011, 2013, 2014, 2018, 2019, 2020, 2023, 2024, 2026, 2027, 2028, 2029, 2030, 2040, 2042, // Bluetooth
        4000, 4001, 4002, 4003, 4005, 4057)); // volume, bassi e alti, preimpostazione, bilanciamento, loudness, volume secondo la velocità. 4002, 4003 e 4005 com.syu.ms li passa anche alla MCU: ammessi solo questi tre, con il consenso del proprietario
    /** Anche un comando ammesso deve avere valori sensati. */
    private static boolean valido(int k, int[] v) {
        int n = v == null || v.length == 0 ? 0 : v[0], q = v == null || v.length < 2 ? 0 : v[1];
        switch (k) {
            case 0: return n >= 0 && n <= 16;
            case 11: case 12: return n >= 0 && n <= 100;
            case 133: return n == 5 || n == 6;
            case 165: return n >= 0 && n <= 3;
            case 166: case 167: return n == 0 || n == 1;
            case 2028: return n == 5 || n == -1;
            case 2030: return n >= 0 && n <= 10;
            case 4000: return n >= -7 && n <= 100;
            case 4001: return (n == 0 || n == 1) && q >= 0 && q <= 20;
            case 4002: return v != null && v.length == 1 && n >= 0 && n <= 8;
            case 4003: return v != null && v.length == 2 && n >= 0 && n <= 16 && q >= 0 && q <= 16; // 8 è il centro; 0 sinistra e davanti
            case 4005: return v != null && v.length == 1 && (n == 0 || n == 1);
            case 4057: return n >= 0 && n <= 10;
            default: return true;
        }
    }
    private static final int[] COD_CANBUS = {0, 1, 2, 3, 4, 5, 99, 100, 101, 102, 103, 104, 105, 106, 107, 108, 109, 112, 113, 118};

    private final Context ctx;
    private final Eco eco;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Map<String, String> ultimi = new TreeMap<>();
    private IBinder toolkit;
    private final IBinder[] moduli = new IBinder[MODULI.length];
    final Rubrica rubrica;
    private boolean voluto, legato, dietro;
    private int tentativi;
    private volatile String stato = "Non avviato";

    private final Ascolto[] ascolti = new Ascolto[MODULI.length];

    Auto(Context c, Eco e) { ctx = c.getApplicationContext(); eco = e; for (int i = 0; i < ascolti.length; i++) ascolti[i] = new Ascolto(NOMI[i]); rubrica = new Rubrica(ctx, h, e::rubrica); registro = new java.io.File(ctx.getFilesDir(), "chiamate.json"); leggiChiamate(); }
    private static int[] codici(int i) { return i == 0 ? COD_PRINCIPALE : i == 1 ? COD_RADIO : i == 2 ? COD_BT : i == 3 ? COD_CANBUS : COD_SUONO; }

    private final ServiceConnection filo = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName n, IBinder b) {
            toolkit = b;
            tentativi = 0;
            stato = "Collegato";
            Registro.info("Veicolo", "Collegato a com.syu.ms");
            ascolta();
            eco.collegato(true);
        }
        @Override public void onServiceDisconnected(ComponentName n) {
            toolkit = null;
            stato = "Interrotto";
            Registro.avviso("Veicolo", "com.syu.ms scollegato");
            eco.collegato(false);
        }
    };

    void avvia() {
        voluto = true;
        dietro = false;
        if (toolkit != null) { ascolta(); return; }
        lega();
    }

    /** Un'altra app davanti: si tolgono tutti gli ascolti tranne quelli del suono (vedi fondo). */
    void dietro() {
        veicolo(false);
        tasti(false);
        dietro = true;
        rubrica.interrotta();
        for (int i = 0; i < MODULI.length; i++) if (moduli[i] != null) for (int c : codici(i)) if (!fondo(i, c)) iscrivi(moduli[i], ascolti[i], c, false);
    }

    /** La pagina è appena nata: lo stato del telefono, arrivato mentre caricava, va ridetto. Gli altri moduli li rilegge da sola. */
    void ridiTelefono() {
        if (moduli[2] == null || dietro) return;
        for (int c : COD_BT) if (c != 22) { iscrivi(moduli[2], ascolti[2], c, false); iscrivi(moduli[2], ascolti[2], c, true); }
    }

    /** Dopo l'accensione porte e bordo tornano a dirsi da capo, anche se il valore è lo stesso. */
    void risincronizza() {
        if (moduli[3] == null) return;
        synchronized (ultimi) { ultimi.keySet().removeIf(k -> k.startsWith("canbus.")); }
        if (dietro) return;
        for (int c : COD_CANBUS) if (c <= 5) { iscrivi(moduli[3], ascolti[3], c, false); iscrivi(moduli[3], ascolti[3], c, true); }
    }

    /** Impostazioni dell'auto viste dalla centralina: solo lettura, e solo mentre la loro pagina è aperta. */
    private boolean guarda;
    void veicolo(boolean si) {
        if (guarda == si) return;
        guarda = si;
        if (moduli[3] != null) for (int c = 114; c <= 176; c++) if (c != 118 && (c < 131 || c > 134)) { iscrivi(moduli[3], ascolti[3], c, false); if (si) iscrivi(moduli[3], ascolti[3], c, true); }
    }

    /** Prova dei tasti al volante: finché la sua pagina è aperta si ascoltano anche gli altri codici del modulo principale. Solo lettura. */
    private boolean tasti;
    void tasti(boolean si) {
        if (tasti == si) return;
        tasti = si;
        if (moduli[0] == null) return;
        provaDa = android.os.SystemClock.elapsedRealtime();
        for (int c = 1; c <= 200; c++) if (Arrays.binarySearch(COD_PRINCIPALE, c) < 0) { iscrivi(moduli[0], prova, c, false); if (si) iscrivi(moduli[0], prova, c, true); }
    }
    private volatile long provaDa, tastoDa;
    /** Tasto dell'assistente al volante, visto nel registro della radio: com.syu.ms lo passa a Car Link con questo valore. */
    static final int ASSISTENTE = 576;
    private final Binder prova = new Binder() {
        @Override protected boolean onTransact(int code, Parcel d, Parcel r, int flags) throws RemoteException {
            if (code == INTERFACE_TRANSACTION) { if (r != null) r.writeString(CB); return true; }
            if (code != 1) return super.onTransact(code, d, r, flags);
            d.enforceInterface(CB);
            final int c = d.readInt();
            final int[] v = d.createIntArray();
            // appena chiesto, ogni codice manda il valore che ha già: non è un tasto
            if (v == null || v.length == 0 || !tasti || android.os.SystemClock.elapsedRealtime() - provaDa < 1500) return true;
            h.post(() -> eco.tasto("main." + c, v[0]));
            return true;
        }
    };

    /** Durante un viaggio i chilometri si seguono anche con CarPlay davanti. */
    void viaggio(boolean si) {
        if (viaggio == si) return;
        viaggio = si;
        if (dietro && moduli[3] != null) for (int c : COD_CANBUS) if (c >= 99 && c <= 108) { iscrivi(moduli[3], ascolti[3], c, false); if (fondo(3, c)) iscrivi(moduli[3], ascolti[3], c, true); }
    }

    void ferma() {
        voluto = false;
        h.removeCallbacksAndMessages(null);
        smetti();
        if (legato) { try { ctx.unbindService(filo); } catch (Exception ignore) {} legato = false; }
        toolkit = null;
    }

    private void lega() {
        if (!voluto || legato) return;
        try {
            Intent i = new Intent("com.syu.ms.toolkit").setComponent(new ComponentName("com.syu.ms", "app.ToolkitService"));
            legato = ctx.bindService(i, filo, Context.BIND_AUTO_CREATE);
            if (!legato) { try { ctx.unbindService(filo); } catch (Exception ignore) {} }
            stato = legato ? "In collegamento" : "Servizio com.syu.ms non trovato";
        } catch (SecurityException e) {
            legato = false;
            stato = "Accesso negato da com.syu.ms";
            Registro.errore("Veicolo", stato, e);
        }
        if (!legato && tentativi++ < 5) h.postDelayed(this::lega, 3000L * tentativi);
        else if (!legato) Registro.avviso("Veicolo", stato);
    }

    private IBinder modulo(int m) throws RemoteException {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(TK);
            d.writeInt(m);
            toolkit.transact(1, d, r, 0);
            r.readException();
            return r.readStrongBinder();
        } finally { r.recycle(); d.recycle(); }
    }

    private void iscrivi(IBinder m, IBinder a, int cod, boolean si) {
        Parcel d = Parcel.obtain();
        try {
            d.writeInterfaceToken(MO);
            d.writeStrongBinder(a);
            d.writeInt(cod);
            if (si) d.writeInt(1);
            m.transact(si ? 3 : 4, d, null, IBinder.FLAG_ONEWAY);
        } catch (RemoteException e) {
            Registro.avviso("Veicolo", "Codice " + cod + ": " + e);
        } finally { d.recycle(); }
    }

    private void ascolta() {
        try {
            // prima si toglie l'ascolto vecchio: chiedere due volte lo stesso codice raddoppia i dati
            tastoDa = android.os.SystemClock.elapsedRealtime();
            for (int i = 0; i < MODULI.length; i++) {
                moduli[i] = modulo(MODULI[i]);
                if (moduli[i] == null) continue;
                for (int c : codici(i)) iscrivi(moduli[i], ascolti[i], c, false);
                for (int c : codici(i)) if (!dietro || fondo(i, c)) iscrivi(moduli[i], ascolti[i], c, true);
            }
            stato = moduli[3] != null ? "Collegato" : "Collegato, modulo CANbus assente";
        } catch (Exception e) {
            stato = "Errore: " + e.getMessage();
            Registro.errore("Veicolo", "Ascolto non riuscito", e);
        }
    }

    private void smetti() {
        for (int i = 0; i < MODULI.length; i++) {
            if (moduli[i] != null) for (int c : codici(i)) iscrivi(moduli[i], ascolti[i], c, false);
            moduli[i] = null;
        }
    }

    /** ADB di rete, solo per questa accensione: con il livello del microfono sono le uniche proprietà di sistema che MiToS scrive. La pagina non ci arriva. */
    boolean adbRete(boolean si) {
        return invia(0, 161, null, new String[] {"service.adb.tcp.port", si ? String.valueOf(Adb.PORTA) : "-1"}) && invia(0, 161, null, new String[] {"ctl.restart", "adbd"});
    }

    /** Sensibilità del microfono integrato. 1 è il valore di fabbrica; a 4 chi ascolta sente peggio che a 3, quindi non si offre. Il nome è scritto così dal produttore. */
    static final String MICROFONO = "persist.audio.mic.senstivity";
    static int microfono() { try { return Integer.parseInt(proprieta(MICROFONO)); } catch (NumberFormatException e) { return -1; } }
    boolean microfono(int n) { return n >= 1 && n <= 3 && invia(0, 161, null, new String[] {MICROFONO, String.valueOf(n)}); }

    /** Invia un comando ammesso. Vero se è partito. */
    boolean comando(int m, int c, int[] v, String[] t) {
        int i = m == PRINCIPALE ? 0 : m == RADIO ? 1 : m == BT ? 2 : m == SUONO ? 4 : -1;
        if (i < 0 || !AMMESSI.contains(m * 1000 + c) || !valido(m * 1000 + c, v)) { Registro.avviso("Veicolo", "Comando non ammesso: " + m + "." + c); return false; }
        return invia(i, c, v, t);
    }

    private boolean invia(int i, int c, int[] v, String[] t) {
        IBinder b = moduli[i];
        if (b == null) return false;
        Parcel d = Parcel.obtain();
        try {
            d.writeInterfaceToken(MO);
            d.writeInt(c);
            d.writeIntArray(v);
            d.writeFloatArray(null);
            d.writeStringArray(t);
            b.transact(1, d, null, IBinder.FLAG_ONEWAY);
            Registro.info("Veicolo", "Comando " + NOMI[i] + "." + c + (i == 2 || v == null ? "" : " " + Arrays.toString(v)));
            return true;
        } catch (RemoteException e) {
            Registro.avviso("Veicolo", "Comando " + NOMI[i] + "." + c + ": " + e);
            return false;
        } finally { d.recycle(); }
    }


    JSONObject tutto() {
        JSONObject o = new JSONObject();
        try {
            JSONObject v = new JSONObject();
            synchronized (ultimi) { for (Map.Entry<String, String> e : ultimi.entrySet()) v.put(e.getKey(), new JSONArray(e.getValue())); }
            o.put("stato", stato).put("valori", v).put("cp", carplay());
        } catch (Exception ignore) {}
        return o;
    }

    /** Car Link: 0 non collegato, altrimenti collegato. Il numero non distingue il cavo dal Wi-Fi: senza fili la radio scrive 1. */
    static int carplay() {
        try { return Integer.parseInt(proprieta("sys.carlink.type")); } catch (NumberFormatException e) { return 0; }
    }
    private static String proprieta(String k) {
        try { return String.valueOf(Class.forName("android.os.SystemProperties").getMethod("get", String.class, String.class).invoke(null, k, "")).trim(); } catch (Exception e) { return ""; }
    }
    /** Come arrivano i dati dei telefoni abbinati: solo quanti sono e quanto sono lunghi, mai il contenuto. */
    private int forme;
    private void forma(int[] v, String[] t) {
        if (forme++ >= 6) return;
        StringBuilder b = new StringBuilder("Abbinati: ").append(v == null ? 0 : v.length).append(" numeri, testi");
        if (t != null) for (String q : t) b.append(' ').append(q == null ? "nullo" : q.length() + (q.contains(":") ? " con :" : q.contains("-") ? " con -" : "") + (Ricollega.nudo(q).length() == 12 ? " indirizzo" : ""));
        Registro.info("Bluetooth", b.toString());
    }

    // ---------- registro delle chiamate: nella memoria privata dell'app, le ultime 60 ----------

    private static final java.util.LinkedList<JSONArray> CHIAMATE = new java.util.LinkedList<>();
    private int fase;
    private boolean uscita, risposta;
    private String quando = "", chi = "", numero = "";
    private long numeroDa;
    private void nota(int n) {
        boolean era = fase >= 3 && fase != 6, ora = n >= 3 && n != 6;
        if (ora && !era) { if (android.os.SystemClock.elapsedRealtime() - numeroDa > 3000) chi = numero = ""; // rimasto dalla chiamata prima
            uscita = n == 3; risposta = false; quando = new java.text.SimpleDateFormat("yyyy/MM/dd HH:mm", java.util.Locale.US).format(new java.util.Date()); }
        if (n == 5) risposta = true;
        fase = n;
        if (!era || ora) return;
        synchronized (CHIAMATE) {
            if (!numero.isEmpty()) CHIAMATE.addFirst(new JSONArray(Arrays.asList(uscita ? 4 : risposta ? 5 : 6, chi, numero, quando)));
            while (CHIAMATE.size() > 60) CHIAMATE.removeLast();
        }
        chi = numero = "";
        scriviChiamate();
    }
    private static java.io.File registro;
    private static void leggiChiamate() {
        synchronized (CHIAMATE) {
            if (!CHIAMATE.isEmpty() || !registro.isFile()) return;
            try (java.io.FileInputStream in = new java.io.FileInputStream(registro)) {
                byte[] b = new byte[(int) Math.min(registro.length(), 200_000)];
                int o = 0, l;
                while (o < b.length && (l = in.read(b, o, b.length - o)) > 0) o += l;
                JSONArray a = new JSONArray(new String(b, 0, o, "UTF-8"));
                for (int i = 0; i < a.length() && i < 60; i++) if (a.optJSONArray(i) != null) CHIAMATE.add(a.getJSONArray(i));
            } catch (Exception e) { Registro.avviso("Telefono", "Ultime chiamate non leggibili"); }
        }
    }
    private static void scriviChiamate() { final String t = chiamate(); final java.io.File f = registro; if (f != null) Rubrica.suDisco(() -> Rubrica.scrivi(f, t)); }
    static String chiamate() { synchronized (CHIAMATE) { return new JSONArray(CHIAMATE).toString(); } }
    static void svuotaChiamate() { synchronized (CHIAMATE) { CHIAMATE.clear(); } scriviChiamate(); }

    private final class Ascolto extends Binder {
        private final String mod;
        Ascolto(String m) { mod = m; attachInterface(null, CB); }
        private int[] visti = {-99, -99, -99, -99};
        /** Riproduzione, rubrica e muto: solo numeri, servono a capire i difetti dal registro. */
        private void stato(int c, int[] v) {
            int i = c == 13 ? 0 : c == 29 ? 1 : c == 36 ? 2 : 3, n = v == null || v.length == 0 ? -1 : v[0];
            if (visti[i] == n || c == 36 && n % 25 != 0) return;
            visti[i] = n;
            Registro.info("Telefono", (c == 13 ? "Riproduzione " : c == 29 ? "Rubrica, stato " : c == 36 ? "Rubrica, avanzamento " : "Microfono muto ") + n);
        }
        @Override protected boolean onTransact(int code, Parcel d, Parcel r, int flags) throws RemoteException {
            if (code == INTERFACE_TRANSACTION) { if (r != null) r.writeString(CB); return true; }
            if (code != 1) return super.onTransact(code, d, r, flags);
            d.enforceInterface(CB);
            final int c = d.readInt();
            final int[] v = d.createIntArray();
            d.createFloatArray();
            final String[] t = d.createStringArray();
            if ("bt".equals(mod)) {
                if (c == 22) {
                    if (t == null || t.length < 2 || t[0] == null || t[1] == null || t[1].isEmpty()) return true;
                    rubrica.contatto(t[0], t[1]);
                    return true;
                }
                if (c == 8 && t != null && t.length > 0) { chi = t.length > 1 && t[0] != null ? t[0] : ""; String q = t[t.length > 1 ? 1 : 0]; if (q != null && !q.isEmpty()) { numero = q; numeroDa = android.os.SystemClock.elapsedRealtime(); } }
                if (c == 9 && v != null && v.length > 0) { if (v[0] != fase) Registro.info("Bluetooth", "Stato " + v[0] + ", CarPlay " + carplay()); nota(v[0]); }
                if (c == 13 || c == 29 || c == 36 || c == 42) stato(c, v);
                if (c == 5) forma(v, t);
                if (c == 6 && t != null && t.length > 0) rubrica.indirizzo(t[0]);
                if (c == 7 && t != null && t.length > 0) rubrica.nome(t[0]);
                if (c == 9 && v != null && v.length > 0) rubrica.collegato(v[0] >= 2 && v[0] != 6);
                if (c == 29 && v != null && v.length > 0) rubrica.stato(v[0]);
                h.post(() -> eco.segnale(mod, c, v, t));
                return true;
            }
            if (v == null && t == null) return true;
            // un tasto vale a ogni pressione, anche uguale alla precedente. Il valore rimasto da prima, ridetto all'ascolto, no
            if (c == 133 && "main".equals(mod)) {
                if (v != null && v.length > 0 && android.os.SystemClock.elapsedRealtime() - tastoDa > 1500) h.post(() -> eco.tasto("main.133", v[0]));
                return true;
            }
            String k = mod + "." + c, s = v == null ? "" : Arrays.toString(v), prima;
            // più dati con lo stesso codice (stazioni memorizzate): si distinguono dal primo numero
            if (("radio".equals(mod) && c == 4 || "sound".equals(mod) && c == 9) && v != null && v.length > 1) k += "." + v[0];
            synchronized (ultimi) { prima = v == null ? null : ultimi.put(k, s); }
            if (v == null || t != null && t.length > 0 || !s.equals(prima) || "sound".equals(mod) && c == 25) { // la finestra originale può riaprirsi senza aver detto di essersi chiusa
                if (c < 90 && !"radio".equals(mod) && !"sound".equals(mod)) Registro.info("Veicolo", "Segnale " + k + " = " + s);
                h.post(() -> eco.segnale(mod, c, v, t));
            }
            return true;
        }
    }
}

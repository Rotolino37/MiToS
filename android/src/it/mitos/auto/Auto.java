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
 * Nomi e numeri del telefono restano in memoria: mai nel registro, nella pagina di controllo o su disco.
 */
final class Auto {
    interface Eco { void segnale(String modulo, int codice, int[] v, String[] s); void rubrica(int n); void collegato(boolean si); }
    private static final String TK = "com.syu.ipc.IRemoteToolkit", MO = "com.syu.ipc.IRemoteModule", CB = "com.syu.ipc.IModuleCallback";
    private static final int PRINCIPALE = 0, RADIO = 1, BT = 2, SUONO = 4, CANBUS = 7;
    private static final int[] MODULI = {PRINCIPALE, RADIO, BT, CANBUS, SUONO};
    private static final String[] NOMI = {"main", "radio", "bt", "canbus", "sound"};
    /** Principale: 0 sorgente audio, 4 luci, 12 retromarcia, 32 e 33 luminosità di giorno e di notte, 50 quadro, 165 app all'accensione, 166 e 167 avvio automatico di CarPlay, 170 chiamata di CarPlay. */
    private static final int[] COD_PRINCIPALE = {0, 4, 12, 32, 33, 50, 165, 166, 167, 170};
    private static final int[] COD_RADIO = {0, 1, 3, 4, 13, 14, 16, 20, 21, 22, 27};
    private static final int[] COD_BT = {0, 1, 2, 5, 7, 8, 9, 12, 13, 22, 24, 26, 28, 29, 34, 35, 36, 42, 49};
    /** Suono: 2 volume, 3 muto, 25 finestra originale del volume visibile. */
    private static final int[] COD_SUONO = {2, 3, 25};
    /** Con un'altra app davanti restano solo la sorgente audio, il quadro e lo stato del telefono. */
    private static boolean fondo(int i, int c) { return i == 0 && (c == 0 || c == 50) || i == 2 && c == 9; }
    private static final java.util.Set<Integer> AMMESSI = new java.util.HashSet<>(Arrays.asList(
        0, 11, 12, 165, 166, 167, // sorgente audio, luminosità di giorno e di notte, app all'accensione, avvio automatico di CarPlay
        1003, 1004, 1005, 1006, 1011, 1013, // radio
        2000, 2001, 2002, 2003, 2005, 2006, 2007, 2009, 2010, 2011, 2013, 2020, 2024, 2026, 2027, 2035, 2036, 2037, 2042, // Bluetooth; 42 muto del microfono
        4000)); // volume
    private static final int[] COD_CANBUS = {0, 1, 2, 3, 4, 5, 99, 100, 101, 102, 103, 104, 105, 106, 107, 108, 109, 112, 113, 118};

    private final Context ctx;
    private final Eco eco;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Map<String, String> ultimi = new TreeMap<>();
    private IBinder toolkit;
    private final IBinder[] moduli = new IBinder[MODULI.length];
    private final Map<String, String> rubrica = new TreeMap<>(String.CASE_INSENSITIVE_ORDER); // nome\tnumero
    private boolean voluto, legato, dietro;
    private int tentativi;
    private volatile String stato = "Non avviato";

    private final Ascolto[] ascolti = new Ascolto[MODULI.length];
    private final Runnable avvisaRubrica;

    Auto(Context c, Eco e) { ctx = c.getApplicationContext(); eco = e; for (int i = 0; i < ascolti.length; i++) ascolti[i] = new Ascolto(NOMI[i]); avvisaRubrica = () -> eco.rubrica(rubrica.size()); }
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
        dietro = true;
        for (int i = 0; i < MODULI.length; i++) if (moduli[i] != null) for (int c : codici(i)) if (!fondo(i, c)) iscrivi(moduli[i], ascolti[i], c, false);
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

    private void iscrivi(IBinder m, Ascolto a, int cod, boolean si) {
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

    /** ADB di rete, solo per questa accensione: sono le uniche due proprietà di sistema che MiToS scrive. La pagina non ci arriva. */
    boolean adbRete(boolean si) {
        return invia(0, 161, null, new String[] {"service.adb.tcp.port", si ? String.valueOf(Adb.PORTA) : "-1"}) && invia(0, 161, null, new String[] {"ctl.restart", "adbd"});
    }

    /** Invia un comando ammesso. Vero se è partito. */
    boolean comando(int m, int c, int[] v, String[] t) {
        int i = m == PRINCIPALE ? 0 : m == RADIO ? 1 : m == BT ? 2 : m == SUONO ? 4 : -1;
        if (i < 0 || !AMMESSI.contains(m * 1000 + c)) { Registro.avviso("Veicolo", "Comando non ammesso: " + m + "." + c); return false; }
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

    String rubricaJson() {
        JSONArray a = new JSONArray();
        synchronized (rubrica) { for (String k : rubrica.keySet()) { String[] q = k.split("\t", 2); a.put(new JSONArray(Arrays.asList(q))); } }
        return a.toString();
    }
    void svuotaRubrica() { synchronized (rubrica) { rubrica.clear(); } }

    JSONObject tutto() {
        JSONObject o = new JSONObject();
        try {
            JSONObject v = new JSONObject();
            synchronized (ultimi) { for (Map.Entry<String, String> e : ultimi.entrySet()) v.put(e.getKey(), new JSONArray(e.getValue())); }
            o.put("stato", stato).put("valori", v);
        } catch (Exception ignore) {}
        return o;
    }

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
                    synchronized (rubrica) { if (rubrica.size() < 6000) rubrica.put((t[0].isEmpty() ? t[1] : t[0]).replace('\t', ' ') + "\t" + t[1], ""); }
                    h.removeCallbacks(avvisaRubrica);
                    h.postDelayed(avvisaRubrica, 700);
                    return true;
                }
                if (c == 13 || c == 29 || c == 36 || c == 42) stato(c, v);
                h.post(() -> eco.segnale(mod, c, v, t));
                return true;
            }
            if (v == null && t == null) return true;
            String k = mod + "." + c, s = v == null ? "" : Arrays.toString(v), prima;
            // più dati con lo stesso codice (stazioni memorizzate): si distinguono dal primo numero
            if ("radio".equals(mod) && c == 4 && v != null && v.length > 1) k += "." + v[0];
            synchronized (ultimi) { prima = v == null ? null : ultimi.put(k, s); }
            if (v == null || !s.equals(prima)) {
                if (c < 90 && !"radio".equals(mod) && !"sound".equals(mod)) Registro.info("Veicolo", "Segnale " + k + " = " + s);
                h.post(() -> eco.segnale(mod, c, v, t));
            }
            return true;
        }
    }
}

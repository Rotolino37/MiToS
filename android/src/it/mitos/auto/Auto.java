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
 * Segnali dell'auto da com.syu.ms, in sola lettura: si registrano soltanto gli ascoltatori, nessun comando.
 * Codici delle transazioni ricavati dall'APK 26.1202: toolkit 1 = modulo; modulo 3 = ascolta, 4 = smetti; ascoltatore 1 = dato.
 */
final class Auto {
    interface Eco { void segnale(String modulo, int codice, int[] v); void collegato(boolean si); }
    private static final String TK = "com.syu.ipc.IRemoteToolkit", MO = "com.syu.ipc.IRemoteModule", CB = "com.syu.ipc.IModuleCallback";
    private static final int PRINCIPALE = 0, CANBUS = 7;
    private static final int[] COD_PRINCIPALE = {4, 12};
    private static final int[] COD_CANBUS = {0, 1, 2, 3, 4, 5, 99, 100, 101, 102, 103, 104, 105, 106, 107, 108, 109, 112, 113, 118};

    private final Context ctx;
    private final Eco eco;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Map<String, String> ultimi = new TreeMap<>();
    private IBinder toolkit;
    private final IBinder[] moduli = new IBinder[2];
    private boolean voluto, legato;
    private int tentativi;
    private volatile String stato = "Non avviato";

    private final Ascolto aPrincipale = new Ascolto("main"), aCanbus = new Ascolto("canbus");

    Auto(Context c, Eco e) { ctx = c.getApplicationContext(); eco = e; }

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
        if (toolkit != null) { ascolta(); return; }
        lega();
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
            moduli[0] = modulo(PRINCIPALE);
            moduli[1] = modulo(CANBUS);
            if (moduli[0] != null) for (int c : COD_PRINCIPALE) iscrivi(moduli[0], aPrincipale, c, true);
            if (moduli[1] != null) for (int c : COD_CANBUS) iscrivi(moduli[1], aCanbus, c, true);
            stato = moduli[1] != null ? "Collegato" : "Collegato, modulo CANbus assente";
        } catch (Exception e) {
            stato = "Errore: " + e.getMessage();
            Registro.errore("Veicolo", "Ascolto non riuscito", e);
        }
    }

    private void smetti() {
        if (moduli[0] != null) for (int c : COD_PRINCIPALE) iscrivi(moduli[0], aPrincipale, c, false);
        if (moduli[1] != null) for (int c : COD_CANBUS) iscrivi(moduli[1], aCanbus, c, false);
        moduli[0] = moduli[1] = null;
    }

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
        @Override protected boolean onTransact(int code, Parcel d, Parcel r, int flags) throws RemoteException {
            if (code == INTERFACE_TRANSACTION) { if (r != null) r.writeString(CB); return true; }
            if (code != 1) return super.onTransact(code, d, r, flags);
            d.enforceInterface(CB);
            final int c = d.readInt();
            final int[] v = d.createIntArray();
            if (v == null) return true;
            String k = mod + "." + c, s = Arrays.toString(v), prima;
            synchronized (ultimi) { prima = ultimi.put(k, s); }
            if (!s.equals(prima)) {
                if (c < 90) Registro.info("Veicolo", "Segnale " + k + " = " + s);
                h.post(() -> eco.segnale(mod, c, v));
            }
            return true;
        }
    }
}

package app;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.SparseArray;
import java.util.ArrayList;
import java.util.List;

/** Stesse transazioni del vero com.syu.ms 26.1202. */
public class ToolkitService extends Service {
    static final SparseArray<Modulo> moduli = new SparseArray<>();
    static Modulo modulo(int n) { synchronized (moduli) { Modulo m = moduli.get(n); if (m == null) moduli.put(n, m = new Modulo(n)); return m; } }

    private final Binder toolkit = new Binder() {
        @Override protected boolean onTransact(int c, Parcel d, Parcel r, int f) throws RemoteException {
            if (c != 1) return super.onTransact(c, d, r, f);
            d.enforceInterface("com.syu.ipc.IRemoteToolkit");
            Modulo m = modulo(d.readInt());
            r.writeNoException();
            r.writeStrongBinder(m);
            return true;
        }
    };
    @Override public IBinder onBind(Intent i) { return toolkit; }

    static final class Modulo extends Binder {
        final int num;
        Modulo(int n) { num = n; }
        final SparseArray<String[]> testi = new SparseArray<>();
        final SparseArray<int[]> valori = new SparseArray<>();
        final SparseArray<List<IBinder>> orecchie = new SparseArray<>();

        @Override protected synchronized boolean onTransact(int c, Parcel d, Parcel r, int f) throws RemoteException {
            if (c < 1 || c > 4) return super.onTransact(c, d, r, f);
            d.enforceInterface("com.syu.ipc.IRemoteModule");
            if (c == 1) { int k = d.readInt(); int[] v = d.createIntArray(); d.createFloatArray(); String[] t = d.createStringArray(); android.util.Log.i("FintoSyu", "COMANDO " + num + "." + k + " " + java.util.Arrays.toString(v) + " " + java.util.Arrays.toString(t) + " fine");
                // come la vera: la sorgente chiesta diventa quella attiva, la finestra del volume si nasconde
                if (num == 0 && k == 0 && v != null && v.length > 0) cambia(0, new int[] {v[0]}, null);
                if (num == 4 && k == 0 && v != null && v.length > 0 && v[0] == -7) cambia(25, new int[] {0}, null);
                if (num == 4 && (k == 2 || k == 3 || k == 5)) cambia(k == 2 ? 10 : k == 3 ? 8 : 11, v, null); // confermati come fa la MCU
                return true;
            }
            if (c == 3) {
                IBinder b = d.readStrongBinder();
                int cod = d.readInt(), subito = d.readInt();
                List<IBinder> l = orecchie.get(cod);
                if (l == null) orecchie.put(cod, l = new ArrayList<>());
                l.add(b);
                if (subito == 1 && valori.get(cod) != null) manda(b, cod, valori.get(cod), testi.get(cod));
            }
            if (c == 4) { IBinder b = d.readStrongBinder(); List<IBinder> l = orecchie.get(d.readInt()); if (l != null) l.remove(b); }
            return true;
        }
        synchronized void cambia(int cod, int[] v, String[] t) {
            testi.put(cod, t);
            valori.put(cod, v);
            List<IBinder> l = orecchie.get(cod);
            android.util.Log.i("FintoSyu", "codice " + cod + " = " + java.util.Arrays.toString(v) + ", ascoltatori " + (l == null ? 0 : l.size()));
            if (l != null) for (IBinder b : l) try { manda(b, cod, valori.get(cod), t); } catch (RemoteException ignore) {}
        }
        private static void manda(IBinder b, int cod, int[] v, String[] t) throws RemoteException {
            Parcel d = Parcel.obtain();
            try {
                d.writeInterfaceToken("com.syu.ipc.IModuleCallback");
                d.writeInt(cod);
                d.writeIntArray(v);
                d.writeFloatArray(null);
                d.writeStringArray(t);
                b.transact(1, d, null, IBinder.FLAG_ONEWAY);
            } finally { d.recycle(); }
        }
    }
}

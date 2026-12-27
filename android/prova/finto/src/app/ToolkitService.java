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
    static Modulo modulo(int n) { synchronized (moduli) { Modulo m = moduli.get(n); if (m == null) moduli.put(n, m = new Modulo()); return m; } }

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
        final SparseArray<int[]> valori = new SparseArray<>();
        final SparseArray<List<IBinder>> orecchie = new SparseArray<>();

        @Override protected synchronized boolean onTransact(int c, Parcel d, Parcel r, int f) throws RemoteException {
            if (c < 1 || c > 4) return super.onTransact(c, d, r, f);
            d.enforceInterface("com.syu.ipc.IRemoteModule");
            if (c == 1) { android.util.Log.e("FintoSyu", "COMANDO RICEVUTO " + d.readInt()); return true; }
            if (c == 3) {
                IBinder b = d.readStrongBinder();
                int cod = d.readInt(), subito = d.readInt();
                List<IBinder> l = orecchie.get(cod);
                if (l == null) orecchie.put(cod, l = new ArrayList<>());
                l.add(b);
                if (subito == 1 && valori.get(cod) != null) manda(b, cod, valori.get(cod));
            }
            if (c == 4) { IBinder b = d.readStrongBinder(); List<IBinder> l = orecchie.get(d.readInt()); if (l != null) l.remove(b); }
            return true;
        }
        synchronized void cambia(int cod, int v) {
            valori.put(cod, new int[]{v});
            List<IBinder> l = orecchie.get(cod);
            android.util.Log.i("FintoSyu", "codice " + cod + " = " + v + ", ascoltatori " + (l == null ? 0 : l.size()));
            if (l != null) for (IBinder b : l) try { manda(b, cod, valori.get(cod)); } catch (RemoteException ignore) {}
        }
        private static void manda(IBinder b, int cod, int[] v) throws RemoteException {
            Parcel d = Parcel.obtain();
            try {
                d.writeInterfaceToken("com.syu.ipc.IModuleCallback");
                d.writeInt(cod);
                d.writeIntArray(v);
                d.writeFloatArray(null);
                d.writeStringArray(null);
                b.transact(1, d, null, IBinder.FLAG_ONEWAY);
            } finally { d.recycle(); }
        }
    }
}

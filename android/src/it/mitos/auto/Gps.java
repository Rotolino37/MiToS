package it.mitos.auto;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import org.json.JSONObject;

/** Solo GPS, un punto al secondo, solo con MiToS davanti. Le coordinate non finiscono mai nel registro. */
final class Gps implements LocationListener {
    private final Context ctx;
    private final Mappe.Eco eco;
    private boolean attivo, visto;
    private volatile long ultimo;
    private long chiesto;
    private int giri;
    private final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());

    Gps(Context c, Mappe.Eco e) { ctx = c; eco = e; }

    /** Il ricevitore a volte smette di rispondere: dopo 20 secondi senza punti si rifà la richiesta, poi sempre più di rado. */
    private final Runnable veglia = new Runnable() {
        @Override public void run() {
            if (!attivo) return;
            long ora = android.os.SystemClock.elapsedRealtime();
            if (ora - Math.max(chiesto, ultimoVero) > 20000L * Math.min(6, giri + 1)) {
                if (giri++ < 3) Registro.avviso("GPS", "Nessun punto: rifaccio la richiesta");
                ferma();
                avvia();
            } else h.postDelayed(this, 5000);
        }
    };
    private volatile long ultimoVero;

    void avvia() {
        if (attivo || ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return;
        LocationManager m = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
        try {
            if (m == null || !m.getAllProviders().contains(LocationManager.GPS_PROVIDER)) { Registro.avviso("GPS", "Ricevitore assente"); return; }
            m.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500, 0, this); // un punto al secondo: chiederne 1000 ms ne farebbe saltare qualcuno
            attivo = true;
            chiesto = android.os.SystemClock.elapsedRealtime();
            h.removeCallbacks(veglia);
            h.postDelayed(veglia, 5000);
            if (!m.isProviderEnabled(LocationManager.GPS_PROVIDER)) Registro.avviso("GPS", "Spento nelle impostazioni della radio");
        } catch (Exception e) { Registro.errore("GPS", "Non avviato", e); }
    }

    void ferma() {
        if (!attivo) return;
        ((LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE)).removeUpdates(this);
        attivo = false;
        h.removeCallbacks(veglia);
    }

    String stato() {
        if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return "Permesso mancante";
        if (!attivo) return "Fermo";
        return ultimo == 0 ? "In attesa del segnale" : System.currentTimeMillis() - ultimo < 5000 ? "Attivo" : "Segnale perso";
    }

    @Override public void onLocationChanged(Location l) {
        ultimo = System.currentTimeMillis();
        ultimoVero = android.os.SystemClock.elapsedRealtime();
        giri = 0;
        if (!visto) { visto = true; Registro.info("GPS", "Primo punto, precisione " + Math.round(l.getAccuracy()) + " m"); }
        try {
            JSONObject o = new JSONObject().put("lat", l.getLatitude()).put("lon", l.getLongitude())
                .put("v", l.hasSpeed() ? l.getSpeed() * 3.6 : 0).put("p", l.getAccuracy()).put("t", l.getTime());
            if (l.hasBearing() && l.getSpeed() > 1) o.put("d", l.getBearing());
            eco.evento("gps", o);
        } catch (Exception ignore) {}
    }
    @Override public void onStatusChanged(String p, int s, Bundle b) {}
    @Override public void onProviderEnabled(String p) { Registro.info("GPS", "Acceso"); }
    @Override public void onProviderDisabled(String p) { Registro.avviso("GPS", "Spento"); }
}

package it.mitos.auto;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Viaggio: parte e si ferma solo con il pulsante. Spegnere l'auto, chiudere MiToS o aprire CarPlay non lo interrompe.
 * Chilometri dal computer di bordo: viaggio A a passi di 100 m, contachilometri totale come riscontro.
 * Litri: se il viaggio A o B è stato azzerato alla partenza vale la sua media, che è quella dell'auto; altrimenti si somma il consumo istantaneo
 * e per i tratti non seguiti si usa la media. I codici sono del modulo canbus, solo ascoltati.
 */
final class Viaggio {
    private static final int ASSENTE = -1;
    private final SharedPreferences p;
    private int ist = ASSENTE, medA = ASSENTE, medB = ASSENTE, kmA = ASSENTE, kmB = ASSENTE, tot = ASSENTE, unita = 0;
    private long istDa;
    private double somma, peso; // consumo istantaneo del tratto di 100 m in corso, pesato sul tempo

    Viaggio(Context c) { p = c.getSharedPreferences("viaggio", 0); }

    boolean attivo() { return p.getBoolean("attivo", false); }
    private static long ora() { return android.os.SystemClock.elapsedRealtime(); }
    private float f(String k) { return p.getFloat(k, 0); }
    private int n(String k) { return p.getInt(k, ASSENTE); }

    private void campione(int nuovo) {
        long t = ora();
        if (ist != ASSENTE && istDa > 0) { double q = Math.min(5000, t - istDa); somma += ist / 10.0 * q; peso += q; }
        ist = nuovo;
        istDa = t;
    }

    synchronized void segnale(int c, int v) {
        switch (c) {
            case 99: campione(v == 65535 || v < 0 ? ASSENTE : v); break;
            case 101: tot = v == 16777215 || v <= 0 ? tot : v; if (attivo() && n("tot0") == ASSENTE && tot != ASSENTE) p.edit().putInt("tot0", tot).apply(); break;
            case 102: medA = v == 65535 || v <= 0 ? ASSENTE : v; break;
            case 106: medB = v == 65535 || v <= 0 ? ASSENTE : v; break;
            case 108: if (v == 16777215 || v < 0) return; kmB = v; if (attivo() && n("b0") == ASSENTE) p.edit().putInt("b0", v).apply(); break;
            case 104: if (v != 16777215 && v >= 0) avanza(v); break;
            case 113: unita = v & 255; break;
            default: return;
        }
        if (attivo()) if (c == 102 && medA != ASSENTE || c == 106 && medB != ASSENTE) p.edit().putInt(c == 102 ? "medA" : "medB", v).apply();
    }

    private void avanza(int v) {
        int prima = attivo() ? n("ultimo") : kmA;
        kmA = v;
        if (!attivo()) { somma = peso = 0; return; }
        SharedPreferences.Editor e = p.edit().putInt("ultimo", v);
        if (n("a0") == ASSENTE) e.putInt("a0", v);
        int d = prima == ASSENTE ? 0 : v >= prima ? v - prima : v, salto = n("salto"); // più piccolo di prima: viaggio A azzerato durante il percorso
        if (v < prima) e.putBoolean("azzerato", true).putInt("salto", prima);
        else if (salto != ASSENTE) {
            if (v >= salto && d > 50) { d = v - salto; e.putBoolean("azzerato", false); } // non era un azzeramento: all'accensione la centralina ha detto zero per un attimo
            if (v > 20) e.remove("salto");
        }
        if (d > 0 && d < 30000) {
            campione(ist);
            e.putFloat("decimi", f("decimi") + d);
            if (peso > 0 && d <= 5) e.putFloat("litri", (float) (f("litri") + somma / peso * d / 1000)).putFloat("seguiti", f("seguiti") + d);
            somma = peso = 0;
        }
        e.apply();
    }

    synchronized void avvia() {
        if (attivo()) return;
        somma = peso = 0;
        SharedPreferences.Editor e = p.edit();
        for (String k : new String[] {"tot0", "a0", "b0", "ultimo", "salto", "medA", "medB"}) e.remove(k);
        e.putFloat("decimi", 0).putFloat("litri", 0).putFloat("seguiti", 0).putBoolean("azzerato", false).putLong("inizio", System.currentTimeMillis()).putBoolean("attivo", true);
        if (tot != ASSENTE) e.putInt("tot0", tot);
        if (kmA != ASSENTE) e.putInt("a0", kmA).putInt("ultimo", kmA);
        if (kmB != ASSENTE) e.putInt("b0", kmB);
        if (medA != ASSENTE) e.putInt("medA", medA);
        if (medB != ASSENTE) e.putInt("medB", medB);
        e.commit();
        Registro.info("Viaggio", "Avviato");
    }

    /** Conto fino a questo momento. */
    private JSONObject conto() throws org.json.JSONException {
        double km = f("decimi") / 10.0;
        int t0 = n("tot0");
        if (t0 != ASSENTE && tot != ASSENTE && tot - t0 > km + 1.5) km = tot - t0; // il viaggio A non è arrivato: vale il contachilometri
        else if (t0 != ASSENTE && tot > t0 && km > (tot - t0) * 1.5 + 5) km = tot - t0; // o ha contato troppo
        double litri = -1, seguiti = f("seguiti") / 10.0;
        String fonte = "";
        if (unita == 0) {
            int a = medA != ASSENTE ? medA : n("medA"), b = medB != ASSENTE ? medB : n("medB"), a0 = n("a0"), b0 = n("b0");
            if (km >= 1 && b != ASSENTE && b0 != ASSENTE && b0 <= 5 && kmB != ASSENTE && Math.abs(kmB / 10.0 - km) < 1.5) { litri = b / 10.0 * km / 100; fonte = "auto"; }
            else if (km >= 1 && a != ASSENTE && a0 != ASSENTE && a0 <= 5 && !p.getBoolean("azzerato", false) && kmA != ASSENTE && Math.abs(kmA / 10.0 - km) < 1.5) { litri = a / 10.0 * km / 100; fonte = "auto"; }
            else if (seguiti > 0 || a != ASSENTE) {
                double media = seguiti >= 1 ? f("litri") / seguiti * 100 : a != ASSENTE ? a / 10.0 : f("litri") / seguiti * 100;
                litri = f("litri") + Math.max(0, km - seguiti) * media / 100;
                fonte = km > 0 && seguiti / km > .8 ? "somma" : "media";
            }
        }
        JSONObject o = new JSONObject().put("attivo", attivo()).put("inizio", p.getLong("inizio", 0)).put("km", Math.round(km * 10) / 10.0).put("fonte", fonte);
        if (t0 != ASSENTE) o.put("km0", t0).put("km1", Math.max(tot, t0 + (int) Math.round(km)));
        if (litri >= 0) o.put("litri", Math.round(litri * 1000) / 1000.0).put("media", km > 0 ? Math.round(litri / km * 1000) / 10.0 : 0);
        return o;
    }

    private JSONArray fatti() { try { return new JSONArray(p.getString("fatti", "[]")); } catch (Exception e) { return new JSONArray(); } }

    synchronized String stato() {
        try {
            JSONObject o = attivo() ? conto() : new JSONObject().put("attivo", false);
            return o.put("pronto", kmA != ASSENTE || tot != ASSENTE).put("fatti", fatti()).toString();
        } catch (Exception e) { return "{\"attivo\":false,\"fatti\":[]}"; }
    }

    synchronized void ferma(double prezzo) {
        if (!attivo()) return;
        try {
            JSONArray l = new JSONArray().put(conto().put("attivo", false).put("fine", System.currentTimeMillis()).put("prezzo", prezzo > 0 && prezzo < 10 ? prezzo : 0)), v = fatti();
            for (int i = 0; i < v.length() && i < 99; i++) l.put(v.get(i));
            p.edit().putString("fatti", l.toString()).putBoolean("attivo", false).commit();
            Registro.info("Viaggio", "Fermato");
        } catch (Exception e) { Registro.errore("Viaggio", "Fine", e); }
    }

    /** Prezzo o litri corretti a mano, oppure viaggio tolto dall'elenco. */
    synchronized void cambia(int i, String k, double x) {
        JSONArray l = fatti();
        if (i < 0 || i >= l.length()) return;
        try {
            if (k.equals("togli")) l.remove(i);
            else if (k.equals("prezzo") && x > 0 && x < 10) l.getJSONObject(i).put("prezzo", x);
            else if (k.equals("litri") && x > 0 && x < 500) { JSONObject o = l.getJSONObject(i); double km = o.optDouble("km", 0); o.put("litri", x).put("fonte", "tuo").put("media", km > 0 ? Math.round(x / km * 1000) / 10.0 : 0); }
            p.edit().putString("fatti", l.toString()).commit();
        } catch (Exception e) { Registro.errore("Viaggio", "Modifica", e); }
    }
}

package it.mitos.auto;

import android.webkit.JavascriptInterface;
import org.json.JSONArray;
import org.json.JSONObject;

/** Funzioni a disposizione della pagina (window.MiToSNativo). Rispondono in JSON o niente. */
final class Ponte {
    private final MainActivity a;
    Ponte(MainActivity m) { a = m; }

    @JavascriptInterface public String info() { return a.stato().toString(); }
    @JavascriptInterface public void pronta() { a.contenuti.pronta(); }
    @JavascriptInterface public void registra(String liv, String mod, String msg) {
        if (msg == null) return;
        Registro.riga("E".equals(liv) ? "E" : "W".equals(liv) ? "W" : "I", String.valueOf(mod), msg.length() > 2000 ? msg.substring(0, 2000) : msg);
    }

    @JavascriptInterface public String mappe() { return a.mappe.stato().toString(); }
    @JavascriptInterface public void indiceMappe() { a.mappe.indice(); }
    @JavascriptInterface public void scaricaMappa(String json) { a.mappe.scarica(json); }
    @JavascriptInterface public void chiavetta() { a.mappe.chiavetta(); }
    @JavascriptInterface public void pausaMappa(String id) { a.mappe.pausa(id); }
    @JavascriptInterface public void eliminaMappa(String id) { a.mappe.elimina(id); }

    @JavascriptInterface public String segnali() { return a.auto.tutto().toString(); }

    /** Radio, telefono e sorgente audio. Passano solo i comandi elencati in Auto.AMMESSI: al CANbus nessuno. */
    @JavascriptInterface public boolean comando(int modulo, int codice, String numeri, String testi) {
        try {
            JSONArray n = numeri == null || numeri.isEmpty() ? null : new JSONArray(numeri), t = testi == null || testi.isEmpty() ? null : new JSONArray(testi);
            int[] v = n == null ? null : new int[n.length()];
            for (int i = 0; n != null && i < v.length; i++) v[i] = n.getInt(i);
            String[] s = t == null ? null : new String[t.length()];
            for (int i = 0; t != null && i < s.length; i++) s[i] = t.getString(i);
            if (modulo == 0 && codice == 0 && v != null && v.length > 0) { final int q = v[0]; a.runOnUiThread(() -> a.suono.chiesta(q)); }
            if (modulo == 2 && (codice == 3 || codice == 27)) a.runOnUiThread(() -> a.suono.chiesta(codice == 27 ? 3 : 0));
            return a.auto.comando(modulo, codice, v, s);
        } catch (Exception e) { return false; }
    }
    @JavascriptInterface public String rubrica() { return a.auto.rubricaJson(); }
    @JavascriptInterface public void svuotaRubrica() { a.auto.svuotaRubrica(); }
    @JavascriptInterface public void chiamate(boolean si) { a.chiamate(si); }
    @JavascriptInterface public void radioPronta() { a.runOnUiThread(() -> { if (a.radio.prepara()) a.radioPronta(); }); }
    @JavascriptInterface public void radioSchermata() { a.runOnUiThread(() -> a.radio.schermata()); }
    @JavascriptInterface public void radioModo(boolean schermata) { a.getSharedPreferences("suono", 0).edit().putBoolean("schermata", schermata).apply(); }
    @JavascriptInterface public void riprendi(boolean si) { a.suono.scelta(si); }
    @JavascriptInterface public void volume(boolean nostro) { a.volume(nostro); }

    /** ADB interno e comandi arrivati dalla pagina di controllo. */
    @JavascriptInterface public String adb() { return a.adb.stato().toString(); }
    @JavascriptInterface public void adbAccendi(boolean si) { a.runOnUiThread(() -> { if (si) a.adb.accendi(); else a.adb.spegni("dalla radio"); }); }
    @JavascriptInterface public void adbRisposta(int id, boolean si) { a.runOnUiThread(() -> a.comandi.risposta(id, si)); }
    @JavascriptInterface public void rimettiLauncher() { a.runOnUiThread(() -> { if (a.adb.autorizzato()) a.rimettiLauncher(e -> {}); else scegliLauncher(); }); }
    @JavascriptInterface public boolean scegliLauncher() { return a.impostazione(android.provider.Settings.ACTION_HOME_SETTINGS); }

    /** Impostazioni di Android: solo le voci di Sistema. */
    @JavascriptInterface public String sistema() { return a.sistema.leggi().toString(); }
    @JavascriptInterface public String imposta(String k, String v) { return a.sistema.imposta(k, v); }
    @JavascriptInterface public boolean pagina(String k) { return a.sistema.pagina(k); }
    @JavascriptInterface public void reti(boolean si) { a.runOnUiThread(() -> a.sistema.reti(si)); }
    @JavascriptInterface public String elencoReti() { return a.sistema.elencoReti().toString(); }
    @JavascriptInterface public String collegaRete(String nome, String chiave) { return a.sistema.collega(nome, chiave); }
    @JavascriptInterface public String dimenticaRete(String nome) { return a.sistema.dimentica(nome); }
    @JavascriptInterface public String appUtente() { return a.sistema.app().toString(); }
    @JavascriptInterface public boolean appAzione(String p, String f) { return a.sistema.azione(p, f); }
    @JavascriptInterface public int liberaMemoria() { return a.sistema.libera(); }
    @JavascriptInterface public String carplayFinestra() { return a.sistema.carplayFinestra(); }

    /** Navigatore senza rete: le risposte lunghe arrivano con gli eventi "trovati" e "percorsi". Coordinate della mappa. */
    @JavascriptInterface public String strade() { return a.naviga.stato(); }
    @JavascriptInterface public String strada(double x, double y, double rotta, double avanti) { return a.naviga.strada(x, y, rotta, avanti); }
    @JavascriptInterface public void cerca(int id, String testo, double x, double y, int max) { if (testo != null && testo.length() < 120) a.naviga.cerca(id, testo, x, y, max); }
    @JavascriptInterface public void vicini(int id, String categorie, double x, double y, int max) { a.naviga.vicini(id, categorie, x, y, max); }
    @JavascriptInterface public void percorsi(int id, String tappe, double rotta, String modo, boolean noPedaggi, boolean noAutostrade, boolean noTraghetti, boolean solo) { a.naviga.percorsi(id, tappe, rotta, modo, noPedaggi, noAutostrade, noTraghetti, solo); }

    @JavascriptInterface public String app(String elenco) {
        JSONObject o = new JSONObject();
        for (String p : elenco.split(",")) try { o.put(p, a.getPackageManager().getLaunchIntentForPackage(p) != null); } catch (Exception ignore) {}
        return o.toString();
    }
    @JavascriptInterface public String tutteApp() { return Icone.elenco(a).toString(); }
    @JavascriptInterface public boolean launcherRadio() { return a.launcherRadio(); }
    @JavascriptInterface public boolean apri(String pacchetto) { return a.apri(pacchetto); }

    @JavascriptInterface public void controlla() { a.aggiorna.controlla(true); }
    @JavascriptInterface public void controllaDaSolo() { a.aggiorna.controlla(false); }
    @JavascriptInterface public void riavvia() { a.ricarica(); }
    @JavascriptInterface public boolean ripristina() { boolean ok = a.contenuti.indietro(); if (ok) a.ricarica(); return ok; }
    @JavascriptInterface public void installaApp() { a.runOnUiThread(() -> a.aggiorna.installaApk(a)); }

    /** Copie delle impostazioni e registri esportati: solo nella cartella MiToS, nomi fissi. */
    @JavascriptInterface public String salva(String nome, String testo) {
        try {
            if (!nome.matches("mitos-[a-z0-9-]{1,40}\\.(json|csv|log)") || testo.length() > 5_000_000) return "";
            java.io.File f = new java.io.File(Posti.radice(a), nome);
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { o.write(testo.getBytes("UTF-8")); }
            return "MiToS/" + nome;
        } catch (Exception e) { Registro.errore("Sistema", "Salvataggio", e); return ""; }
    }
    @JavascriptInterface public String leggiImpostazioni() {
        java.io.File f = new java.io.File(Posti.radice(a), "mitos-impostazioni.json");
        if (!f.isFile() || f.length() > 5_000_000) return "";
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int o = 0, l;
            while (o < b.length && (l = in.read(b, o, b.length - o)) > 0) o += l;
            return new String(b, 0, o, "UTF-8");
        } catch (Exception e) { return ""; }
    }

    @JavascriptInterface public String debug() { return a.debug.info().toString(); }
    @JavascriptInterface public String debugAccendi(boolean si) {
        String e = null;
        if (si) e = a.debug.avvia(); else a.debug.ferma("dalla radio");
        return e == null ? "" : e;
    }
}

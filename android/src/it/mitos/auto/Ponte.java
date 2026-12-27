package it.mitos.auto;

import android.webkit.JavascriptInterface;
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
    @JavascriptInterface public void pausaMappa(String id) { a.mappe.pausa(id); }
    @JavascriptInterface public void eliminaMappa(String id) { a.mappe.elimina(id); }

    @JavascriptInterface public String segnali() { return a.auto.tutto().toString(); }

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

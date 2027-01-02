package it.mitos.auto;

import android.webkit.JavascriptInterface;
import org.json.JSONArray;
import org.json.JSONObject;

/** Funzioni a disposizione della pagina (window.MiToSNativo). Rispondono in JSON o niente. */
final class Ponte {
    private final MainActivity a;
    Ponte(MainActivity m) { a = m; }

    @JavascriptInterface public String info() { return a.stato(false).toString(); }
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

    @JavascriptInterface public void veicolo(boolean si) { a.runOnUiThread(() -> a.auto.veicolo(si)); }
    @JavascriptInterface public String segnali() { return a.auto.tutto().toString(); }

    /** Radio, telefono e sorgente audio. Passano solo i comandi elencati in Auto.AMMESSI: al CANbus nessuno. */
    @JavascriptInterface public boolean comando(int modulo, int codice, String numeri, String testi) {
        try {
            JSONArray n = numeri == null || numeri.isEmpty() ? null : new JSONArray(numeri), t = testi == null || testi.isEmpty() ? null : new JSONArray(testi);
            int[] v = n == null ? null : new int[n.length()];
            for (int i = 0; n != null && i < v.length; i++) v[i] = n.getInt(i);
            String[] s = t == null ? null : new String[t.length()];
            for (int i = 0; t != null && i < s.length; i++) s[i] = t.getString(i);
            if (modulo == 0 && codice == 0 && v != null && v.length > 0) { final int q = v[0]; a.runOnUiThread(() -> { a.suono.chiesta(q); if (q != 10) a.lettore.pausa(); }); }
            if (modulo == 2 && (codice == 3 || codice == 27)) a.runOnUiThread(() -> { a.suono.chiesta(codice == 27 ? 3 : 0); if (codice == 27) a.lettore.pausa(); });
            if (modulo == 2 && (codice == 13 || codice == 20 || codice == 24 || codice == 29 || codice == 40)) a.runOnUiThread(() -> a.ricollega.pagina(codice, v, s));
            if (modulo == 2 && codice == 26) a.auto.rubrica.richiesta();
            if (modulo == 2 && codice == 40 && s != null && s.length > 0) a.auto.rubrica.elimina(s[0]);
            return a.auto.comando(modulo, codice, v, s);
        } catch (Exception e) { return false; }
    }
    @JavascriptInterface public String registroChiamate() { return Auto.chiamate(); }
    @JavascriptInterface public void svuotaChiamate() { Auto.svuotaChiamate(); }
    @JavascriptInterface public int carplay() { return Auto.carplay(); }
    @JavascriptInterface public void carplayChiamate(boolean apre) { a.carplayChiamate(apre); }

    /** Viaggio: parte e si ferma solo da qui. */
    @JavascriptInterface public String viaggio() { return a.viaggio.stato(); }
    @JavascriptInterface public void viaggioAvvia() { a.viaggio.avvia(); a.runOnUiThread(() -> a.auto.viaggio(true)); }
    @JavascriptInterface public void viaggioFerma(double prezzo) { a.viaggio.ferma(prezzo); a.runOnUiThread(() -> a.auto.viaggio(false)); }
    @JavascriptInterface public void viaggioCambia(int i, String k, double x) { a.viaggio.cambia(i, k, x); }

    /** File di chiavette e memoria interna: elenco e apertura. */
    @JavascriptInterface public String cartella(String p) { return a.archivio.elenco(p).toString(); }
    @JavascriptInterface public boolean eliminaFile(String p) { return a.archivio.elimina(p); }

    @JavascriptInterface public void installaFile(String p) { a.runOnUiThread(() -> a.aggiorna.installaFile(a, p)); }
    /** Musica da file: suona anche con un'altra app davanti. */
    @JavascriptInterface public void suona(String elenco, int da) { a.runOnUiThread(() -> a.lettore.apri(elenco, da)); }
    @JavascriptInterface public void lettore(String tasto, int n) { a.runOnUiThread(() -> a.lettore.tasto(tasto, n)); }
    @JavascriptInterface public String lettoreStato() { return a.lettore.stato().toString(); }

    @JavascriptInterface public String rubrica() { return a.auto.rubrica.json(); }
    @JavascriptInterface public void cancellaRubrica() { a.runOnUiThread(() -> a.auto.rubrica.cancella()); }
    @JavascriptInterface public void chiamate(boolean si) { a.chiamate(si); }
    @JavascriptInterface public void radioPronta() { a.runOnUiThread(() -> { if (a.radio.prepara()) a.radioPronta(); }); }
    @JavascriptInterface public void radioSchermata() { a.runOnUiThread(() -> { a.radio.persa(); a.radio.schermata(); }); }
    @JavascriptInterface public void riprendi(boolean si) { a.suono.scelta(si); }
    @JavascriptInterface public void volume(boolean nostro) { a.runOnUiThread(() -> a.volume.nostro(nostro)); }
    /** Colori della palette per cursore del volume e chiamata sopra le altre app, nel formato #rrggbb. */
    @JavascriptInterface public void volumeColori(String ac, String s2, String tx) { a.runOnUiThread(() -> { try { a.coloriSopra(android.graphics.Color.parseColor(ac), android.graphics.Color.parseColor(s2), android.graphics.Color.parseColor(tx)); } catch (Exception ignore) {} }); }
    @JavascriptInterface public void ricollega(boolean si) { a.runOnUiThread(() -> a.ricollega.scelta(si)); }
    /** Siri: vuoto se la richiesta è partita, altrimenti il motivo. */
    @JavascriptInterface public String siri() { return a.siri(); }
    @JavascriptInterface public void siriVolante(boolean si) { a.siriVolante(si); }
    @JavascriptInterface public void provaTasti(boolean si) { a.runOnUiThread(() -> a.provaTasti(si)); }
    @JavascriptInterface public void voce(boolean si, boolean abbassa) { a.voce(si, abbassa); }
    /** Bip degli avvisi: quanti, frequenza, volume 0-100. */
    @JavascriptInterface public void bip(int n, int hz, int volume) { a.bip(n, hz, volume); }
    @JavascriptInterface public void audioNota(String m) { a.nota(m); }
    /** Dov'è l'audio della chiamata: 0 sull'iPhone, 1 in passaggio, 2 in auto, -1 non si sa. */
    @JavascriptInterface public int audioChiamata() { return a.vivavoce.audio(); }
    @JavascriptInterface public int microfono() { return Auto.microfono(); }
    @JavascriptInterface public void microfonoLivello(int n) { a.runOnUiThread(() -> a.microfono(n)); }

    /** ADB interno e comandi arrivati dalla pagina di controllo. */
    @JavascriptInterface public String adb() { return a.adb.stato().toString(); }
    @JavascriptInterface public void adbAccendi(boolean si) { a.runOnUiThread(() -> { if (si) a.adb.accendi(); else a.adb.spegni("dalla radio"); }); }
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
    /** L'elenco costa qualche secondo: arriva con l'evento "elencoApp". */
    @JavascriptInterface public void chiediApp() { new Thread(() -> { try { a.evento("elencoApp", new JSONObject().put("l", a.sistema.app())); } catch (Exception ignore) {} }, "app").start(); }
    @JavascriptInterface public boolean appAzione(String p, String f) { return a.sistema.azione(p, f); }
    @JavascriptInterface public int liberaMemoria() { return a.sistema.libera(); }
    /** Dettagli e comandi di un'app, metodi di scrittura, lingue, satelliti. */
    @JavascriptInterface public String appDettagli(String p) { return a.sistema.dettagli(p).toString(); }
    @JavascriptInterface public void appComando(String p, String f, String x) { a.runOnUiThread(() -> a.sistema.comandoApp(p, f, x)); }
    @JavascriptInterface public String orologio(String fuso, double quando) { return a.sistema.orologio(fuso, (long) quando); }
    @JavascriptInterface public String sopra() { return a.sistema.sopra(); }
    @JavascriptInterface public String lingue() { return a.sistema.lingue().toString(); }
    @JavascriptInterface public String lingua(String c) { return a.sistema.lingua(c); }
    @JavascriptInterface public String tastiera(String id) { return a.sistema.tastiera(id); }
    @JavascriptInterface public String datiRadio() { return a.sistema.radio().toString(); }
    @JavascriptInterface public String satelliti(boolean si) { a.runOnUiThread(() -> a.gps.satelliti(si)); return a.gps.dettagli().toString(); }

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

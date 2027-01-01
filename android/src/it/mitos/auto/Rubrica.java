package it.mitos.auto;

import android.content.Context;
import android.os.Handler;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Contatti del telefono collegato, salvati sulla radio: un file per telefono nella memoria privata dell'app.
 * La radio sa solo scaricare la rubrica intera: quella salvata si vede subito, poi lo scaricamento in sottofondo la aggiorna.
 * Un contatto si toglie solo dopo uno scaricamento finito, mai per uno interrotto.
 * Nomi e numeri non vanno mai nel registro, nella pagina di controllo o nelle copie delle impostazioni.
 */
final class Rubrica {
    interface Eco { void cambiata(int n, boolean salvata); }
    private static final int MASSIMO = 6000;
    private static final ExecutorService DISCO = Executors.newSingleThreadExecutor();
    private final File cartella;
    private final Handler h;
    private final Eco eco;
    private TreeSet<String> viste = vuota(), arrivati = vuota(); // nome\tnumero
    private String mac = "", nome = "", caricata = "";
    private boolean su, scarica, chiesta;
    private final Runnable arrivo = this::arrivo, fine = this::fine;

    Rubrica(Context c, Handler q, Eco e) { cartella = new File(c.getFilesDir(), "rubrica"); h = q; eco = e; }
    private static TreeSet<String> vuota() { return new TreeSet<>(String.CASE_INSENSITIVE_ORDER); }

    // ---------- segnali del Bluetooth ----------

    synchronized void indirizzo(String s) {
        String m = Ricollega.nudo(s);
        if (m.length() != 12 || m.matches("0+") || m.equals(mac)) return;
        mac = m;
        carica();
    }
    synchronized void nome(String s) { if (s == null || s.equals(nome)) return; nome = s; carica(); }
    synchronized void collegato(boolean si) {
        if (su == si) return;
        su = si;
        if (si) { carica(); return; }
        h.removeCallbacks(arrivo);
        h.removeCallbacks(fine);
        viste = vuota();
        arrivati = vuota();
        caricata = "";
        scarica = chiesta = false;
    }
    /** MiToS ha chiesto la rubrica: solo da qui parte uno scaricamento che può anche togliere contatti. */
    synchronized void richiesta() { if (!scarica) chiesta = true; }
    /** 2 scarica, 1 finito. All'ascolto la radio ridice l'ultimo valore: senza una richiesta prima, lo scaricamento può essere già a metà e non conta. */
    synchronized void stato(int n) {
        if (n == 2) { if (chiesta) { chiesta = false; arrivati = vuota(); scarica = true; h.removeCallbacks(fine); } }
        else if (n == 1 && scarica) { scarica = false; h.removeCallbacks(fine); h.postDelayed(fine, 3000); }
        else if (n == 0) interrotta();
    }
    /** Con un'altra app davanti i contatti non si ascoltano: quello che manca non vuol dire cancellato. */
    synchronized void interrotta() { scarica = chiesta = false; h.removeCallbacks(fine); }
    synchronized void contatto(String n, String k) {
        if (arrivati.size() >= MASSIMO) return;
        String v = (n.isEmpty() ? k : n).replace('\t', ' ') + "\t" + k;
        arrivati.add(v);
        viste.add(v);
        h.removeCallbacks(arrivo);
        h.postDelayed(arrivo, 700);
    }

    private void arrivo() { int n; synchronized (this) { salva(); n = viste.size(); } eco.cambiata(n, false); }

    /** Scaricamento completo: valgono solo i contatti arrivati. Se sono meno della metà di quelli noti qualcosa è andato storto e non si toglie nulla. */
    private void fine() {
        int n, prima;
        synchronized (this) {
            prima = viste.size();
            if (!su || arrivati.isEmpty() || arrivati.size() * 2 < prima) { if (prima > 0) Registro.info("Telefono", "Rubrica: arrivati " + arrivati.size() + " contatti su " + prima + ", non tolgo nulla"); return; }
            viste = vuota();
            viste.addAll(arrivati);
            n = viste.size();
            salva();
        }
        Registro.info("Telefono", "Rubrica aggiornata: " + n + " contatti, tolti " + (prima - n));
        if (n != prima) eco.cambiata(n, false);
    }

    // ---------- disco ----------

    private File file(String m) { return new File(cartella, m + ".json"); }
    private static JSONObject leggi(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) Math.min(f.length(), 4_000_000)];
            int o = 0, l;
            while (o < b.length && (l = in.read(b, o, b.length - o)) > 0) o += l;
            return new JSONObject(new String(b, 0, o, "UTF-8"));
        } catch (Exception e) { return null; }
    }
    private void carica() {
        if (!su || mac.isEmpty() || mac.equals(caricata)) return;
        JSONObject o = leggi(file(mac));
        if (o == null) { // l'iPhone può ripresentarsi con un altro indirizzo: se il nome è lo stesso, la rubrica è la sua
            if (nome.isEmpty()) return;
            File[] l = generico(nome) ? null : cartella.listFiles();
            long quando = 0;
            if (l != null) for (File f : l) {
                JSONObject q = f.getName().endsWith(".json") && f.lastModified() > quando ? leggi(f) : null;
                if (q != null && nome.equals(q.optString("nome"))) { o = q; quando = f.lastModified(); }
            }
            if (o != null) Registro.info("Telefono", "Rubrica ereditata da un abbinamento con lo stesso nome");
        }
        // il telefono è cambiato: restano solo i contatti arrivati in questo collegamento
        viste = vuota();
        viste.addAll(arrivati);
        caricata = mac;
        JSONArray a = o == null ? null : o.optJSONArray("contatti");
        if (a == null) return;
        for (int i = 0; i < a.length() && i < MASSIMO; i++) { JSONArray q = a.optJSONArray(i); if (q != null) viste.add(q.optString(0) + "\t" + q.optString(1)); }
        final int n = viste.size();
        Registro.info("Telefono", "Rubrica salvata: " + n + " contatti");
        h.post(() -> eco.cambiata(n, true));
    }
    /** Nomi che hanno in tanti: non bastano a riconoscere un telefono. */
    static boolean generico(String n) { return n.trim().matches("(?i)|iphone( \\(\\d+\\))?|telefono|phone|android|galaxy.*"); }

    private void salva() {
        if (!su || mac.isEmpty() || viste.isEmpty()) return;
        final File f = file(mac);
        final String testo;
        try { testo = new JSONObject().put("nome", nome).put("contatti", elenco()).toString(); } catch (Exception e) { return; }
        DISCO.execute(() -> scrivi(f, testo));
    }
    /** Prima un file a parte, poi il cambio di nome: togliendo corrente a metà resta quello vecchio. */
    static void scrivi(File f, String testo) {
        File t = new File(f.getPath() + ".tmp");
        f.getParentFile().mkdirs();
        try (FileOutputStream o = new FileOutputStream(t)) { o.write(testo.getBytes("UTF-8")); o.getFD().sync(); }
        catch (Exception e) { Registro.avviso("Telefono", "Salvataggio non riuscito: " + e.getClass().getSimpleName()); return; }
        if (!t.renameTo(f)) Registro.avviso("Telefono", "Salvataggio non riuscito");
    }
    static void suDisco(Runnable r) { DISCO.execute(r); }

    /** Abbinamento eliminato: via anche i suoi contatti. */
    void elimina(String indirizzo) { String m = Ricollega.nudo(indirizzo); if (m.length() == 12) DISCO.execute(() -> file(m).delete()); }
    /** Cancella tutto, di ogni telefono. Quello collegato si riscarica con Aggiorna. */
    synchronized void cancella() {
        viste = vuota();
        arrivati = vuota();
        interrotta();
        h.removeCallbacks(arrivo);
        DISCO.execute(() -> { File[] l = cartella.listFiles(); if (l != null) for (File f : l) f.delete(); });
        Registro.info("Telefono", "Contatti salvati cancellati");
        h.post(() -> eco.cambiata(0, true));
    }

    // ---------- lettura ----------

    private JSONArray elenco() {
        JSONArray a = new JSONArray();
        for (String k : viste) a.put(new JSONArray(Arrays.asList(k.split("\t", 2))));
        return a;
    }
    synchronized String json() { return elenco().toString(); }
    /** Nome di un numero, vuoto se non è in rubrica. Si confrontano le ultime nove cifre: il prefisso può mancare. */
    synchronized String di(String numero) {
        String n = coda(numero);
        if (n.length() < 3) return "";
        for (String k : viste) { int i = k.lastIndexOf('\t'); if (coda(k.substring(i + 1)).equals(n)) return k.substring(0, i); }
        return "";
    }
    private static String coda(String s) { String n = s == null ? "" : s.replaceAll("[^0-9]", ""); return n.substring(Math.max(0, n.length() - 9)); }
}

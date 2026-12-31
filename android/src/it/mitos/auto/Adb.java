package it.mitos.auto;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.crypto.Cipher;
import org.json.JSONObject;

/**
 * ADB interno: MiToS si collega al servizio di debug della radio stessa, su 127.0.0.1, con una chiave propria
 * che chi guida approva una volta sullo schermo. Spento di partenza e a ogni riavvio, si spegne dopo 30 minuti.
 */
final class Adb {
    interface Leva { boolean rete(boolean si); }
    interface Esito { void fatto(String testo); }
    static final int PORTA = 5555, MINUTI = 30;
    private static final int CNXN = 0x4e584e43, AUTH = 0x48545541, OPEN = 0x4e45504f, OKAY = 0x59414b4f, WRTE = 0x45545257, CLSE = 0x45534c43;
    private static final int PEZZO = 65536; // anche la lunghezza massima di un comando
    private static final byte[] SHA1 = {0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14};

    private final Context ctx;
    private final Leva leva;
    private final Runnable cambiato;
    private final SharedPreferences pref;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final ExecutorService fila = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "adb"); t.setDaemon(true); return t; });
    private final Runnable basta = () -> spegni("tempo scaduto");
    private volatile Socket filo;
    private DataInputStream in;
    private OutputStream out;
    private int canale;
    /** Il comando in corso: quello che ha già scritto, se la radio l'ha accettato e se è stato fermato a mano. */
    private volatile ByteArrayOutputStream raccolta;
    private volatile boolean partito, fermato;
    private volatile String corso = "";
    private volatile String fase = "spento", testo = "";
    private volatile long fine;

    Adb(Context c, Leva l, Runnable avvisa) { ctx = c.getApplicationContext(); leva = l; cambiato = avvisa; pref = c.getSharedPreferences("adb", 0); }

    boolean autorizzato() { return pref.getBoolean("autorizzato", false); }
    boolean acceso() { return "acceso".equals(fase); }
    private boolean debugUsb() { return Settings.Global.getInt(ctx.getContentResolver(), Settings.Global.ADB_ENABLED, 0) == 1; }
    private boolean scrive() { return ctx.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == android.content.pm.PackageManager.PERMISSION_GRANTED; }

    private void fase(String f, String t) {
        fase = f;
        testo = t;
        Registro.info("ADB", f + (t.isEmpty() ? "" : ": " + t));
        h.post(cambiato);
    }

    JSONObject stato() {
        JSONObject o = new JSONObject();
        try {
            o.put("fase", fase).put("testo", testo).put("autorizzato", autorizzato()).put("corso", corso).put("debugUsb", debugUsb())
                .put("minuti", fine == 0 ? 0 : Math.max(1, Math.round((fine - System.currentTimeMillis()) / 60000.0)));
        } catch (Exception ignore) {}
        return o;
    }

    /** Apre la porta solo per questa accensione, si collega e tiene il conto dei 30 minuti. */
    void accendi() {
        if (!"spento".equals(fase) && !"errore".equals(fase)) return;
        if (!debugUsb()) {
            if (!scrive()) { fase("errore", "Attiva Debug USB nelle Opzioni sviluppatore, solo per la prima approvazione"); return; }
            pref.edit().putBoolean("debugNostro", true).apply();
            Settings.Global.putInt(ctx.getContentResolver(), Settings.Global.ADB_ENABLED, 1);
        }
        fase("accendo", "");
        h.removeCallbacks(basta);
        h.postDelayed(basta, MINUTI * 60000L);
        fine = System.currentTimeMillis() + MINUTI * 60000L;
        fila.execute(() -> {
            try {
                pref.edit().putBoolean("aperta", true).apply();
                if (!risponde() && !leva.rete(true)) throw new IOException("com.syu.ms non risponde");
                collega();
                boolean prima = !autorizzato();
                pref.edit().putBoolean("autorizzato", true).apply();
                String p = ctx.getPackageName();
                if (prima || !scrive() || !Settings.canDrawOverlays(ctx)) esegui("pm grant " + p + " android.permission.WRITE_SECURE_SETTINGS; appops set " + p + " WRITE_SETTINGS allow; appops set " + p + " REQUEST_INSTALL_PACKAGES allow; appops set " + p + " SYSTEM_ALERT_WINDOW allow", 15000);
                fase("acceso", "");
            } catch (Exception e) {
                String m = e.getMessage() == null ? e.toString() : e.getMessage();
                chiudi();
                chiudiPorta();
                fase("errore", m);
            }
        });
    }

    void spegni(String perche) {
        h.removeCallbacks(basta);
        if ("spento".equals(fase)) return;
        fermaComando(); // altrimenti lo spegnimento aspetterebbe un comando senza fine
        fila.execute(() -> { chiudi(); chiudiPorta(); fase("spento", perche); });
    }

    /** MiToS si chiude: la porta va chiusa subito, prima di lasciare com.syu.ms. */
    void chiusura() { if (!"spento".equals(fase)) { chiudi(); chiudiPorta(); fase = "spento"; } h.removeCallbacksAndMessages(null); }
    /** Se MiToS è stato chiuso dal sistema con la porta aperta, si chiude alla ripartenza. */
    void residuo() { if (pref.getBoolean("aperta", false) && "spento".equals(fase)) { Registro.avviso("ADB", "Porta rimasta aperta: la chiudo"); fila.execute(this::chiudiPorta); } }

    private synchronized void chiudiPorta() {
        fine = 0;
        h.removeCallbacks(basta);
        if (leva.rete(false)) pref.edit().putBoolean("aperta", false).apply();
        else Registro.avviso("ADB", "Porta non chiusa: si chiude al riavvio");
        if (pref.getBoolean("debugNostro", false) && scrive()) {
            Settings.Global.putInt(ctx.getContentResolver(), Settings.Global.ADB_ENABLED, 0);
            pref.edit().putBoolean("debugNostro", false).apply();
        }
    }

    /** Dopo una sospensione della radio il timer può essere rimasto indietro: si guarda l'orologio. */
    void controlla() { if (fine != 0 && System.currentTimeMillis() > fine) spegni("tempo scaduto"); }

    /** Esegue un comando e restituisce quello che scrive. Un comando per volta. */
    void comando(String c, int ms, Esito e) {
        fila.execute(() -> {
            String r;
            if (!acceso()) r = "ADB interno spento";
            else try {
                fermato = false;
                corso = c.length() > 200 ? c.substring(0, 200) : c;
                try { r = esegui(c, ms); }
                catch (SocketTimeoutException x) { r = scritto() + "\n(fermato dopo " + ms / 1000 + " secondi)"; chiudi(); collega(); }
                catch (IOException x) {
                    boolean mai = !partito && !fermato;
                    r = scritto() + (fermato ? "\n(fermato a mano)" : "\n(collegamento interrotto durante il comando)");
                    chiudi();
                    collega();
                    if (mai) r = esegui(c, ms); // un comando già partito non si ripete mai da solo
                }
            } catch (Exception x) { chiudi(); r = (partito ? scritto() + "\n" : "") + "Collegamento perso: " + x.getMessage(); fase("errore", "collegamento perso"); }
            corso = "";
            final String f = r;
            h.post(() -> e.fatto(f));
        });
    }

    private String scritto() { ByteArrayOutputStream b = raccolta; try { return b == null ? "" : b.toString("UTF-8"); } catch (IOException e) { return ""; } }

    /** Ferma il comando in corso chiudendo il filo: chi aspettava la risposta si ricollega e passa al successivo. */
    void fermaComando() {
        if (corso.isEmpty()) return;
        fermato = true;
        Socket s = filo;
        try { if (s != null) s.close(); } catch (IOException ignore) {}
    }

    // ---------- protocollo ----------

    private static boolean risponde() {
        try (Socket s = new Socket()) { s.connect(new InetSocketAddress("127.0.0.1", PORTA), 400); return true; } catch (IOException e) { return false; }
    }

    private void collega() throws Exception {
        long limite = System.currentTimeMillis() + 12000;
        while (true) {
            try {
                filo = new Socket();
                filo.connect(new InetSocketAddress("127.0.0.1", PORTA), 1000);
                break;
            } catch (IOException e) {
                chiudi();
                if (System.currentTimeMillis() > limite) throw new IOException("la porta di debug non si apre");
                Thread.sleep(400);
            }
        }
        filo.setTcpNoDelay(true);
        in = new DataInputStream(new java.io.BufferedInputStream(filo.getInputStream()));
        out = filo.getOutputStream();
        KeyPair k = chiavi();
        manda(CNXN, 0x01000000, PEZZO, "host::\0".getBytes("UTF-8"));
        boolean firmato = false;
        filo.setSoTimeout(8000);
        while (true) {
            Pacco p = leggi();
            if (p.c == CNXN) { filo.setSoTimeout(0); return; }
            if (p.c != AUTH || p.a != 1) continue;
            if (!firmato) { firmato = true; manda(AUTH, 2, 0, firma(k.getPrivate(), p.d)); }
            else {
                manda(AUTH, 3, 0, (pubblica((RSAPrivateCrtKey) k.getPrivate()) + " MiToS\0").getBytes("UTF-8"));
                fase("conferma", "Sulla radio: consenti sempre, poi OK");
                filo.setSoTimeout(90000);
                try { while (leggi().c != CNXN); } catch (SocketTimeoutException e) { throw new IOException("chiave non approvata sullo schermo"); }
                filo.setSoTimeout(0);
                return;
            }
        }
    }

    private void chiudi() {
        try { if (filo != null) filo.close(); } catch (IOException ignore) {}
        filo = null;
    }

    private String esegui(String c, int ms) throws IOException {
        if (filo == null) throw new IOException("non collegato");
        int mio = ++canale, suo = 0;
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        raccolta = b;
        partito = false;
        long limite = System.currentTimeMillis() + ms;
        manda(OPEN, mio, 0, ("shell:" + c + "\0").getBytes("UTF-8"));
        while (true) {
            long resta = limite - System.currentTimeMillis();
            if (resta <= 0) throw new SocketTimeoutException();
            filo.setSoTimeout((int) resta);
            Pacco p = leggi();
            if (p.b != mio) continue;
            if (p.c == OKAY) { suo = p.a; partito = true; }
            else if (p.c == WRTE) { suo = p.a; partito = true; if (b.size() < 400000) b.write(p.d); manda(OKAY, mio, suo, new byte[0]); }
            else if (p.c == CLSE) { manda(CLSE, mio, suo, new byte[0]); filo.setSoTimeout(0); return b.toString("UTF-8"); }
        }
    }

    private static final class Pacco { int c, a, b; byte[] d; }

    private void manda(int c, int a, int b, byte[] d) throws IOException {
        int somma = 0;
        for (byte x : d) somma += x & 255;
        ByteBuffer t = ByteBuffer.allocate(24 + d.length).order(ByteOrder.LITTLE_ENDIAN);
        t.putInt(c).putInt(a).putInt(b).putInt(d.length).putInt(somma).putInt(~c).put(d);
        out.write(t.array());
        out.flush();
    }

    private Pacco leggi() throws IOException {
        byte[] t = new byte[24];
        in.readFully(t);
        ByteBuffer x = ByteBuffer.wrap(t).order(ByteOrder.LITTLE_ENDIAN);
        Pacco p = new Pacco();
        p.c = x.getInt(); p.a = x.getInt(); p.b = x.getInt();
        int n = x.getInt();
        x.getInt();
        if (x.getInt() != ~p.c || n < 0 || n > 1 << 20) throw new IOException("risposta non valida");
        p.d = new byte[n];
        in.readFully(p.d);
        return p;
    }

    // ---------- chiave ----------

    private KeyPair chiavi() throws Exception {
        File f = new File(ctx.getFilesDir(), "adb.chiave");
        KeyFactory k = KeyFactory.getInstance("RSA");
        if (f.isFile()) try (DataInputStream i = new DataInputStream(new FileInputStream(f))) {
            byte[] b = new byte[(int) f.length()];
            i.readFully(b);
            PrivateKey p = k.generatePrivate(new PKCS8EncodedKeySpec(b));
            return new KeyPair(null, p);
        }
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair p = g.generateKeyPair();
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(p.getPrivate().getEncoded()); }
        return p;
    }

    private static byte[] firma(PrivateKey k, byte[] gettone) throws Exception {
        Cipher c = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        c.init(Cipher.ENCRYPT_MODE, k);
        c.update(SHA1);
        return c.doFinal(gettone);
    }

    /** Formato della chiave pubblica di Android: lunghezza, -1/n mod 2^32, n, R^2 mod n, esponente; tutto little endian. */
    static String pubblica(RSAPrivateCrtKey k) {
        BigInteger n = k.getModulus(), due32 = BigInteger.ONE.shiftLeft(32);
        ByteBuffer b = ByteBuffer.allocate(4 + 4 + 256 + 256 + 4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(64).putInt(due32.subtract(n.mod(due32).modInverse(due32)).intValue());
        rovescia(b, n);
        rovescia(b, BigInteger.ONE.shiftLeft(4096).mod(n));
        b.putInt(k.getPublicExponent().intValue());
        return Base64.encodeToString(b.array(), Base64.NO_WRAP);
    }
    private static void rovescia(ByteBuffer b, BigInteger x) {
        byte[] t = x.toByteArray();
        for (int i = 0; i < 256; i++) b.put(i < t.length ? t[t.length - 1 - i] : 0);
    }
}

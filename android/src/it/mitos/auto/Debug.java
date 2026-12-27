package it.mitos.auto;

import android.os.Handler;
import android.os.Looper;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pagina di controllo dalla rete locale, in sola lettura. Spenta di partenza, PIN nuovo a ogni accensione,
 * si spegne da sola dopo 30 minuti o dopo 5 PIN sbagliati. Nessuna posizione GPS.
 */
final class Debug {
    interface Dati { JSONObject stato(); }
    static final int PORTA = 8080, MINUTI = 30;
    private final Dati dati;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable basta = () -> ferma("tempo scaduto");
    private ServerSocket server;
    private ExecutorService gente;
    private String pin, gettone, indirizzo;
    private long fine;
    private int errori;

    Debug(Dati d) { dati = d; }

    static String ip() {
        try {
            String altro = null;
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses()))
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) {
                        if (n.getName().startsWith("wlan")) return a.getHostAddress();
                        altro = a.getHostAddress();
                    }
            }
            return altro;
        } catch (Exception e) { return null; }
    }

    synchronized String avvia() {
        if (server != null) return null;
        String ip = ip();
        if (ip == null) return "Nessuna rete Wi-Fi: collega la radio all'hotspot";
        try {
            ServerSocket s = new ServerSocket();
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(InetAddress.getByName(ip), PORTA), 4);
            server = s;
            SecureRandom r = new SecureRandom();
            pin = String.format("%06d", r.nextInt(1000000));
            byte[] b = new byte[18];
            r.nextBytes(b);
            gettone = android.util.Base64.encodeToString(b, android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP);
            errori = 0;
            indirizzo = "http://" + ip + ":" + PORTA;
            fine = System.currentTimeMillis() + MINUTI * 60000L;
            gente = Executors.newFixedThreadPool(3);
            h.postDelayed(basta, MINUTI * 60000L);
            Thread t = new Thread(() -> accogli(s), "debug");
            t.setDaemon(true);
            t.start();
            Registro.info("Debug", "Pagina accesa per " + MINUTI + " minuti");
            return null;
        } catch (Exception e) {
            Registro.errore("Debug", "Pagina non accesa", e);
            ferma("errore");
            return "Non avviata: " + e.getMessage();
        }
    }

    synchronized void ferma(String perche) {
        h.removeCallbacks(basta);
        if (server != null) { try { server.close(); } catch (IOException ignore) {} Registro.info("Debug", "Pagina spenta: " + perche); }
        if (gente != null) gente.shutdown();
        server = null; gente = null; pin = gettone = indirizzo = null; fine = 0;
    }

    synchronized JSONObject info() {
        JSONObject o = new JSONObject();
        try {
            o.put("acceso", server != null);
            if (server != null) o.put("indirizzo", indirizzo).put("pin", pin).put("minuti", Math.max(1, Math.round((fine - System.currentTimeMillis()) / 60000.0)));
        } catch (Exception ignore) {}
        return o;
    }

    private void accogli(ServerSocket s) {
        while (!s.isClosed()) {
            try {
                Socket c = s.accept();
                ExecutorService g;
                synchronized (this) { g = gente; }
                if (g == null) { c.close(); return; }
                g.execute(() -> servi(c));
            } catch (IOException e) { if (s.isClosed()) return; }
            catch (java.util.concurrent.RejectedExecutionException e) { return; }
        }
    }

    private static String riga(InputStream in) throws IOException {
        StringBuilder b = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0 && c != '\n') { if (c != '\r') b.append((char) c); if (b.length() > 4096) throw new IOException("riga lunga"); }
        return b.toString();
    }

    private void servi(Socket c) {
        try (Socket k = c) {
            k.setSoTimeout(8000);
            InputStream in = new BufferedInputStream(k.getInputStream());
            String[] r = riga(in).split(" ");
            if (r.length < 2) return;
            int len = 0;
            String cookie = "", x;
            for (int i = 0; i < 60 && !(x = riga(in)).isEmpty(); i++) {
                String m = x.toLowerCase(java.util.Locale.ROOT);
                if (m.startsWith("content-length:")) try { len = Integer.parseInt(m.substring(15).trim()); } catch (NumberFormatException ignore) {}
                if (m.startsWith("cookie:")) cookie = x.substring(7);
            }
            OutputStream out = k.getOutputStream();
            String ok, giusto;
            synchronized (this) { ok = gettone; giusto = pin; }
            if (ok == null) return;
            String via = r[1].split("\\?")[0];
            if (r[0].equals("POST") && via.equals("/entra")) {
                StringBuilder b = new StringBuilder();
                for (int i = 0; i < Math.min(len, 200); i++) { int q = in.read(); if (q < 0) break; b.append((char) q); }
                String dato = b.toString().replaceAll("[^0-9]", "");
                if (uguali(dato, giusto)) { manda(out, "303 See Other", "text/plain", "", "Set-Cookie: s=" + ok + "; HttpOnly; SameSite=Strict; Path=/\r\nLocation: /\r\n"); return; }
                boolean troppi;
                synchronized (this) { troppi = ++errori >= 5; }
                Registro.avviso("Debug", "PIN sbagliato");
                Thread.sleep(700);
                manda(out, "403 Forbidden", "text/html", porta(troppi ? "Troppi tentativi: pagina spenta. Riaccendila dalla radio." : "PIN sbagliato"), "");
                if (troppi) h.post(() -> ferma("troppi PIN sbagliati"));
                return;
            }
            if (!r[0].equals("GET")) { manda(out, "405 Method Not Allowed", "text/plain", "Sola lettura", ""); return; }
            boolean dentro = false;
            for (String q : cookie.split(";")) if (q.trim().startsWith("s=") && uguali(q.trim().substring(2), ok)) dentro = true;
            if (!dentro) { manda(out, via.equals("/") ? "200 OK" : "403 Forbidden", "text/html", porta(""), ""); return; }
            switch (via) {
                case "/": manda(out, "200 OK", "text/html", PAGINA, ""); break;
                case "/stato": manda(out, "200 OK", "application/json", stato(150).toString(), ""); break;
                case "/rapporto": manda(out, "200 OK", "text/plain", rapporto(), "Content-Disposition: attachment; filename=\"mitos-rapporto.txt\"\r\n"); break;
                default: manda(out, "404 Not Found", "text/plain", "Non trovato", "");
            }
        } catch (Exception e) {
            android.util.Log.d("MiToS", "debug: " + e);
        }
    }

    private static boolean uguali(String a, String b) {
        return a != null && b != null && java.security.MessageDigest.isEqual(a.getBytes(), b.getBytes());
    }

    private static void manda(OutputStream o, String stato, String tipo, String corpo, String altre) throws IOException {
        byte[] b = corpo.getBytes("UTF-8");
        o.write(("HTTP/1.1 " + stato + "\r\nContent-Type: " + tipo + "; charset=utf-8\r\nContent-Length: " + b.length
            + "\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n" + altre + "\r\n").getBytes("UTF-8"));
        o.write(b);
        o.flush();
    }

    private JSONObject stato(int righe) throws Exception {
        return dati.stato().put("registro", new JSONArray(Registro.ultime(righe)));
    }

    private String rapporto() throws Exception {
        JSONObject s = dati.stato();
        StringBuilder b = new StringBuilder("MiToS, rapporto\n\n").append(s.toString(1).replace("\\/", "/")).append("\n\nREGISTRO\n");
        for (String r : Registro.ultime(1500)) b.append(r).append('\n');
        return b.toString();
    }

    private static final String TESTA = "<!doctype html><html lang=it><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><title>MiToS</title><style>"
        + "body{font:16px/1.5 system-ui,sans-serif;background:#0c0c0d;color:#f3f0ea;margin:0;padding:20px;max-width:900px}h1{font-size:22px;font-weight:500;margin:0 0 16px}h2{font-size:17px;font-weight:500;margin:24px 0 8px}"
        + "input,button,a.b{font:inherit;padding:12px 16px;border-radius:12px;border:1px solid #444;background:#202023;color:#fff;text-decoration:none;display:inline-block}button,a.b{background:#c1121f;border-color:#c1121f}"
        + "table{border-collapse:collapse;width:100%}td{padding:6px 0;border-bottom:1px solid #ffffff1c;vertical-align:top}td+td{text-align:right}pre{white-space:pre-wrap;overflow-wrap:anywhere;font:13px/1.45 ui-monospace,monospace;color:#c9c5bf}p{color:#c9c5bf}</style>";

    private static String porta(String err) {
        return TESTA + "<h1>MiToS</h1><p>Scrivi il PIN mostrato sulla radio.</p><form method=post action=/entra><input name=pin inputmode=numeric autocomplete=off maxlength=6 aria-label=PIN> <button>Entra</button></form><p role=alert>" + err + "</p></html>";
    }

    private static final String PAGINA = TESTA + "<h1>MiToS, controllo</h1><p><a class=b href=/rapporto>Scarica il rapporto</a></p><div id=t></div><h2>Segnali auto</h2><div id=v></div><h2>Registro</h2><pre id=l></pre><script>"
        + "const $=i=>document.getElementById(i),e=s=>String(s).replace(/[&<>]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;'}[c])),T=r=>'<table>'+r.map(q=>'<tr><td>'+e(q[0])+'<td>'+e(q[1])).join('')+'</table>';"
        + "async function g(){try{const r=await fetch('/stato');if(!r.ok)return location.reload();const d=await r.json();$('t').innerHTML=T(Object.entries(d.sistema));$('v').innerHTML='<p>'+e(d.auto.stato)+'</p>'+T(Object.entries(d.auto.valori).map(q=>[q[0],q[1].join(', ')]));$('l').textContent=d.registro.slice().reverse().join('\\n')}catch(x){$('t').innerHTML='<p>Pagina spenta o radio non raggiungibile</p>'}}"
        + "g();setInterval(g,3000)</script></html>";
}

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
 * Pagina di controllo dalla rete locale. Legge tutto e chiede solo le azioni di Comandi. Spenta di partenza, PIN nuovo a ogni accensione,
 * si spegne da sola dopo 30 minuti o dopo 5 PIN sbagliati. Nessuna posizione GPS.
 */
final class Debug {
    interface Dati { JSONObject stato(); }
    /** Azioni della pagina: ADB interno e comandi di prova. Risponde null se accettata, altrimenti il motivo. */
    interface Azioni { JSONObject stato(int visto); String fai(String azione, String testo); String rapporto(); byte[] foto(); }
    static final int PORTA = 8080, MINUTI = 30;
    private final Dati dati;
    private final Azioni azioni;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable basta = () -> ferma("tempo scaduto");
    private ServerSocket server;
    private ExecutorService gente;
    private String pin, gettone, indirizzo;
    private long fine;
    private int errori;

    Debug(Dati d, Azioni a) { dati = d; azioni = a; }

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
            boolean dentro = false;
            for (String q : cookie.split(";")) if (q.trim().startsWith("s=") && uguali(q.trim().substring(2), ok)) dentro = true;
            if (!dentro) { manda(out, via.equals("/") ? "200 OK" : "403 Forbidden", "text/html", porta(""), ""); return; }
            if (r[0].equals("POST") && via.equals("/azione")) {
                java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                for (int i = 0; i < Math.min(len, 200000); i++) { int q = in.read(); if (q < 0) break; b.write(q); }
                String fai = "", testo = "";
                for (String q : b.toString("UTF-8").split("&")) {
                    if (q.startsWith("fai=")) fai = java.net.URLDecoder.decode(q.substring(4), "UTF-8");
                    if (q.startsWith("testo=")) testo = java.net.URLDecoder.decode(q.substring(6), "UTF-8");
                }
                String no = azioni.fai(fai, testo);
                manda(out, no == null ? "200 OK" : "409 Conflict", "text/plain", no == null ? "" : no, "");
                return;
            }
            if (!r[0].equals("GET")) { manda(out, "405 Method Not Allowed", "text/plain", "Non ammesso", ""); return; }
            switch (via) {
                case "/": manda(out, "200 OK", "text/html", PAGINA, ""); break;
                case "/stato": {
                    int visto = -1;
                    try { visto = Integer.parseInt(r[1].replaceFirst("^.*[?&]visto=(\\d{1,9}).*$", "$1")); } catch (NumberFormatException ignore) {}
                    manda(out, "200 OK", "application/json", stato(150, visto).toString(), "");
                    break;
                }
                case "/rapporto": manda(out, "200 OK", "text/plain", rapporto(), "Content-Disposition: attachment; filename=\"mitos-rapporto.txt\"\r\n"); break;
                case "/schermata": {
                    byte[] f = azioni.foto();
                    if (f == null) manda(out, "404 Not Found", "text/plain", "Non trovata", "");
                    else manda(out, "200 OK", "image/png", f, "");
                    break;
                }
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
        manda(o, stato, tipo + "; charset=utf-8", corpo.getBytes("UTF-8"), altre);
    }
    private static void manda(OutputStream o, String stato, String tipo, byte[] b, String altre) throws IOException {
        o.write(("HTTP/1.1 " + stato + "\r\nContent-Type: " + tipo + "\r\nContent-Length: " + b.length
            + "\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n" + altre + "\r\n").getBytes("UTF-8"));
        o.write(b);
        o.flush();
    }

    private JSONObject stato(int righe, int visto) throws Exception {
        return dati.stato().put("registro", new JSONArray(Registro.ultime(righe))).put("adb", azioni.stato(visto));
    }

    private String rapporto() throws Exception {
        JSONObject s = dati.stato();
        StringBuilder b = new StringBuilder("MiToS, rapporto\n\n").append(s.toString(1).replace("\\/", "/")).append("\n\nREGISTRO\n");
        for (String r : Registro.ultime(1500)) b.append(r).append('\n');
        b.append(azioni.rapporto());
        return b.toString();
    }

    private static final String TESTA = "<!doctype html><html lang=it><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><title>MiToS</title><style>"
        + "body{font:16px/1.5 system-ui,sans-serif;background:#0c0c0d;color:#f3f0ea;margin:0;padding:20px;max-width:900px}h1{font-size:22px;font-weight:500;margin:0 0 16px}h2{font-size:17px;font-weight:500;margin:24px 0 8px}"
        + "input,button,a.b{font:inherit;padding:12px 16px;border-radius:12px;border:1px solid #444;background:#202023;color:#fff;text-decoration:none;display:inline-block}button,a.b{background:#c1121f;border-color:#c1121f}"
        + "table{border-collapse:collapse;width:100%}td{padding:6px 0;border-bottom:1px solid #ffffff1c;vertical-align:top}td+td{text-align:right}pre{white-space:pre-wrap;overflow-wrap:anywhere;font:13px/1.45 ui-monospace,monospace;color:#c9c5bf}p{color:#c9c5bf}</style>";

    private static String porta(String err) {
        return TESTA + "<h1>MiToS</h1><p>Scrivi il PIN mostrato sulla radio.</p><form method=post action=/entra><input name=pin inputmode=numeric autocomplete=off maxlength=6 aria-label=PIN> <button>Entra</button></form><p role=alert>" + err + "</p></html>";
    }

    private static final String PAGINA = TESTA + "<style>.g{display:flex;flex-wrap:wrap;gap:8px}.g button{background:#202023;border-color:#444}.g button:disabled{opacity:.45}#c{width:100%;box-sizing:border-box;margin:8px 0;font:15px ui-monospace,monospace}details{border-bottom:1px solid #ffffff1c;padding:8px 0}summary{padding:6px 0;cursor:pointer}</style>"
        + "<h1>MiToS, controllo</h1><p><a class=b href=/rapporto>Scarica il rapporto</a></p>"
        + "<h2>ADB interno</h2><p id=as></p><p><button id=ab></button></p><div class=g id=ap></div><form id=af><input id=c autocomplete=off autocapitalize=off autocorrect=off spellcheck=false placeholder='Comando libero, parte subito' aria-label='Comando libero'><button>Invia</button></form><p id=ac hidden><span></span> <button>Ferma</button></p><p id=ae role=alert></p><div id=ar></div>"
        + "<h2>Stato</h2><div id=t></div><h2>Segnali auto</h2><div id=v></div><h2>Registro</h2><pre id=l></pre><script>"
        + "const $=i=>document.getElementById(i),e=s=>String(s).replace(/[&<>]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;'}[c])),T=r=>'<table>'+r.map(q=>'<tr><td>'+e(q[0])+'<td>'+e(q[1])).join('')+'</table>';let on=false,vr=-1;"
        + "async function fai(f,t){$('ae').textContent='';try{const r=await fetch('/azione',{method:'POST',body:'fai='+encodeURIComponent(f)+'&testo='+encodeURIComponent(t||'')});if(!r.ok)$('ae').textContent=await r.text()}catch(x){$('ae').textContent='Radio non raggiungibile'}g()}"
        + "$('ac').lastChild.onclick=()=>fai('ferma');$('ab').onclick=()=>fai(on?'spegni':'accendi');$('af').onsubmit=q=>{q.preventDefault();const t=$('c').value.trim();if(t)fai('libero',t)};$('ap').onclick=q=>{const b=q.target.closest('button');if(b)fai('pronto',b.dataset.k)};"
        + "function A(a){on=a.fase!=='spento'&&a.fase!=='errore';$('as').textContent={spento:'Spento',accendo:'In accensione',conferma:'Da approvare sullo schermo della radio',acceso:'Acceso, si spegne tra '+a.minuti+' min',errore:'Non riuscito: '+a.testo}[a.fase]||a.fase;$('ab').textContent=on?'Spegni':'Accendi';if(!$('ap').children.length)$('ap').innerHTML=a.pronti.map(q=>'<button data-k='+q[0]+'>'+e(q[1])+'</button>').join('');for(const b of $('ap').children)b.disabled=a.fase!=='acceso';$('ac').hidden=!a.corso;$('ac').firstChild.textContent='In corso: '+a.corso;"
        + "if(a.esiti&&a.esiti.length){vr=a.esiti[0].n;const op=new Set([...document.querySelectorAll('#ar details[open]')].map(d=>d.dataset.n));$('ar').innerHTML=a.esiti.map((q,i)=>'<details data-n='+q.n+(op.has(String(q.n))||!i?' open':'')+'><summary>'+e(q.ora+'  '+q.nome)+'</summary><pre>'+e(q.testo)+'</pre>'+(q.foto?'<a href=/schermata target=_blank><img src=/schermata?'+q.n+' style=max-width:100%></a>':'')+'</details>').join('')}}"
        + "async function g(){try{const r=await fetch('/stato?visto='+vr);if(!r.ok)return location.reload();const d=await r.json();A(d.adb);$('t').innerHTML=T(Object.entries(d.sistema));$('v').innerHTML='<p>'+e(d.auto.stato)+'</p>'+T(Object.entries(d.auto.valori).map(q=>[q[0],q[1].join(', ')]));$('l').textContent=d.registro.slice().reverse().join('\\n')}catch(x){$('t').innerHTML='<p>Pagina spenta o radio non raggiungibile</p>'}}"
        + "g();setInterval(g,3000)</script></html>";
}

package it.mitos.auto;

import android.os.Environment;
import android.webkit.WebResourceResponse;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** File della memoria interna e delle chiavette: elenco, immagini e video per la pagina. Nomi e percorsi non finiscono nel registro. */
final class Archivio {
    private static final int TANTI = 600;
    private final MainActivity a;
    Archivio(MainActivity m) { a = m; }

    private static final Map<String, String> TIPI = new HashMap<>();
    static {
        for (String s : new String[] {"mp3 audio/mpeg", "m4a audio/mp4", "aac audio/aac", "flac audio/flac", "ogg audio/ogg", "oga audio/ogg", "opus audio/ogg", "wav audio/wav", "amr audio/amr", "wma audio/x-ms-wma",
            "mp4 video/mp4", "m4v video/mp4", "webm video/webm", "mkv video/x-matroska", "3gp video/3gpp", "mov video/quicktime", "avi video/x-msvideo", "ts video/mp2t",
            "jpg image/jpeg", "jpeg image/jpeg", "png image/png", "webp image/webp", "gif image/gif", "bmp image/bmp",
            "apk application/vnd.android.package-archive"}) TIPI.put(s.split(" ")[0], s.split(" ")[1]);
    }
    static String tipo(String n) { String t = TIPI.get(n.substring(n.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT)); return t == null ? "" : t; }

    private static List<File> radici() {
        List<File> l = new ArrayList<>();
        l.add(Environment.getExternalStorageDirectory());
        File[] v = new File("/storage").listFiles();
        if (v != null) for (File f : v) if (!f.getName().equals("emulated") && !f.getName().equals("self") && f.getTotalSpace() > 0 && f.canRead()) l.add(f);
        return l;
    }

    /** Solo dentro la memoria interna e le chiavette, anche con collegamenti e puntini nel percorso. */
    static File lecito(String p) throws IOException {
        File f = new File(p).getCanonicalFile();
        for (File r : radici()) { String q = r.getCanonicalPath(); if (f.getPath().equals(q) || f.getPath().startsWith(q + "/")) return f; }
        throw new IOException("Percorso fuori dalle memorie");
    }

    JSONObject elenco(String p) {
        JSONObject o = new JSONObject();
        JSONArray v = new JSONArray();
        try {
            if (p == null || p.isEmpty()) {
                List<File> l = radici();
                for (int i = 0; i < l.size(); i++) v.put(new JSONObject().put("n", i == 0 ? "Memoria interna" : "Chiavetta " + l.get(i).getName()).put("p", l.get(i).getPath()).put("d", true).put("libero", l.get(i).getUsableSpace()).put("totale", l.get(i).getTotalSpace()));
                return o.put("p", "").put("voci", v);
            }
            File f = lecito(p);
            File[] l = f.listFiles();
            if (l == null) return o.put("p", p).put("errore", "Cartella non leggibile").put("voci", v);
            Arrays.sort(l, (x, y) -> x.isDirectory() != y.isDirectory() ? x.isDirectory() ? -1 : 1 : x.getName().compareToIgnoreCase(y.getName()));
            int n = 0;
            for (File x : l) {
                if (x.getName().startsWith(".")) continue;
                if (n++ >= TANTI) { o.put("tagliato", true); break; }
                String t = x.isDirectory() ? "" : tipo(x.getName());
                v.put(new JSONObject().put("n", x.getName()).put("p", x.getPath()).put("d", x.isDirectory()).put("b", x.isDirectory() ? 0 : x.length()).put("t", t.isEmpty() ? "" : t.startsWith("application") ? "apk" : t.substring(0, t.indexOf('/'))));
            }
            String su = "";
            for (File r : radici()) if (!f.getPath().equals(r.getCanonicalPath()) && f.getPath().startsWith(r.getCanonicalPath() + "/")) su = f.getParent();
            return o.put("p", f.getPath()).put("n", f.getName()).put("su", su).put("voci", v);
        } catch (Exception e) {
            Registro.avviso("File", "Elenco: " + e.getClass().getSimpleName());
            try { return o.put("p", "").put("errore", "Cartella non leggibile").put("voci", v); } catch (Exception x) { return o; }
        }
    }

    /** Un file per volta, mai una cartella: la conferma la chiede la pagina. */
    boolean elimina(String p) { try { File f = lecito(p); return f.isFile() && f.delete(); } catch (IOException e) { return false; } }

    /**
     * Immagini e video per la pagina, con le richieste parziali del lettore video.
     * Il motore web in certe versioni salta da sé fino al punto chiesto, in altre no: il flusso vale per entrambe.
     */
    WebResourceResponse servi(String p, Map<String, String> testate) throws IOException {
        File f = lecito("/" + p);
        String t = tipo(f.getName());
        if (!f.isFile() || t.isEmpty() || t.startsWith("application")) throw new java.io.FileNotFoundException("file");
        long n = f.length(), da = 0, fin = n - 1;
        String r = null;
        if (testate != null) for (Map.Entry<String, String> e : testate.entrySet()) if ("range".equalsIgnoreCase(e.getKey())) r = e.getValue();
        Map<String, String> h = new HashMap<>();
        h.put("Cache-Control", "no-store");
        h.put("Accept-Ranges", "bytes");
        if (r != null && r.matches("bytes=\\d+-\\d*")) {
            String[] q = r.substring(6).split("-");
            da = Long.parseLong(q[0]);
            if (q.length > 1) fin = Math.min(fin, Long.parseLong(q[1]));
            if (da >= n) return new WebResourceResponse(t, null, 416, "Range Not Satisfiable", h, new ByteArrayInputStream(new byte[0]));
            h.put("Content-Range", "bytes " + da + "-" + fin + "/" + n);
        }
        h.put("Content-Length", String.valueOf(fin - da + 1));
        boolean parte = h.containsKey("Content-Range");
        return new WebResourceResponse(t, null, parte ? 206 : 200, parte ? "Partial Content" : "OK", h, new Flusso(f, da, fin));
    }

    private static final class Flusso extends InputStream {
        private final RandomAccessFile f;
        private final long da, fin, tutto;
        private long pos = -1; // -1: nessuno ha ancora saltato o letto
        Flusso(File x, long d, long e) throws IOException { f = new RandomAccessFile(x, "r"); da = d; fin = e; tutto = x.length(); }
        @Override public int available() { long q = pos < 0 ? tutto : fin - pos + 1; return (int) Math.max(0, Math.min(Integer.MAX_VALUE, q)); }
        @Override public long skip(long n) { if (n <= 0) return 0; pos = Math.min(tutto, Math.max(0, pos) + n); return n; }
        @Override public int read() throws IOException { byte[] b = new byte[1]; return read(b, 0, 1) < 0 ? -1 : b[0] & 255; }
        @Override public int read(byte[] b, int o, int l) throws IOException {
            if (pos < 0) pos = da;
            if (pos > fin) return -1;
            f.seek(pos);
            int n = f.read(b, o, (int) Math.min(l, fin - pos + 1));
            if (n > 0) pos += n;
            return n;
        }
        @Override public void close() throws IOException { f.close(); }
    }
}

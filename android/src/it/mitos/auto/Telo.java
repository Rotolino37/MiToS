package it.mitos.auto;

import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.provider.Settings;
import android.view.Gravity;
import android.view.PixelCopy;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.TextView;

/**
 * Copre tutto lo schermo mentre un'app della radio si apre e si richiude lì sotto.
 * Con MiToS davanti è la fotografia di quello che c'è già, quindi non si nota nulla; altrimenti un fondo scuro con una scritta.
 * Serve il permesso di coprire lo schermo: senza, non fa niente.
 */
final class Telo {
    private final MainActivity a;
    private final Handler h;
    private final String nome;
    private View telo;
    private int giro;
    private boolean inCorso;
    Telo(MainActivity m, Handler q, String n) { a = m; h = q; nome = n; }

    static boolean permesso(MainActivity m) { return Settings.canDrawOverlays(m); }
    boolean steso() { return telo != null; }

    /** Stende il telo e poi esegue. Se la fotografia non arriva entro l'attesa si usa il fondo scuro. */
    void stendi(boolean foto, String scritta, long attesa, Runnable poi) {
        if (telo != null || inCorso || !permesso(a)) { poi.run(); return; }
        inCorso = true;
        final int mio = ++giro;
        final boolean[] fatto = {false};
        final Runnable senza = () -> chiudi(mio, fatto, null, scritta, poi);
        if (!foto) { senza.run(); return; }
        h.postDelayed(senza, attesa);
        try {
            View v = a.getWindow().getDecorView();
            Bitmap b = Bitmap.createBitmap(Math.max(1, v.getWidth()), Math.max(1, v.getHeight()), Bitmap.Config.RGB_565);
            PixelCopy.request(a.getWindow(), b, r -> { h.removeCallbacks(senza); chiudi(mio, fatto, r == PixelCopy.SUCCESS ? b : null, scritta, poi); }, h);
        } catch (Exception e) { h.removeCallbacks(senza); senza.run(); }
    }
    private void chiudi(int mio, boolean[] fatto, Bitmap b, String scritta, Runnable poi) {
        if (fatto[0]) return;
        fatto[0] = true;
        if (mio == giro) { inCorso = false; metti(b, scritta); } // tolto nel frattempo: non si rimette
        poi.run();
    }

    private void metti(Bitmap b, String scritta) {
        View v;
        if (b != null) {
            ImageView i = new ImageView(a);
            i.setScaleType(ImageView.ScaleType.FIT_XY);
            i.setImageBitmap(b);
            v = i;
        } else {
            TextView t = new TextView(a);
            t.setText(scritta);
            t.setTextColor(0xfff3f0ea);
            t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 34);
            t.setGravity(Gravity.CENTER);
            v = t;
        }
        v.setBackgroundColor(0xff0e0e10);
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(-1, -1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.OPAQUE);
        p.windowAnimations = 0;
        try { a.getSystemService(WindowManager.class).addView(v, p); telo = v; } catch (Exception e) { Registro.avviso(nome, "Telo: " + e); }
    }

    void togli() {
        giro++;
        inCorso = false;
        if (telo == null) return;
        try { a.getSystemService(WindowManager.class).removeViewImmediate(telo); } catch (Exception ignore) {}
        telo = null;
    }
}

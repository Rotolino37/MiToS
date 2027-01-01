package it.mitos.auto;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

/**
 * Chiamata Bluetooth con un'altra app davanti: un riquadro in alto con nome, Rispondi e Riaggancia. Con MiToS davanti la disegna la pagina.
 * Serve il permesso di coprire lo schermo: senza, resta la finestra originale di com.syu.ms.
 * Nomi e numeri solo sullo schermo, mai nel registro.
 */
final class Chiamata {
    interface Mano { boolean comando(int c); void apri(); void fallita(); }
    private static final int USCITA = 3, ARRIVO = 4, LINEA = 5, RISPONDI = 9, RIAGGANCIA = 10, RIFIUTA = 11;
    static final int ALTO = 116;
    private final MainActivity a;
    private final Handler h;
    private final Mano mano;
    private Riquadro vista;
    private int stato, accento = 0xffc1121f, fondo = 0xff202023, testo = 0xfff3f0ea;
    private boolean nostra;
    private String chi = "", numero = "";
    private long da;
    private final Runnable giro = new Runnable() { @Override public void run() { if (vista == null) return; vista.invalidate(); h.postDelayed(this, 1000); } };

    Chiamata(MainActivity m, Handler q, Mano c) { a = m; h = q; mano = c; }

    void nostra(boolean si) { nostra = si; aggiorna(); }
    void colori(int ac, int s2, int tx) { accento = ac; fondo = s2; testo = tx; if (vista != null) vista.invalidate(); }
    /** Vero se con un'altra app davanti la chiamata la mostra MiToS: solo allora si toglie la finestra originale. */
    boolean puo() { return nostra && Telo.permesso(a); }
    boolean visibile() { return vista != null; }

    void chi(String nome, String num) { chi = nome == null ? "" : nome; numero = num == null ? "" : num; if (vista != null) vista.invalidate(); }
    void stato(int n) {
        if (n == LINEA && stato != LINEA) da = SystemClock.elapsedRealtime();
        stato = n;
        if (!corso()) chi = numero = "";
        aggiorna();
    }
    private boolean corso() { return stato == USCITA || stato == ARRIVO || stato == LINEA; }

    void aggiorna() {
        if (!corso() || a.davanti() || !puo()) { togli(); return; }
        if (vista != null) { vista.invalidate(); return; }
        android.graphics.Point schermo = new android.graphics.Point();
        a.getSystemService(WindowManager.class).getDefaultDisplay().getSize(schermo);
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(Math.min(880, schermo.x), ALTO, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        p.y = 12;
        p.windowAnimations = 0;
        p.setTitle("MiToS chiamata");
        Riquadro v = new Riquadro();
        try {
            a.getSystemService(WindowManager.class).addView(v, p);
            vista = v;
            h.removeCallbacks(giro);
            h.postDelayed(giro, 1000);
            Registro.info("Telefono", "Chiamata mostrata sopra l'app");
        } catch (Exception e) { Registro.avviso("Telefono", "Riquadro della chiamata: " + e); mano.fallita(); }
    }

    void togli() {
        h.removeCallbacks(giro);
        if (vista == null) return;
        try { a.getSystemService(WindowManager.class).removeViewImmediate(vista); } catch (Exception ignore) {}
        vista = null;
    }

    private final class Riquadro extends View {
        private static final int TASTO = 176, ALTEZZA = 84, BORDO = 16;
        private final TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private int premuto = -1;
        Riquadro() { super(a); setContentDescription("Chiamata"); }

        private int tasto(float x) { int n = getWidth(); return x > n - BORDO - TASTO ? 0 : stato == ARRIVO && x > n - 2 * BORDO - 2 * TASTO ? 1 : 2; } // 0 destra, 1 sinistra, 2 il resto
        private void tasto(Canvas c, int posto, String t, int colore) {
            float x = getWidth() - (BORDO + TASTO) * (posto + 1);
            p.setColor(premuto == posto ? colore & 0xffffff | 0xb0000000 : colore);
            r.set(x, BORDO, x + TASTO, BORDO + ALTEZZA);
            c.drawRoundRect(r, 24, 24, p);
            p.setColor(0xffffffff);
            p.setTextSize(24);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(t, x + TASTO / 2f, BORDO + ALTEZZA / 2f + 9, p);
        }
        @Override protected void onDraw(Canvas c) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(fondo);
            r.set(0, 0, getWidth(), getHeight());
            c.drawRoundRect(r, 32, 32, p);
            boolean arrivo = stato == ARRIVO;
            // Rispondi sta sempre a destra; in linea lo stesso posto è di Riaggancia
            if (arrivo) { tasto(c, 0, "Rispondi", 0xff2e7d52); tasto(c, 1, "Rifiuta", 0xffc1121f); } else tasto(c, 0, "Riaggancia", 0xffc1121f);
            String n = chi;
            if (n.isEmpty() || n.equals(numero)) n = a.auto.rubrica.di(numero);
            if (n.isEmpty()) n = numero.isEmpty() ? "Numero sconosciuto" : numero;
            long s = (SystemClock.elapsedRealtime() - da) / 1000;
            float largo = getWidth() - (BORDO + TASTO) * (arrivo ? 2 : 1) - 56;
            p.setTextAlign(Paint.Align.LEFT);
            p.setColor(testo);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextSize(32);
            c.drawText(TextUtils.ellipsize(n, p, largo, TextUtils.TruncateAt.END).toString(), 32, 54, p);
            p.setTypeface(Typeface.DEFAULT);
            p.setTextSize(22);
            p.setColor(testo & 0xffffff | 0xb0000000);
            c.drawText(arrivo ? "Chiamata in arrivo" : stato == USCITA ? "Chiamata in uscita" : "In linea " + s / 60 + ":" + (s % 60 < 10 ? "0" : "") + s % 60, 32, 88, p);
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            int az = e.getActionMasked(), t = tasto(e.getX());
            if (az == MotionEvent.ACTION_DOWN) premuto = t;
            else if (az == MotionEvent.ACTION_UP) {
                boolean suo = t == premuto;
                premuto = -1;
                if (suo) { if (t == 2) mano.apri(); else mano.comando(stato != ARRIVO ? RIAGGANCIA : t == 0 ? RISPONDI : RIFIUTA); }
            } else if (az == MotionEvent.ACTION_CANCEL) premuto = -1;
            invalidate();
            return true;
        }
    }
}

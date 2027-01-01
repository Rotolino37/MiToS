package it.mitos.auto;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

/**
 * Cursore del volume sopra CarPlay e le altre app. Con MiToS davanti lo disegna la pagina, qui non compare nulla.
 * Serve il permesso di coprire lo schermo: senza, resta la finestra originale di com.syu.ms.
 * I cambi di sorgente e l'accensione fanno variare il volume da soli: in quei momenti il valore si aggiorna in silenzio.
 */
final class Volume {
    interface Mano { boolean comando(int n); }
    private static final int LARGO = 640, ALTO = 88, DURA = 2500;
    private final MainActivity a;
    private final Handler h;
    private final Mano mano;
    private Cursore vista;
    private boolean nostro = true, muto, trascina;
    private int valore = -1, massimo = 36, accento = 0xffc1121f, fondo = 0xff202023, testo = 0xfff3f0ea;
    private long zittoFino, nascosta;
    private final Runnable nascondi = this::nascondi;
    private final Runnable togli = this::togli, annota = () -> Registro.info("Audio", "Volume " + valore + (muto ? ", muto" : ""));
    private final Runnable mostra = () -> { if (SystemClock.elapsedRealtime() >= zittoFino) mostra(); };

    Volume(MainActivity m, Handler q, Mano c) { a = m; h = q; mano = c; }

    void nostro(boolean si) { nostro = si; if (!si) togli(); }
    void colori(int ac, int s2, int tx) { accento = ac; fondo = s2; testo = tx; if (vista != null) vista.invalidate(); }

    private void nascondi() {
        if (!nostro || !a.davanti() && !Telo.permesso(a)) return;
        nascosta = SystemClock.elapsedRealtime();
        mano.comando(-7);
    }

    /** Il volume cambia da solo per un po': niente cursore. */
    void zitto(long ms) { zittoFino = Math.max(zittoFino, SystemClock.elapsedRealtime() + ms); h.removeCallbacks(mostra); }

    void segnale(int c, int n) {
        if (c == 25) { // finestra originale: con la nostra non serve
            if (n == 1 && nostro && (a.davanti() || Telo.permesso(a))) { nascondi.run(); if (!a.davanti()) chiedi(); }
            return;
        }
        if (c != 2 && c != 3) return;
        if (valore >= 0) { // non sempre la finestra originale avvisa di essersi aperta: si chiude a ogni variazione, e di nuovo appena dopo
            h.removeCallbacks(nascondi);
            if (SystemClock.elapsedRealtime() - nascosta > 200) nascondi.run();
            h.postDelayed(nascondi, 250);
        }
        boolean primo = valore < 0, uguale = c == 2 ? n == valore : (n == 1) == muto;
        if (c == 2) { valore = n; massimo = Math.max(massimo, n); } else muto = n == 1;
        if (uguale) return;
        h.removeCallbacks(annota);
        h.postDelayed(annota, 800);
        if (vista != null) vista.invalidate();
        if (!primo && !a.davanti() && !trascina) chiedi();
    }

    /** Il cambio di sorgente può arrivare un attimo dopo quello del volume: si aspetta prima di mostrare. */
    private void chiedi() {
        if (vista != null) { mostra(); return; }
        h.removeCallbacks(mostra);
        h.postDelayed(mostra, 250);
    }

    private void mostra() {
        if (!nostro || valore < 0 || a.davanti() || !Telo.permesso(a)) return;
        h.removeCallbacks(togli);
        h.postDelayed(togli, DURA);
        if (vista != null) return;
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(LARGO, ALTO, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        p.y = a.chiamata.visibile() ? 24 + Chiamata.ALTO : 12;
        p.windowAnimations = 0;
        p.setTitle("MiToS volume");
        Cursore v = new Cursore();
        try { a.getSystemService(WindowManager.class).addView(v, p); vista = v; Registro.info("Audio", "Cursore del volume sopra l'app"); }
        catch (Exception e) { Registro.avviso("Audio", "Cursore del volume: " + e); }
    }

    void togli() {
        h.removeCallbacks(togli);
        h.removeCallbacks(mostra);
        trascina = false;
        if (vista == null) return;
        try { a.getSystemService(WindowManager.class).removeViewImmediate(vista); } catch (Exception ignore) {}
        vista = null;
    }

    private final class Cursore extends View {
        private static final int DA = 104, FINO = 536;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private long inviato;
        private boolean suMuto;
        private final Runnable invia = () -> { inviato = SystemClock.elapsedRealtime(); mano.comando(valore); };
        Cursore() { super(a); setContentDescription("Volume"); }

        private void barra(Canvas c, float fino, int colore) { p.setColor(colore); r.set(DA, 39, fino, 49); c.drawRoundRect(r, 5, 5, p); }
        @Override protected void onDraw(Canvas c) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(fondo);
            r.set(0, 0, getWidth(), getHeight());
            c.drawRoundRect(r, 44, 44, p);
            barra(c, FINO, testo & 0xffffff | 0x22000000);
            if (valore > 0) barra(c, DA + (FINO - DA) * Math.min(1f, valore / (float) massimo), muto ? 0xff8a8680 : accento);
            // altoparlante
            p.setColor(testo);
            android.graphics.Path s = new android.graphics.Path();
            s.moveTo(32, 38); s.lineTo(40, 38); s.lineTo(51, 28); s.lineTo(51, 60); s.lineTo(40, 50); s.lineTo(32, 50); s.close();
            c.drawPath(s, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(3);
            if (muto) { c.drawLine(58, 38, 70, 50, p); c.drawLine(70, 38, 58, 50, p); }
            else { r.set(46, 34, 64, 54); c.drawArc(r, -50, 100, false, p); r.set(42, 27, 72, 61); c.drawArc(r, -50, 100, false, p); }
            p.setStyle(Paint.Style.FILL);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextSize(muto ? 24 : 28);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText(muto ? "Muto" : String.valueOf(valore), 588, 54, p);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            int az = e.getActionMasked();
            if (az == MotionEvent.ACTION_DOWN) suMuto = e.getX() < 84;
            if (suMuto) { if (az == MotionEvent.ACTION_UP) mano.comando(-5); mostra(); return true; }
            trascina = az == MotionEvent.ACTION_DOWN || az == MotionEvent.ACTION_MOVE;
            int n = Math.round(Math.max(0, Math.min(1, (e.getX() - DA) / (FINO - DA))) * massimo);
            if (az != MotionEvent.ACTION_CANCEL && n != valore) {
                valore = n;
                invalidate();
                h.removeCallbacks(invia);
                h.postDelayed(invia, Math.max(0, 60 - (SystemClock.elapsedRealtime() - inviato)));
            }
            mostra();
            return true;
        }
    }
}

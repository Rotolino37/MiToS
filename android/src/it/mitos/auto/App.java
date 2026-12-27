package it.mitos.auto;

import android.app.Application;
import android.content.ContentResolver;

public class App extends Application {
    private ContentResolver fornitori;

    /** Il motore web passa da qui: niente font di Google Play Services (vedi Fornitori). */
    @Override public synchronized ContentResolver getContentResolver() {
        if (fornitori == null) fornitori = Fornitori.crea(getBaseContext(), super.getContentResolver());
        return fornitori;
    }

    @Override public void onCreate() {
        super.onCreate();
        Registro.avvia(this);
        final Thread.UncaughtExceptionHandler prima = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            Registro.errore("Sistema", "Chiusura imprevista", e);
            Registro.scarica();
            if (prima != null) prima.uncaughtException(t, e);
        });
    }
}

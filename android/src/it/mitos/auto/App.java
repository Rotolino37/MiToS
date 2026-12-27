package it.mitos.auto;

import android.app.Application;

public class App extends Application {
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

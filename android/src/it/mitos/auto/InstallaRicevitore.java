package it.mitos.auto;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

public class InstallaRicevitore extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        int s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -99);
        if (s == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent k = i.getParcelableExtra(Intent.EXTRA_INTENT);
            Registro.info("Aggiornamenti", "Finestra di conferma di Android");
            if (k != null) c.startActivity(k.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } else Registro.info("Aggiornamenti", "Installazione, esito " + s + ": " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
    }
}

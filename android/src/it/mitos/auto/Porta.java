package it.mitos.auto;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Bundle;

/**
 * Ingresso dall'icona e dal tasto Home della radio (com.syu.home). Non mostra nulla: passa subito a MiToS.
 * Se MiToS è il launcher si usa l'intent HOME senza nominare la classe: solo così Android riusa la copia già aperta.
 */
public class Porta extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        apri(this, "com.syu.home".equals(getIntent().getAction()));
        finish();
        overridePendingTransition(0, 0);
    }

    static boolean predefinito(Activity a) {
        ResolveInfo r = a.getPackageManager().resolveActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY);
        return r != null && a.getPackageName().equals(r.activityInfo.packageName);
    }

    static void apri(Activity a, boolean casa) {
        Intent i = new Intent(Intent.ACTION_MAIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        if (predefinito(a)) i.addCategory(Intent.CATEGORY_HOME).putExtra("resta", !casa); // resta: MiToS riappare dov'era, senza andare alla Home
        else i.setClass(a, MainActivity.class).putExtra("casa", casa);
        a.getApplicationContext().startActivity(i); // chiesta dall'attività, che ora sta dietro, Android 8.1 non la porterebbe davanti
    }
}

package app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class Cambia extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        // come fa com.syu.ms con i canali audio di Android
        if (i.hasExtra("canale")) { ((android.media.AudioManager) c.getSystemService(Context.AUDIO_SERVICE)).setStreamVolume(i.getIntExtra("canale", 3), i.getIntExtra("livello", 0), 0); return; }
        ToolkitService.modulo(i.getIntExtra("mod", 0)).cambia(i.getIntExtra("cod", 0), i.hasExtra("w") ? new int[] {i.getIntExtra("v", 0), i.getIntExtra("w", 0)} : new int[] {i.getIntExtra("v", 0)}, i.getStringExtra("s") == null ? null : i.getStringExtra("s").split("_"));
    }
}

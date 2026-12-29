package app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class Cambia extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) { ToolkitService.modulo(i.getIntExtra("mod", 0)).cambia(i.getIntExtra("cod", 0), i.hasExtra("w") ? new int[] {i.getIntExtra("v", 0), i.getIntExtra("w", 0)} : new int[] {i.getIntExtra("v", 0)}, i.getStringExtra("s") == null ? null : i.getStringExtra("s").split("_")); }
}

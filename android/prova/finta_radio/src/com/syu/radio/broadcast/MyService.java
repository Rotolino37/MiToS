package com.syu.radio.broadcast;

import android.content.Intent;

public class MyService extends android.app.Service {
    private final android.os.Binder b = new android.os.Binder();
    @Override public android.os.IBinder onBind(Intent i) { return b; }
    @Override public int onStartCommand(Intent i, int f, int id) {
        if (i != null) android.util.Log.i("FintoSyu", "RADIO servizio " + i.getAction() + " " + i.getStringExtra("data"));
        return super.onStartCommand(i, f, id);
    }
}

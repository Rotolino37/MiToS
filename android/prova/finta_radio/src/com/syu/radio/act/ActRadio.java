package com.syu.radio.act;

public class ActRadio extends android.app.Activity {
    @Override protected void onResume() { super.onResume(); android.util.Log.i("FintoSyu", "RADIO schermata"); sendBroadcast(new android.content.Intent("com.syu.radio.data").putExtra("st", true)); }
}

package com.syu.carlink;

/** Tutta magenta: se nelle schermate c'è quel colore, CarPlay si è visto. */
public class Finta extends android.app.Activity {
    @Override protected void onCreate(android.os.Bundle b) { super.onCreate(b); android.view.View v = new android.view.View(this); v.setBackgroundColor(0xffff00ff); setContentView(v); }
}

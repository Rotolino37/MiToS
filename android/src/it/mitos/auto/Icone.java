package it.mitos.auto;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import java.io.ByteArrayOutputStream;
import java.text.Collator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** App avviabili della radio: nome, pacchetto e icona. */
final class Icone {
    private static final int LATO = 96;

    static JSONArray elenco(Context c) {
        PackageManager pm = c.getPackageManager();
        List<String[]> l = new ArrayList<>();
        Set<String> visti = new HashSet<>();
        for (ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
            String p = r.activityInfo.packageName;
            if (p.equals(c.getPackageName()) || !visti.add(p)) continue;
            l.add(new String[] {String.valueOf(r.activityInfo.applicationInfo.loadLabel(pm)), p});
        }
        final Collator ord = Collator.getInstance(Locale.ITALIAN);
        l.sort((x, y) -> ord.compare(x[0], y[0]));
        JSONArray a = new JSONArray();
        for (String[] s : l) try { a.put(new JSONObject().put("n", s[0]).put("p", s[1])); } catch (Exception ignore) {}
        return a;
    }

    static byte[] png(Context c, String pacchetto) throws Exception {
        if (!pacchetto.matches("[A-Za-z0-9_.]{1,150}")) throw new java.io.FileNotFoundException(pacchetto);
        Drawable d = c.getPackageManager().getApplicationIcon(pacchetto);
        Bitmap b = Bitmap.createBitmap(LATO, LATO, Bitmap.Config.ARGB_8888);
        d.setBounds(0, 0, LATO, LATO);
        d.draw(new Canvas(b));
        ByteArrayOutputStream o = new ByteArrayOutputStream(8192);
        b.compress(Bitmap.CompressFormat.PNG, 100, o);
        b.recycle();
        return o.toByteArray();
    }

    private Icone() {}
}

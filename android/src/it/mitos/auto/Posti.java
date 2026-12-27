package it.mitos.auto;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Environment;
import java.io.File;

/** Cartella MiToS nella memoria interna: sopravvive anche alla disinstallazione dell'app. */
final class Posti {
    static File radice(Context c) {
        if (c.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) {
            File f = new File(Environment.getExternalStorageDirectory(), "MiToS");
            if ((f.isDirectory() || f.mkdirs()) && f.canWrite()) return f;
        }
        File f = c.getExternalFilesDir(null);
        return f != null ? f : c.getFilesDir();
    }

    static File mappe(Context c) {
        File f = new File(radice(c), "mappe");
        f.mkdirs();
        return f;
    }

    static boolean elimina(File f) {
        File[] l = f.listFiles();
        if (l != null) for (File x : l) elimina(x);
        return f.delete();
    }

    private Posti() {}
}

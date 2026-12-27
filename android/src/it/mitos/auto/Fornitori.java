package it.mitos.auto;

import android.content.ContentResolver;
import android.content.Context;
import android.content.IContentProvider;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * Il motore web prende dei font da Google Play Services e tiene aperto il collegamento. Quando Play Services
 * si riavvia, Android chiude anche le app collegate: MiToS spariva dallo schermo. Qui quel fornitore risulta
 * assente, tutto il resto passa a quello vero. MiToS usa font propri e non perde nulla.
 */
final class Fornitori extends ContentResolver {
    private static final String FONT_GOOGLE = "com.google.android.gms.fonts";
    private final ContentResolver vero;
    private final Method prendi, prendiDebole, lascia, lasciaDebole, morto;

    private Fornitori(Context c, ContentResolver v) throws NoSuchMethodException {
        super(c);
        vero = v;
        prendi = metodo("acquireProvider", Context.class, String.class);
        prendiDebole = metodo("acquireUnstableProvider", Context.class, String.class);
        lascia = metodo("releaseProvider", IContentProvider.class);
        lasciaDebole = metodo("releaseUnstableProvider", IContentProvider.class);
        morto = metodo("unstableProviderDied", IContentProvider.class);
    }

    /** Se questo Android non lo permette si resta con quello normale. */
    static ContentResolver crea(Context c, ContentResolver v) {
        try { return new Fornitori(c, v); }
        catch (Throwable e) { return v; }
    }

    private static Method metodo(String n, Class<?>... p) throws NoSuchMethodException {
        Method m = ContentResolver.class.getDeclaredMethod(n, p);
        m.setAccessible(true);
        return m;
    }

    private Object chiama(Method m, Object... a) {
        try { return m.invoke(vero, a); }
        catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException) throw (RuntimeException) e.getCause();
            if (e.getCause() instanceof Error) throw (Error) e.getCause();
            throw new IllegalStateException(e.getCause());
        } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
    }

    private static boolean escluso(String nome) { return nome != null && (nome.equals(FONT_GOOGLE) || nome.endsWith("@" + FONT_GOOGLE)); }

    // Metodi interni di Android: senza @Override perché l'SDK pubblico non li mostra.
    protected IContentProvider acquireProvider(Context c, String nome) { return escluso(nome) ? null : (IContentProvider) chiama(prendi, c, nome); }
    protected IContentProvider acquireUnstableProvider(Context c, String nome) { return escluso(nome) ? null : (IContentProvider) chiama(prendiDebole, c, nome); }
    public boolean releaseProvider(IContentProvider p) { return (Boolean) chiama(lascia, p); }
    public boolean releaseUnstableProvider(IContentProvider p) { return (Boolean) chiama(lasciaDebole, p); }
    public void unstableProviderDied(IContentProvider p) { chiama(morto, p); }
}

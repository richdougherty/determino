import java.lang.reflect.*;
import java.util.*;

/** Class loaders as texts with the files of each, and agents that there aren't. */
public class LoadersNamed {
    static String copy(String from, String to) throws Exception {
        java.io.File f = java.io.File.createTempFile(to, ".jar");
        java.io.File g = new java.io.File(f.getParent(), to + ".jar");
        g.delete();
        f.renameTo(g);
        try (java.io.FileInputStream in = new java.io.FileInputStream(from); java.io.FileOutputStream out = new java.io.FileOutputStream(g)) {
            byte[] b = new byte[100000];
            for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
        }
        g.setReadOnly();
        return g.getPath();
    }

    public static void main(String[] args) throws Exception {
        Method m = Class.forName("dalvik.system.BaseDexClassLoader").getDeclaredMethod("computeClassLoaderContextsNative");
        m.setAccessible(true);
        ClassLoader own = LoadersNamed.class.getClassLoader();
        String jar = System.getProperty("java.class.path"), art = copy(jar, "art"), icu = copy(jar, "icu");
        Class<?> path = Class.forName("dalvik.system.PathClassLoader"), last = Class.forName("dalvik.system.DelegateLastClassLoader"),
            dex = Class.forName("dalvik.system.DexClassLoader"), memory = Class.forName("dalvik.system.InMemoryDexClassLoader");
        Constructor<?> of = path.getConstructor(String.class, ClassLoader.class);
        Object two = of.newInstance(jar + ":" + art + ":" + jar + ":" + icu, own);
        Object top = of.newInstance(art + ":" + jar, null);
        Object above = last.getConstructor(String.class, ClassLoader.class).newInstance(jar, two);
        Object d = dex.getConstructor(String.class, String.class, String.class, ClassLoader.class).newInstance(icu, null, null, above);
        Object none = of.newInstance("", above);
        Object strange = of.newInstance(art, new ClassLoader(own) { });
        for (Object l : new Object[] {two, top, above, d, none, strange})
            System.out.println(l.getClass().getSimpleName() + " " + Arrays.toString((Object[]) m.invoke(l)).replace(jar, "OWN"));
        Method agent = Class.forName("dalvik.system.VMDebug").getDeclaredMethod("nativeAttachAgent", String.class, ClassLoader.class);
        agent.setAccessible(true);
        for (String s : new String[] {"libx.so=a=b", "/data/none.so", "", "=x"})
            for (ClassLoader l : new ClassLoader[] {null, own})
                try { agent.invoke(null, s, l); } catch (InvocationTargetException e) { System.out.println(s + " " + e.getCause()); }
    }
}

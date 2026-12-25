package probe.cov;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.*;
import java.util.Arrays;

/** Reflection: methods, constructors, fields of every type, arrays, enums, annotations' presence. */
public class Refl {
    @Retention(RetentionPolicy.RUNTIME) @interface Mark { int value() default 7; }
    public static class Target {
        public int i = 1; public long j = 2; public double d = 3.5; public boolean z = true; public char c = 'c'; public byte b = 4; public short s = 5; public float f = 6.5f; public String str = "s"; public static int st = 10; private int hidden = 99;
        public Target() {}
        public Target(int i, String s) { this.i = i; this.str = s; }
        @Mark public int add(int a, int b) { return a + b + i; }
        public static String hi(String n) { return "hi " + n; }
        public void boom() { throw new IllegalStateException("boom"); }
        private int secret() { return hidden; }
    }
    enum E { A, B }

    public static Object run() throws Exception {
        StringBuilder b = new StringBuilder();
        Class<?> k = Class.forName("probe.cov.Refl$Target");
        Object t = k.getConstructor().newInstance();
        Object t2 = k.getConstructor(int.class, String.class).newInstance(5, "five");
        b.append(k.getMethod("add", int.class, int.class).invoke(t2, 1, 2)).append(k.getMethod("hi", String.class).invoke(null, "x")).append(' ');
        try { k.getMethod("boom").invoke(t); } catch (InvocationTargetException e) { b.append(e.getCause().getMessage()).append(' '); }
        for (String n : new String[] {"i", "j", "d", "z", "c", "b", "s", "f", "str", "st"}) b.append(k.getField(n).get(t)).append(',');
        k.getField("i").setInt(t, 77); k.getField("str").set(t, "new"); k.getField("d").set(t, 1.25); k.getField("st").set(null, 11); k.getField("j").setLong(t, 5L); k.getField("z").setBoolean(t, false);
        b.append(((Target) t).i).append(((Target) t).str).append(((Target) t).d).append(Target.st).append(((Target) t).j).append(((Target) t).z).append(' ');
        Field h = k.getDeclaredField("hidden"); h.setAccessible(true); b.append(h.getInt(t)).append(Modifier.isPrivate(h.getModifiers())).append(h.getType()).append(' ');
        Method sec = k.getDeclaredMethod("secret"); sec.setAccessible(true); b.append(sec.invoke(t)).append(' ');
        String[] names = Arrays.stream(k.getDeclaredMethods()).map(Method::getName).sorted().toArray(String[]::new); b.append(Arrays.toString(names)).append(k.getDeclaredFields().length).append(k.getConstructors().length).append(' ');
        Object arr = Array.newInstance(int.class, 3); Array.setInt(arr, 1, 9); b.append(Array.getLength(arr)).append(Array.get(arr, 1)).append(arr.getClass().getComponentType()).append(Array.newInstance(String.class, 2, 2).getClass().getSimpleName()).append(' ');
        b.append(Enum.valueOf(E.class, "B").ordinal()).append(Arrays.toString(E.class.getEnumConstants())).append(E.class.isEnum()).append(' ');
        b.append(k.getName()).append(k.getSuperclass().getName()).append(k.getModifiers() & Modifier.STATIC).append(int[].class.getName()).append(Target[].class.getName()).append(Runnable.class.isInterface()).append(Integer.class.isInstance(3)).append(Number.class.isAssignableFrom(Integer.class)).append(k.getPackageName()).append(k.getEnclosingClass().getSimpleName()).append(' ');
        try { Class.forName("no.Such"); } catch (ClassNotFoundException e) { b.append("CNF "); }
        try { k.getMethod("nope"); } catch (NoSuchMethodException e) { b.append("NSM "); }
        return b.toString();
    }
}

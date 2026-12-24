package examples;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Array;
import java.lang.reflect.Field;

/** Fields and elements read and written by reflection and method handles as types that Java widens. */
public class WidenedReflection {
    public volatile float f;
    public volatile long l;
    public static volatile double d;
    public volatile char c = 'a';
    public volatile int i = 7;

    public static String run() throws Throwable {
        WidenedReflection o = new WidenedReflection();
        StringBuilder out = new StringBuilder();
        Field f = WidenedReflection.class.getField("f");
        Field l = WidenedReflection.class.getField("l");
        Field d = WidenedReflection.class.getField("d");
        f.set(o, 2);
        l.set(o, 'b');
        d.set(null, 3f);
        out.append(o.f).append(' ').append(o.l).append(' ').append(d.get(null)).append(' ').append(f.getDouble(o));
        f.setInt(o, 4);
        l.setChar(o, 'c');
        d.setLong(null, 5L);
        out.append("; ").append(o.f).append(' ').append(l.getFloat(o)).append(' ').append(d.getDouble(null));
        Field c = WidenedReflection.class.getField("c");
        Field i = WidenedReflection.class.getField("i");
        out.append("; ").append(c.getInt(o)).append(' ').append(c.getDouble(o)).append(' ').append(i.getLong(o));
        try {
            i.set(o, 8L);
            out.append(" narrowed");
        } catch (IllegalArgumentException e) {
            out.append(" refused");
        }
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        MethodHandle set = lookup.findSetter(WidenedReflection.class, "f", float.class);
        MethodHandle get = lookup.findGetter(WidenedReflection.class, "c", char.class);
        set.invoke(o, 6);
        out.append("; ").append(o.f).append(' ').append((int) get.invoke(o)).append(' ').append((double) get.invoke(o));
        MethodHandle store = MethodHandles.arrayElementSetter(double[].class);
        MethodHandle load = MethodHandles.arrayElementGetter(char[].class);
        double[] doubles = new double[2];
        store.invoke(doubles, 0, 'a');
        Array.set(doubles, 1, 9);
        long[] longs = new long[2];
        Array.set(longs, 0, (short) 1);
        Array.setInt(longs, 1, 2);
        char[] chars = {'z'};
        out.append("; ").append(doubles[0]).append(' ').append(doubles[1]).append(' ').append(longs[0]).append(' ').append(longs[1]);
        out.append(' ').append((int) load.invoke(chars, 0)).append(' ').append(Array.getInt(chars, 0)).append(' ').append(Array.getDouble(longs, 1));
        try {
            Array.set(longs, 0, 1.5f);
            out.append(" narrowed");
        } catch (IllegalArgumentException e) {
            out.append(" refused");
        }
        return out.toString();
    }
}

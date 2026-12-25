package examples.subset;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;

/** A library, not stepped inside, that stores to the same place by a call of the JDK's and then by its own instruction. */
public class OwnStores {
    public static class Program {
        public static String run(String name) throws Exception {
            return (String) OwnStores.class.getMethod(name).invoke(null);
        }
    }

    private static final VarHandle INTS = MethodHandles.arrayElementVarHandle(int[].class);

    volatile int counted;
    public int plain;

    private int[] places;

    /** Byte Buddy's class writer: an array of places that grows, and how many it has first. */
    private void add(int place, int kind) {
        if (places == null) {
            places = new int[6];
        }
        int last = places[0];
        if (last + 2 >= places.length) {
            int[] more = new int[places.length + 6];
            System.arraycopy(places, 0, more, 0, places.length);
            places = more;
        }
        places[++last] = place;
        places[++last] = kind;
        places[0] = last;
    }

    public static String grown() {
        OwnStores o = new OwnStores();
        for (int i = 1; i <= 3; i++) {
            o.add(10 * i, i);
        }
        StringBuilder all = new StringBuilder();
        for (int i = 1; i <= o.places[0]; i++) {
            all.append(o.places[i]).append(' ');
        }
        return all.toString().trim();
    }

    public static String movedAlong() {
        int[] a = {1, 2, 3, 4};
        System.arraycopy(a, 0, a, 1, 3);
        a[2] = 9;
        return a[0] + " " + a[1] + " " + a[2] + " " + a[3];
    }

    public static String elementByVarHandle() {
        int[] a = new int[2];
        INTS.set(a, 0, 3);
        a[0] = 4;
        return a[0] + " " + (int) INTS.get(a, 0);
    }

    public static String fieldByVarHandle() throws Exception {
        VarHandle v = MethodHandles.lookup().findVarHandle(OwnStores.class, "plain", int.class);
        OwnStores o = new OwnStores();
        v.set(o, 3);
        int first = o.plain;
        v.setOpaque(o, 4);
        o.plain++;
        return first + " " + o.plain;
    }

    public static String fieldByUpdater() {
        AtomicIntegerFieldUpdater<OwnStores> u = AtomicIntegerFieldUpdater.newUpdater(OwnStores.class, "counted");
        OwnStores o = new OwnStores();
        u.lazySet(o, 3);
        int first = o.counted;
        u.lazySet(o, 5);
        o.counted++;
        return first + " " + o.counted;
    }

    public static String byReflection() throws Exception {
        Field f = OwnStores.class.getField("plain");
        OwnStores o = new OwnStores();
        f.setInt(o, 3);
        int first = o.plain;
        f.set(o, 6);
        o.plain++;
        int[] a = new int[2];
        Array.setInt(a, 1, 8);
        a[1]++;
        return first + " " + o.plain + " " + a[1];
    }
}

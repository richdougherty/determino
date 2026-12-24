package examples.jdk;

import java.util.Dictionary;
import java.util.Hashtable;
import java.util.Properties;

/** A {@code Hashtable} local that some paths set to {@code Properties}, in each way that paths meet in javac's code. */
public final class TablesWherePathsMeet {
    private TablesWherePathsMeet() {}

    private static Properties p() {
        Properties p = new Properties();
        p.setProperty("a", "1");
        return p;
    }

    private static int n(Object... o) {
        return o.length;
    }

    private static String two(Hashtable<Object, Object> t, String s) {
        return t.get("a") + s;
    }

    private static boolean yes(int i) {
        return n(new Object[i]) > 0;
    }

    /** The inner {@code if}'s jump goes to the end of the outer one. */
    public static String nestedIf() {
        Hashtable<Object, Object> t = new Hashtable<>();
        if (yes(1)) {
            t = p();
            if (yes(0)) {
                n();
            }
        }
        return "" + t.get("a");
    }

    public static String doWhile() {
        Hashtable<Object, Object> t = new Hashtable<>();
        int i = 0;
        do {
            t.put("b", "2");
            t = p();
        } while (i++ < 1);
        return "" + t.get("a");
    }

    public static String loopHead() {
        Hashtable<Object, Object> t = p();
        for (int i = 0; i < 3; i++) {
            t.put(i, i);
        }
        return "" + t.size();
    }

    public static String loopChange() {
        Hashtable<Object, Object> t = new Hashtable<>();
        for (int i = 0; i < 3; i++) {
            if (i == 1) {
                continue;
            }
            t.put(i, i);
            t = p();
        }
        return "" + t.size();
    }

    public static String handler() {
        Hashtable<Object, Object> t = null;
        try {
            t = p();
            if (yes(1)) {
                throw new IllegalStateException();
            }
        } catch (IllegalStateException e) {
            return "" + t.get("a");
        }
        return "none";
    }

    public static String finallyBlock() {
        Hashtable<Object, Object> t = new Hashtable<>();
        try {
            t = p();
            return "" + n(t);
        } finally {
            t.put("z", 1);
        }
    }

    /** The table is on the stack, under the value the paths differ in; the local before it takes two slots. */
    public static String under() {
        long wide = n(1, 2);
        Hashtable<Object, Object> t = p();
        return two(t, yes(1) ? "x" : "y") + wide;
    }

    private static String choose(int k) {
        Hashtable<Object, Object> t = p();
        switch (k) {
            case 1:
                n();
                break;
            case 2:
                t = new Hashtable<>();
        }
        return "" + t.get("a");
    }

    public static String switches() {
        return choose(1) + choose(2) + choose(3);
    }

    /** It is the same object still. */
    public static String same() {
        Properties p = p();
        Hashtable<Object, Object> t = yes(1) ? p : new Hashtable<>();
        return "" + (t == p) + (t instanceof Properties);
    }

    public static String dictionary() {
        Dictionary<Object, Object> d = null;
        if (yes(1)) {
            d = p();
        }
        return "" + d.get("a");
    }
}

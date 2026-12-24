package examples.jdk;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.Dictionary;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Hashtable;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

/** {@code Properties} where older code declares a {@code Hashtable} or a {@code Dictionary}: Derby's, JNDI's, OSGi's. */
public final class PropertiesAsTable {
    private PropertiesAsTable() {}

    private static Hashtable<Object, Object> field;

    private static Hashtable<Object, Object> same(Hashtable<Object, Object> t) {
        return t;
    }

    private static int total(Dictionary<?, ?> d) {
        int total = 0;
        for (Enumeration<?> e = d.elements(); e.hasMoreElements(); ) {
            total += Integer.parseInt((String) e.nextElement());
        }
        return total;
    }

    public static String run() throws Exception {
        Properties p = new Properties();
        p.load(new StringReader("a=1\nb=2"));
        String result = "" + total(p);
        // Written through the table, read as Properties, and the same table each time.
        field = p;
        field.put("c", "3");
        result += " " + p.getProperty("c") + (same(p) == field) + field.equals(p) + p.equals(field)
                + p.equals(new HashMap<>(p)) + new HashMap<>(p).equals(p) + p.equals(Map.of("a", "1"));
        // Back as what it is.
        Object back = field;
        result += " " + (back instanceof Properties) + (((Properties) back) == p) + ((Properties) back).getProperty("a");
        // Either a table or Properties, as the program runs.
        for (int i = 0; i < 2; i++) {
            Hashtable<Object, Object> either = i == 0 ? new Hashtable<>() : p;
            either.put("i", "" + i);
            result += " " + either.size() + either.contains("" + i);
        }
        for (int i = 0; i < 3; i++) {
            Dictionary<Object, Object> d;
            if (i == 0) {
                d = p;
            } else if (i == 1) {
                d = new Hashtable<>();
            } else {
                d = field;
            }
            long wide = i; // Two slots.
            Dictionary<Object, Object> again = d;
            while (wide > 1) {
                again = p;
                wide--;
            }
            result += again.size() + (d.get("a") == null ? "none" : "some");
        }
        result += " " + p.getProperty("i") + new TreeMap<>(field);
        // One of the program's own, and what the JDK is given.
        class Own extends Properties {
            private static final long serialVersionUID = 1;

            @Override
            public synchronized Object get(Object key) {
                return "own " + key;
            }
        }
        Dictionary<Object, Object> own = new Own();
        result += " " + own.get("x");
        StringWriter w = new StringWriter();
        ((Properties) (Object) own).store(w, null);
        result += w.toString().startsWith("#");
        field.computeIfAbsent("d", k -> k + "4");
        field.merge("a", "9", (x, y) -> "" + x + y);
        for (Map.Entry<Object, Object> e : field.entrySet()) {
            e.setValue(e.getValue() + "!");
        }
        return result + " " + p.getProperty("d") + p.getProperty("a") + field.remove("b") + p.size();
    }
}

package examples.reuse;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.ObjectStreamField;
import java.io.Serializable;
import java.lang.reflect.Modifier;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Serialisation reads {@code serialPersistentFields} only if it is {@code private static final}: a class of the
 * program's that names the one field it writes, and a {@code ConcurrentHashMap} (a copy, with
 * java.util.concurrent UNDER_TEST), whose own names fields it doesn't have.
 */
public class SerialFields {
    static class Point implements Serializable {
        private static final long serialVersionUID = 1L;
        private static final ObjectStreamField[] serialPersistentFields = {new ObjectStreamField("x", Integer.TYPE)};

        int x;
        int y;
    }

    static Object roundTrip(Object o) {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            new ObjectOutputStream(b).writeObject(o);
            return new ObjectInputStream(new ByteArrayInputStream(b.toByteArray())).readObject();
        } catch (Throwable t) {
            return t.toString();
        }
    }

    public static void main(String[] args) throws Exception {
        Point p = new Point();
        p.x = 1;
        p.y = 2;
        Object back = roundTrip(p);
        ConcurrentHashMap<String, Integer> m = new ConcurrentHashMap<>();
        m.put("a", 1);
        boolean isFinal = Modifier.isFinal(
                Point.class.getDeclaredField("serialPersistentFields").getModifiers());
        System.out.println((back instanceof Point q ? "x=" + q.x + " y=" + q.y : back) + " " + roundTrip(m) + " "
                + isFinal);
    }
}

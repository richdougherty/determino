package examples.juc;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.Hashtable;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.PriorityBlockingQueue;

/**
 * What a copy of a JDK class reaches that only java.base or its own package may (the JSR-166 TCK's serialization and
 * Hashtable tests): a collection's readObject, which checks the deserialization filter through jdk.internal.access,
 * and Hashtable's views, made by a package-private method of Collections.
 */
public class SurrogateReach {
    public static String reach() throws Exception {
        StringBuilder seen = new StringBuilder();
        seen.append("cowal=").append(roundTrip(new CopyOnWriteArrayList<>(java.util.List.of(1, 2))));
        PriorityBlockingQueue<Integer> q = new PriorityBlockingQueue<>(java.util.List.of(3, 1, 2));
        seen.append(" pbq=").append(roundTrip(q).size());
        // Its readObject sets its final field with Unsafe.putReference.
        seen.append(" cowas=").append(roundTrip(new java.util.concurrent.CopyOnWriteArraySet<>(java.util.List.of(5))));
        return seen + " " + hashtable();
    }

    public static String hashtable() {
        StringBuilder seen = new StringBuilder();
        Map<String, Integer> t = new Hashtable<>(Map.of("a", 1));
        seen.append("keys=").append(t.keySet()).append(" entries=").append(t.entrySet()).append(" values=").append(t.values());
        return seen.toString();
    }

    @SuppressWarnings("unchecked")
    private static <T> T roundTrip(T o) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(o);
        }
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            return (T) in.readObject();
        }
    }

    /** Its writeObject copies it to a PriorityQueue, whose size is stored last, right before the stream writes that. */
    public static String queueWrittenAndRead() throws Exception {
        return "" + roundTrip(new PriorityBlockingQueue<>(java.util.List.of(3, 1, 2))).size();
    }
}

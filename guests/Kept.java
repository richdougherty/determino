import java.io.*;
import java.util.*;
import java.util.function.Function;

/** Objects written to a stream and read back. */
public class Kept {
    enum Color { RED, GREEN }
    static class Above { int lost = 5; Above() { System.out.println("Above is made"); } }
    static class Node extends Above implements Serializable {
        private static final long serialVersionUID = 1;
        final String name; final Color color; transient int left = 9; Node next; final int[] numbers;
        Node(String name, Color color, int... numbers) { this.name = name; this.color = color; this.numbers = numbers; }
    }
    static class Own implements Serializable {
        int x;
        private void writeObject(ObjectOutputStream o) throws IOException { o.writeInt(x + 1); }
        private void readObject(ObjectInputStream i) throws IOException { x = i.readInt() * 10; }
    }
    static class Without implements Serializable { }
    record Point(int x, String y) implements Serializable { Point { System.out.println("Point " + x); } }

    static byte[] written(Object o) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ObjectOutputStream s = new ObjectOutputStream(b)) { s.writeObject(o); }
        return b.toByteArray();
    }

    @SuppressWarnings("unchecked")
    static <T> T back(T o) throws Exception {
        return (T) new ObjectInputStream(new ByteArrayInputStream(written(o))).readObject();
    }

    public static void main(String[] args) throws Exception {
        Node n = new Node("a", Color.GREEN, 1, 2, 3);
        n.next = n;
        n.lost = 6;
        Node m = back(n);
        System.out.println(m.name + m.color + Arrays.toString(m.numbers) + m.left + m.lost + (m.next == m) + (m.color == Color.GREEN));
        Own o = new Own();
        o.x = 4;
        System.out.println(back(o).x);
        System.out.println(back(new Point(3, "y")));
        System.out.println(back(new TreeMap<>(Map.of("one", List.of(1, 2.5, 'c'), "two", Set.of(7L)))));
        // Its number is worked out from its shape.
        System.out.println(ObjectStreamClass.lookup(Without.class).getSerialVersionUID());
        System.out.println(HexFormat.of().formatHex(written("text")));
        Function<Integer, String> f = back((Function<Integer, String> & Serializable) i -> "f" + i);
        System.out.println(f.apply(2));
        try { written(new Object()); } catch (NotSerializableException e) { System.out.println(e.getMessage()); }
    }
}

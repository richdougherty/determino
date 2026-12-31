import com.esotericsoftware.kryo.io.*;
import java.util.*;

public class Kryo {
    public static class P { int n; String s; List<P> kids = new ArrayList<>(); double d = 1.5; public P() { } P(int n, String s) { this.n = n; this.s = s; } }

    public static void main(String[] a) {
        var k = new com.esotericsoftware.kryo.Kryo();
        k.setRegistrationRequired(false);
        k.setReferences(true);
        P p = new P(7, "é");
        p.kids.add(new P(8, "kid"));
        p.kids.add(p);
        Output o = new Output(100, -1);
        k.writeClassAndObject(o, p);
        k.writeClassAndObject(o, new TreeMap<>(Map.of("a", 1L, "b", new int[] {1, 2})));
        Input i = new Input(o.toBytes());
        P q = (P) k.readClassAndObject(i);
        System.out.println(o.position() + " " + q.n + q.s + q.kids.get(0).s + (q.kids.get(1) == q) + q.d);
        System.out.println(((Map<?, ?>) k.readClassAndObject(i)).keySet());
        P c = k.copy(p);
        System.out.println(c != p && c.kids.get(1) == c);
    }
}

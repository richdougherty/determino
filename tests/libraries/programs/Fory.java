import java.util.*;
import org.apache.fury.*;
import org.apache.fury.config.Language;

/** A serializer that writes and compiles a class for each class it meets. */
public class Fory {
    public static class Node { public String name; public int[] n; public Map<String, Long> m; public Node next; public Node() { } }
    public record R(int a, String b) { }
    public static void main(String[] a) {
        org.apache.fury.logging.LoggerFactory.disableLogging();
        Fury f = Fury.builder().withLanguage(Language.JAVA).requireClassRegistration(true).withRefTracking(true).build();
        f.register(Node.class); f.register(R.class);
        Node x = new Node(); x.name = "ann"; x.n = new int[] {1, 2, 3}; x.m = new HashMap<>(Map.of("k", 5L)); x.next = x;
        Node y = (Node) f.deserialize(f.serialize(x));
        System.out.println(y.name + Arrays.toString(y.n) + y.m + (y.next == y));
        System.out.println(f.deserialize(f.serialize(List.of(new R(1, "x"), new R(2, "y")))));
    }
}

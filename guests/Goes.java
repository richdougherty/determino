import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/** What a collection between the two lines of main may take, and leave. */
public class Goes {
    record Node(String name, Object to) {}

    static final class Named extends WeakReference<Node> {
        final String name;

        Named(Node n, ReferenceQueue<Node> queue) {
            super(n, queue);
            name = n.name;
        }
    }

    static final ReferenceQueue<Node> QUEUE = new ReferenceQueue<>();
    static final List<Named> ALL = new ArrayList<>();
    static int asked;

    static void unreachable() {
        Node below = new Node("below", null);
        for (Node n : new Node[] {new Node("above", below), below, new Node("other", null)}) {
            ALL.add(new Named(n, QUEUE));
        }
    }

    public static void main(String[] args) throws Exception {
        unreachable();
        Node mine = new Node("mine", null);
        ALL.add(new Named(mine, QUEUE));
        asked = 1;
        for (Named n : ALL) {
            System.out.print(n.name + (n.refersTo(null) ? " gone; " : " there; "));
        }
        for (Reference<?> r = QUEUE.remove(20); r != null; r = QUEUE.remove(20)) {
            System.out.print(" " + ((Named) r).name);
        }
        System.out.println();
    }
}

package examples;

import java.util.HashSet;
import java.util.Set;

/** Everything here depends on identity hash codes, which a real JVM picks at random. */
public class IdentityHashing {
    static class Node {
        final int id;

        Node(int id) {
            this.id = id;
        }
    }

    enum Colour { RED, GREEN, BLUE }

    public static String report() {
        Set<Node> nodes = new HashSet<>();
        for (int i = 0; i < 8; i++) {
            nodes.add(new Node(i));
        }
        StringBuilder order = new StringBuilder();
        for (Node n : nodes) {
            order.append(n.id);
        }
        Object lock = new Object();
        Node node = new Node(99);
        return "order=" + order
                + " node=" + node.hashCode() + "/" + System.identityHashCode(node) + "/" + node
                + " object=" + lock.hashCode() + "/" + lock
                + " enum=" + Colour.GREEN.hashCode()
                + " array=" + new int[3].hashCode();
    }
}

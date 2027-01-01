/** Main replaces what a field has, which another thread has already read, or reads only afterwards. */
public class Replaced {
    static class Node {
        final int value;
        Node next;

        Node(int value) {
            this.value = value;
        }
    }

    static Node first = new Node(1);

    public static void main(String[] args) throws Exception {
        first.next = new Node(2);
        Thread reads = new Thread(() -> {
            Node seen = first;
            int value = seen.value;
            System.out.println("seen " + value + ", then " + seen.next.value);
        });
        reads.start();
        Node other = new Node(3);
        other.next = new Node(4);
        first = other;
        reads.join();
    }
}

import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.util.*;

/**
 * Sends five datagrams of a queue in one go, without waiting. "right" keeps one that the system has no room for at the head
 * of the queue and tries again. "wrong" counts how many got through, and takes as many from the head.
 */
public class Backlog {
    public static void main(String[] args) throws Exception {
        try (DatagramChannel from = DatagramChannel.open(); DatagramChannel to = DatagramChannel.open()) {
            to.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 7000));
            from.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 7001));
            from.configureBlocking(false);
            Deque<byte[]> queue = new ArrayDeque<>();
            for (int i = 1; i <= 5; i++) {
                queue.add(("number " + i).getBytes());
            }
            while (!queue.isEmpty()) {
                int through = 0;
                for (byte[] next : args[0].equals("wrong") ? List.copyOf(queue) : List.of(queue.peek())) {
                    if (from.send(ByteBuffer.wrap(next), to.getLocalAddress()) > 0) {
                        through++;
                    }
                }
                for (int i = 0; i < through; i++) {
                    queue.remove();
                }
            }
            to.configureBlocking(false);
            for (int empty = 0; empty < 3; ) {
                ByteBuffer b = ByteBuffer.allocate(100);
                if (to.receive(b) == null) {
                    empty++;
                    Thread.sleep(10);
                } else {
                    System.out.println(new String(b.array(), 0, b.position()));
                }
            }
        }
    }
}

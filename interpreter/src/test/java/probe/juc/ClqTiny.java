package probe.juc;

import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * One thread offers "a" then "b" to a ConcurrentLinkedQueue, another polls twice. Each poll gives nothing or the next
 * item in order, and what was not polled is left, in order.
 */
public class ClqTiny {
    public static Object run() throws Exception {
        ConcurrentLinkedQueue<String> q = new ConcurrentLinkedQueue<>();
        String[] got = new String[2];
        Thread producer = new Thread(() -> {
            q.offer("a");
            q.offer("b");
        });
        Thread consumer = new Thread(() -> {
            got[0] = q.poll();
            got[1] = q.poll();
        });
        producer.start();
        consumer.start();
        producer.join();
        consumer.join();
        StringBuilder out = new StringBuilder();
        for (String s : got) {
            out.append(s == null ? "-" : s);
        }
        out.append(" left ");
        for (String s = q.poll(); s != null; s = q.poll()) {
            out.append(s);
        }
        return out.toString();
    }
}

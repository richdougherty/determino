package probe;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Queues: ConcurrentLinkedQueue, and a producer and a consumer on an ArrayBlockingQueue. */
public class Queues {
    public static Object run() throws InterruptedException {
        StringBuilder out = new StringBuilder();
        ConcurrentLinkedQueue<Integer> q = new ConcurrentLinkedQueue<>();
        q.offer(1);
        q.offer(2);
        q.add(3);
        out.append(q.peek()).append(q.poll()).append(q.size()).append(q.contains(3)).append(q.poll()).append(q.poll()).append(q.poll()).append(q.isEmpty()).append(' ');

        ConcurrentLinkedQueue<Integer> shared = new ConcurrentLinkedQueue<>();
        Thread o1 = new Thread(() -> {
            for (int i = 0; i < 10; i++) {
                shared.offer(i);
            }
        });
        Thread o2 = new Thread(() -> {
            for (int i = 100; i < 110; i++) {
                shared.offer(i);
            }
        });
        o1.start();
        o2.start();
        o1.join();
        o2.join();
        int sum = 0;
        int n = 0;
        for (Integer v; (v = shared.poll()) != null;) {
            sum += v;
            n++;
        }
        out.append(n).append(' ').append(sum).append(' ');

        ArrayBlockingQueue<Integer> bq = new ArrayBlockingQueue<>(2);
        long[] total = new long[1];
        Thread producer = new Thread(() -> {
            try {
                for (int i = 1; i <= 12; i++) {
                    bq.put(i);
                }
                bq.put(-1);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        Thread consumer = new Thread(() -> {
            try {
                for (int v; (v = bq.take()) != -1;) {
                    total[0] = total[0] * 3 + v;
                }
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        producer.start();
        consumer.start();
        producer.join();
        consumer.join();
        out.append(total[0]).append(' ').append(bq.size());
        return out.toString();
    }
}

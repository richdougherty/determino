package examples.faults;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * A Kafka-style consumer: a producer appends to a log; a consumer reads from its committed offset,
 * processes, and commits. When processing fails, a supervisor restarts the consumer from the last
 * committed offset. Committing after processing gives at-least-once delivery (maybe duplicates);
 * committing first loses a message whenever processing fails.
 */
public final class AtLeastOnce {
    public enum Bug {
        NONE,
        /** Commits the offset, then processes: a failure in processing loses the message. */
        COMMIT_THEN_PROCESS
    }

    private static final int MESSAGES = 4;

    private final List<Integer> log = new ArrayList<>();
    private int committed;
    private final List<Delivery> processed = new ArrayList<>();

    record Delivery(int message) {}

    synchronized void append(int m) {
        log.add(m);
        notifyAll();
    }

    synchronized int poll(int offset) throws InterruptedException {
        while (log.size() <= offset) {
            wait();
        }
        return log.get(offset);
    }

    void process(int m) {
        Delivery d = new Delivery(m); // Allocates: where an OutOfMemoryError can strike.
        synchronized (this) {
            processed.add(d);
        }
    }

    synchronized void commit(int offset) {
        committed = offset;
    }

    synchronized int committed() {
        return committed;
    }

    void consume(Bug bug) throws InterruptedException {
        while (true) {
            int offset = committed();
            if (offset == MESSAGES) {
                return;
            }
            int m = poll(offset);
            if (bug == Bug.COMMIT_THEN_PROCESS) {
                commit(offset + 1);
                process(m);
            } else {
                process(m);
                commit(offset + 1);
            }
        }
    }

    public static String scenario(String bug) throws InterruptedException {
        Bug b = Bug.valueOf(bug);
        AtLeastOnce topic = new AtLeastOnce();
        Thread producer = new Thread(() -> {
            for (int i = 0; i < MESSAGES; i++) {
                topic.append(i);
            }
        }, "producer");
        Thread consumer = new Thread(() -> {
            // The supervisor: restart from the committed offset after any failure.
            while (true) {
                try {
                    topic.consume(b);
                    return;
                } catch (InterruptedException e) {
                    return;
                } catch (Error e) {
                    // Restart.
                }
            }
        }, "consumer");
        producer.start();
        consumer.start();
        producer.join();
        consumer.join();
        synchronized (topic) {
            TreeSet<Integer> delivered = new TreeSet<>();
            topic.processed.forEach(d -> delivered.add(d.message()));
            return "delivered=" + delivered;
        }
    }
}

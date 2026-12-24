package examples.spin;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

/**
 * The ways real concurrent code waits for another thread without saying so with {@code Thread.onSpinWait()}: each
 * case has the main thread wait, in one shape, for something the thread it has just started does. Every case ends
 * "x" on a JVM. Which of them determino sees as waiting is what {@code SpinSurvey} records.
 */
public class WaitShapes {
    static volatile Object ref;
    static volatile boolean waiting;
    static final AtomicLong sequence = new AtomicLong();
    static volatile long producerIndex;
    static volatile CompletableFuture<Object> future;
    static volatile ConcurrentLinkedQueue<Object> queue;
    static volatile Semaphore semaphore;
    static volatile Node head;

    static final class Node {
        volatile Node next;
        Object value;
    }

    /** A condition of the program's own behind an interface of its own. */
    interface Ready {
        boolean ready();
    }

    /** As Agrona's {@code BackoffIdleStrategy}: spin, then yield, then park for longer each time; its state in fields. */
    static final class Backoff {
        int spins, yields;
        long parkNanos = 1_000;

        void idle() {
            if (spins < 10) {
                spins++;
            } else if (yields < 5) {
                yields++;
                Thread.yield();
            } else {
                LockSupport.parkNanos(parkNanos);
                parkNanos = Math.min(parkNanos * 2, 1_000_000);
            }
        }
    }

    static boolean emptyList() {
        // A loop inside the method a spin calls: walks to the end of a list each time it is asked.
        Node n = head;
        while (n.next != null && n.value == null) {
            n = n.next;
        }
        return n.value == null;
    }

    public static String run(String how) throws Exception {
        ref = null;
        waiting = false;
        sequence.set(0);
        producerIndex = 0;
        // The JDK's concurrent classes only where the case needs them (inside the sandbox they need java.util.concurrent UNDER_TEST).
        future = how.startsWith("future") ? new CompletableFuture<>() : null;
        queue = how.equals("clqPoll") ? new ConcurrentLinkedQueue<>() : null;
        semaphore = how.equals("tryAcquire") ? new Semaphore(0) : null;
        Node h = new Node();
        h.next = new Node();
        head = h;
        Thread main = Thread.currentThread();
        Thread producer = new Thread(() -> {
            switch (how) {
                case "future", "futureGet" -> future.complete("x");
                case "clqPoll" -> queue.offer("x");
                case "tryAcquire" -> semaphore.release();
                case "nestedCall" -> head.next.value = "x";
                default -> {
                    producerIndex = 1;
                    ref = "x";
                }
            }
            LockSupport.unpark(main);
        }, "producer");
        producer.start();
        Object e = null;
        switch (how) {
            case "counted" -> {
                // A bounded spin, then yield: the count is carried, and the spin works its way to the yield.
                for (int i = 0; i < 1000 && ref == null; i++) {
                }
                while ((e = ref) == null) {
                    Thread.yield();
                }
            }
            case "countedThenPark" -> {
                // The JDK's old SynchronousQueue: if (spins > 0) --spins; else park.
                int spins = 512;
                while ((e = ref) == null) {
                    if (spins > 0) {
                        --spins;
                    } else {
                        LockSupport.park();
                    }
                }
            }
            case "growingBackoff" -> {
                int backoff = 1;
                while ((e = ref) == null) {
                    for (int i = 0; i < backoff; i++) {
                    }
                    backoff = Math.min(backoff * 2, 64);
                }
            }
            case "spinCount" -> {
                // A count kept for its own sake (statistics): carried, and it never repeats.
                long spun = 0;
                while ((e = ref) == null) {
                    spun++;
                }
            }
            case "yield" -> {
                while ((e = ref) == null) {
                    Thread.yield();
                }
            }
            case "parkNanos" -> {
                while ((e = ref) == null) {
                    LockSupport.parkNanos(1);
                }
            }
            case "sleep0" -> {
                while ((e = ref) == null) {
                    Thread.sleep(0);
                }
            }
            case "sleep1" -> {
                while ((e = ref) == null) {
                    Thread.sleep(1);
                }
            }
            case "deadline" -> {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while ((e = ref) == null && System.nanoTime() < deadline) {
                }
            }
            case "supplier" -> {
                BooleanSupplier ready = () -> ref != null;
                while (!ready.getAsBoolean()) {
                }
                e = ref;
            }
            case "ownInterface" -> {
                Ready ready = () -> ref != null;
                while (!ready.ready()) {
                }
                e = ref;
            }
            case "exception" -> {
                while (true) {
                    try {
                        if (ref == null) {
                            throw new IllegalStateException("not yet");
                        }
                        e = ref;
                        break;
                    } catch (IllegalStateException notYet) {
                        // Try again.
                    }
                }
            }
            case "idleStrategy" -> {
                Backoff idle = new Backoff();
                while ((e = ref) == null) {
                    idle.idle();
                }
            }
            case "carriedConstant" -> {
                // JCTools' MpmcArrayQueue.poll: a local carried round the loop that doesn't change while it waits.
                long pIndex = -1;
                long cIndex = 0;
                boolean claimed = false;
                do {
                    if (producerIndex > cIndex || pIndex > cIndex) {
                        pIndex = Math.max(pIndex, producerIndex);
                        e = ref;
                        claimed = e != null;
                    } else {
                        pIndex = cIndex; // Seen the index, and it hasn't moved yet: look again.
                    }
                } while (!claimed);
            }
            case "writes" -> {
                // Says it is waiting, every time round, by writing a field.
                while ((e = ref) == null) {
                    waiting = true;
                }
                waiting = false;
            }
            case "future" -> {
                CompletableFuture<Object> f = future;
                while (!f.isDone()) {
                }
                e = f.join();
            }
            case "futureGet" -> {
                CompletableFuture<Object> f = future;
                while (e == null) {
                    try {
                        e = f.get(0, TimeUnit.NANOSECONDS);
                    } catch (TimeoutException notYet) {
                        // Try again.
                    }
                }
            }
            case "clqPoll" -> {
                while ((e = queue.poll()) == null) {
                }
            }
            case "tryAcquire" -> {
                while (!semaphore.tryAcquire()) {
                }
                e = "x";
            }
            case "nestedCall" -> {
                while (emptyList()) {
                }
                e = head.next.value;
            }
            case "recursion" -> e = await(0);
            default -> throw new IllegalArgumentException(how);
        }
        producer.join();
        return String.valueOf(e);
    }

    /** Waits by calling itself again, a bounded number of times, and then by yielding. */
    static Object await(int depth) {
        Object e = ref;
        if (e != null) {
            return e;
        }
        if (depth < 100) {
            return await(depth + 1);
        }
        Thread.yield();
        return await(0);
    }
}

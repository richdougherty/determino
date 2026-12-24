package examples.spin;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Loops that read the same shared things every time round and still get somewhere: a counter, an accumulator, a
 * compare-and-set that succeeds, a walk down a list, an iterator. None of them is waiting, so none may stand aside:
 * standing aside would let the clock run (a turn of spinning takes time) and take steps the loop doesn't need.
 * Another thread writes the field they read, so the reads are of something shared.
 */
public class ProgressLoops {
    static final int N = 3000;
    static volatile boolean flag;
    static volatile int step = 1;
    static volatile Object ref;
    static final AtomicInteger atomic = new AtomicInteger();
    static volatile Object present = "p";

    /** A spin for something already there: its loop's head is reached once, on the way in, each call. */
    static int peek() {
        Object e;
        do {
            e = present;
        } while (e == null);
        return 1;
    }

    /** The same, with a local it carries round (and that doesn't change: it never goes round). */
    static int peekCarrying() {
        int seen = 0;
        boolean found;
        do {
            found = present != null;
            seen = seen > 0 ? seen : 1;
        } while (!found);
        return seen;
    }

    static final class Node {
        final int value;
        final Node next;

        Node(int value, Node next) {
            this.value = value;
            this.next = next;
        }
    }

    /** An iterator of the program's own: its progress is a field, not a local. */
    static final class Cursor {
        final Object[] items;
        int at;

        Cursor(Object[] items) {
            this.items = items;
        }

        boolean hasNext() {
            return at < items.length;
        }

        Object next() {
            return items[at++];
        }
    }

    static final class Box {
        int count;
    }

    public static String run(String how) throws InterruptedException {
        flag = false;
        ref = null;
        atomic.set(0);
        Thread other = new Thread(() -> {
            flag = true;
            ref = "x";
        }, "other");
        other.start();
        String result = switch (how) {
            case "counter" -> {
                int i = 0;
                for (; i < N; i++) {
                    if (ref == "stop") {
                        break;
                    }
                }
                yield Integer.toString(i);
            }
            case "accumulator" -> {
                // The only local the loop carries is the sum, and the only thing it reads is the same field.
                long sum = 0;
                while (sum < N) {
                    sum += step;
                }
                yield Long.toString(sum);
            }
            case "countdown" -> {
                int n = N;
                while (n-- > 0 && ref != "stop") {
                }
                yield Integer.toString(n);
            }
            case "boundedSpin" -> {
                // A counted spin with no hint for something that never comes: it gives up after its count.
                int tries = 0;
                while (ref != "never" && tries < N) {
                    tries++;
                }
                yield Integer.toString(tries);
            }
            case "casRetry" -> {
                for (int i = 0; i < N; i++) {
                    int v;
                    do {
                        v = atomic.get();
                    } while (!atomic.compareAndSet(v, v + 1));
                }
                yield Integer.toString(atomic.get());
            }
            case "casNoLocals" -> {
                while (atomic.get() < N) {
                    atomic.incrementAndGet();
                }
                yield Integer.toString(atomic.get());
            }
            case "listWalk" -> {
                Node head = null;
                for (int i = 0; i < N; i++) {
                    head = new Node(i, head);
                }
                int count = 0;
                for (Node n = head; n != null; n = n.next) {
                    count++;
                }
                yield Integer.toString(count);
            }
            case "cursor" -> {
                // Nothing carried in a local: the cursor's field moves on.
                Object[] items = new Object[N];
                Cursor c = new Cursor(items);
                while (c.hasNext()) {
                    Object o = c.next();
                    if (o == ref && o != null) {
                        break;
                    }
                }
                yield Integer.toString(c.at);
            }
            case "heapCounter" -> {
                // A local written before it is read, and a count kept in an object of the thread's own.
                Box box = new Box();
                while (box.count < N) {
                    Object seen = ref;
                    box.count++;
                }
                yield Integer.toString(box.count);
            }
            case "jdkIterator" -> {
                List<Integer> list = new ArrayList<>();
                for (int i = 0; i < N; i++) {
                    list.add(i);
                }
                int seen = 0;
                for (Integer v : list) {
                    boolean f = flag; // A shared read each time round.
                    if (f || !f) {
                        seen++;
                    }
                }
                yield Integer.toString(seen);
            }
            case "nested" -> {
                // An inner counted loop inside an outer one that carries nothing: the outer one only works through it.
                int total = 0;
                for (int round = 0; round < 30; round++) {
                    for (int i = 0; i < 100; i++) {
                        if (ref != "stop") {
                            total++;
                        }
                    }
                }
                yield Integer.toString(total);
            }
            case "callsSpin" -> {
                // A loop that gets somewhere, round a call of a spin that is over at once: the spin's head is the
                // only back-edge-like thing the inner loop has, once a call, and the outer loop's count moves on.
                int total = 0;
                for (int k = 0; k < N; k++) {
                    total += peek();
                }
                yield Integer.toString(total);
            }
            case "callsCarryingSpin" -> {
                int total = 0;
                for (int k = 0; k < N; k++) {
                    total += peekCarrying();
                }
                yield Integer.toString(total);
            }
            case "readsOnlyCallsSpin" -> {
                // The same with the count in a field of its own, so the outer loop carries nothing either: the
                // field's write is the change.
                Box box = new Box();
                while (box.count < N) {
                    box.count += peek();
                }
                yield Integer.toString(box.count);
            }
            default -> throw new IllegalArgumentException(how);
        };
        other.join();
        return result;
    }
}

package examples.spin;

import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Loops for the scenario's loop rules and limits: a wait that spin detection takes for work (it mixes its turns into a
 * field it reads, so every turn changes something), one that counts its turns in a field (a count nobody reads, which
 * detection discounts), and loops whose state is past what detection follows.
 */
public class RuleSpins {
    static final int N = 3000;
    static volatile Object ref;
    static int turns;
    static volatile int seenTurns, seen;

    static int count() {
        return turns;
    }
    static volatile ConcurrentLinkedQueue<Object> queue;

    public static String run(String how) throws InterruptedException {
        ref = null;
        turns = 0;
        queue = how.equals("clqPoll") ? new ConcurrentLinkedQueue<>() : null;
        seenTurns = 0;
        Thread producer = new Thread(() -> {
            if (how.equals("countSeen")) {
                seen = seenTurns;
                try {
                    Thread.sleep(1);
                } catch (InterruptedException ex) {
                    return;
                }
            }
            if (queue != null) {
                queue.offer("x");
            } else {
                ref = "x";
            }
        }, "producer");
        producer.start();
        Object e;
        switch (how) {
            case "counting" -> {
                // Waits, and counts its turns in a field: each turn writes a new value, so it looks like work.
                while ((e = ref) == null) {
                    turns++;
                }
            }
            case "hashing" -> {
                // Waits, and mixes its turns into a field: each turn writes a new value it read, so it is work.
                while ((e = ref) == null) {
                    turns = turns * 31 + 1;
                }
            }
            case "countedAndRead" -> {
                // Counts its turns, and reads the count through a method: the count is how it may end, so it is work.
                while ((e = ref) == null) {
                    turns++;
                    if (count() < 0) {
                        break;
                    }
                }
            }
            case "countSeen" -> {
                // Counts its turns in a field another thread reads before it lets the wait end: once read, the count
                // is a change again.
                while ((e = ref) == null) {
                    seenTurns++;
                }
            }
            case "forever" -> {
                // Never ends: no assumption gets it anywhere.
                while (ref != "never") {
                    turns = turns * 31 + 1;
                }
                e = ref;
            }
            case "plain" -> {
                // A plain spin, which detection finds.
                while ((e = ref) == null) {
                }
            }
            case "clqPoll" -> {
                while ((e = queue.poll()) == null) {
                }
            }
            default -> throw new IllegalArgumentException(how);
        }
        producer.join();
        return String.valueOf(e);
    }

    /**
     * Loops that get somewhere, for the limits: none may stand aside however few loops or values detection follows.
     * Each reads a field another thread writes.
     */
    public static String progress(String how) throws InterruptedException {
        ref = null;
        Thread other = new Thread(() -> ref = "y", "other");
        other.start();
        String result = switch (how) {
            case "secondCarriedMoves" -> {
                // Two locals carried: the first never changes, the second moves on. With room for one value only the
                // first is kept, and the loop must still not be taken for one that came round.
                int fixed = 1;
                int i = 0;
                while (i < N && ref != "stop") {
                    fixed = fixed * 1;
                    i += fixed;
                }
                yield Integer.toString(i);
            }
            case "deep" -> {
                // Five loops deep, the outermost counting: deeper than four, it is forgotten each time round.
                int total = 0;
                for (int a = 0; a < 3; a++) {
                    for (int b = 0; b < 2; b++) {
                        for (int c = 0; c < 2; c++) {
                            for (int d = 0; d < 2; d++) {
                                int k = 0;
                                while (k < 2 && ref != "stop") {
                                    k++;
                                    total++;
                                }
                            }
                        }
                    }
                }
                yield Integer.toString(total);
            }
            case "deepNoLocals" -> {
                // Nested loops whose only state is in a field of the thread's own: the field's writes are the change.
                Box box = new Box();
                while (box.a < 3) {
                    box.b = 0;
                    while (box.b < 2) {
                        box.c = 0;
                        while (box.c < 2) {
                            box.d = 0;
                            while (box.d < 2) {
                                box.e = 0;
                                while (box.e < 2 && ref != "stop") {
                                    box.e++;
                                    box.total++;
                                }
                                box.d++;
                            }
                            box.c++;
                        }
                        box.b++;
                    }
                    box.a++;
                }
                yield Integer.toString(box.total);
            }
            default -> throw new IllegalArgumentException(how);
        };
        other.join();
        return result;
    }

    static final class Box {
        int a, b, c, d, e, total;
    }
}

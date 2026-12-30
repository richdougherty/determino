import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.RejectedExecutionException;

/** A waiter hands the waiting orders to the cook, all of them if one is refused, too; and one that gives up at the first that is refused. */
public class Kitchen {
    static final Queue<Integer> waiting = new ArrayDeque<>();
    static int served, refused;

    static class Refused extends RuntimeException {
        Refused(String why) {
            super(why);
        }
    }

    static void cook(int order) {
        served++;
    }

    static synchronized void washUp() {
        served = served + 0;
    }

    static void handsOver(boolean careful) {
        Integer order;
        while ((order = waiting.poll()) != null) {
            try {
                cook(order);
            } catch (RejectedExecutionException e) {
                refused++;
                if (!careful) {
                    throw e;
                }
            }
        }
    }

    public static void main(String[] args) {
        for (int i = 1; i <= 3; i++) {
            waiting.add(i);
        }
        try {
            handsOver(args.length > 0);
            washUp();
        } catch (RuntimeException e) {
            System.out.println(e);
        }
        synchronized (Kitchen.class) {
            System.out.println(served + " served, " + refused + " refused, " + waiting.size() + " waiting");
        }
    }
}

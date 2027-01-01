import java.util.concurrent.atomic.AtomicInteger;

/** An object of a class that no method of it uses. */
class Ledger {
    int count;
}

/** Two threads, one after the other. What is between them is a compare-and-set that stores or fails, or a lock. */
public class Outcomes {
    static final Ledger ledger = new Ledger();
    static final Ledger[] all = new Ledger[1];
    static final AtomicInteger flag = new AtomicInteger();
    static final Object lock = new Object();
    static int before, after, guarded, loaded, seen;
    static boolean changed;

    static void writes(String how) {
        ledger.count = 1;
        all[0] = ledger;
        before = 1;
        int sum = loaded;
        switch (how) {
            case "stores" -> changed = flag.compareAndSet(0, 9);
            case "fails" -> changed = flag.compareAndSet(7, 9);
            default -> {
                synchronized (lock) {
                    guarded++;
                }
            }
        }
        after = 1 + sum;
    }

    static void reads() {
        synchronized (lock) {
            guarded++;
        }
        int sum = flag.get() + before + after + ledger.count;
        sum += all[0] == null ? 0 : 1;
        loaded = 1;
        seen = sum;
    }

    public static void main(String[] args) throws Exception {
        Thread writer = new Thread(() -> writes(args[0])), reader = new Thread(Outcomes::reads);
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        System.out.println(changed + " " + seen + " " + guarded);
    }
}

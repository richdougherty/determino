package examples.jmm;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;

/** Updates that race with plain stores: one that throws, and one that is tried until it succeeds. */
public final class UpdateEdges {
    private static final VarHandle NAME, ELEMENT = MethodHandles.arrayElementVarHandle(String[].class);
    @SuppressWarnings("rawtypes")
    private static final AtomicReferenceFieldUpdater UPDATER = AtomicReferenceFieldUpdater.newUpdater(UpdateEdges.class, String.class, "updated");

    static {
        try {
            NAME = MethodHandles.lookup().findVarHandle(UpdateEdges.class, "name", String.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    String name = "old";
    volatile String updated = "old";
    final String[] names = {"old", "old"};
    int inside;

    private UpdateEdges() {}

    /** A store of "new", racing with a compare-and-set to a value of the wrong class. */
    @SuppressWarnings("unchecked")
    public static String throwing(String kind) throws InterruptedException {
        UpdateEdges s = new UpdateEdges();
        Object wrong = 7;
        String[] threw = new String[1];
        Thread a = new Thread(() -> {
            switch (kind) {
                case "field" -> s.name = "new";
                case "element" -> s.names[1] = "new";
                default -> UPDATER.lazySet(s, "new");
            }
        });
        Thread b = new Thread(() -> {
            try {
                switch (kind) {
                    case "field" -> NAME.compareAndSet(s, "old", wrong);
                    case "element" -> ELEMENT.compareAndSet(s.names, 1, "old", wrong);
                    default -> UPDATER.compareAndSet(s, "old", wrong);
                }
            } catch (ClassCastException | ArrayStoreException e) {
                threw[0] = "threw";
            }
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return threw[0] + " " + switch (kind) {
            case "field" -> s.name;
            case "element" -> s.names[1];
            default -> s.updated;
        };
    }

    /** Two threads add in a spin lock that is freed by a plain, or an ordered, store. */
    public static String spinning(boolean ordered) throws InterruptedException {
        UpdateEdges s = new UpdateEdges();
        AtomicInteger lock = new AtomicInteger();
        Runnable adds = () -> {
            while (!lock.compareAndSet(0, 1)) {
                Thread.onSpinWait();
            }
            s.inside++;
            if (ordered) {
                lock.lazySet(0);
            } else {
                lock.setPlain(0);
            }
        };
        Thread a = new Thread(adds), b = new Thread(adds);
        a.start();
        b.start();
        a.join();
        b.join();
        return "done" + (ordered ? " " + s.inside : "");
    }
}

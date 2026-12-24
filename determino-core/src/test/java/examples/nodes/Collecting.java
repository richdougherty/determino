package examples.nodes;

import java.lang.management.ManagementFactory;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import nz.rd.determino.Guest;

/** Processes with garbage, a weak reference to some of it and a finalizer; one of them collects. */
public final class Collecting {
    private Collecting() {}

    /** Garbage that says so when it goes. */
    static final class Finalized {
        @Override
        @SuppressWarnings({"deprecation", "removal"})
        protected void finalize() {
            Guest.send("harness", System.getProperty("collecting") + ": finalized");
        }
    }

    private static WeakReference<Object> reference;

    private static void garbage(ReferenceQueue<Object> queue) {
        reference = new WeakReference<>(new Object(), queue);
        new Finalized();
    }

    public static void serve(String mode) throws Exception {
        String me = mode.equals("collects") ? "b" : "a";
        System.setProperty("collecting", me);
        ReferenceQueue<Object> queue = new ReferenceQueue<>();
        garbage(queue);
        if (mode.equals("collects")) {
            System.gc();
        } else {
            Guest.send("harness", "ready");
        }
        Reference<?> cleared = queue.remove(5000);
        long collections = ManagementFactory.getGarbageCollectorMXBeans().get(0).getCollectionCount();
        Guest.send("harness", me + ": " + (cleared != null ? "cleared" : "held") + ", " + collections + " collections");
    }
}

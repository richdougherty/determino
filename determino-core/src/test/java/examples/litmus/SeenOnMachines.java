package examples.litmus;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** Programs whose rare outcomes a real machine gave, too many departures away for a search. */
public class SeenOnMachines {
    int x;
    int y;
    int o0;
    int o1;
    int o2;
    int o3;

    private static final VarHandle X;
    private static final VarHandle Y;

    static {
        try {
            X = MethodHandles.lookup().findVarHandle(SeenOnMachines.class, "x", int.class);
            Y = MethodHandles.lookup().findVarHandle(SeenOnMachines.class, "y", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** The atomics see the second of two plain stores, then not the first: twice in 14.7 million on an Apple M4, JDK 21. */
    public static String atomicsBetweenTwoStores() throws InterruptedException {
        SeenOnMachines s = new SeenOnMachines();
        Thread atomics = new Thread(() -> {
            s.o0 = (int) X.getAndSet(s, 0);
            s.o1 = (int) X.getAndSetAcquire(s, 1);
            s.o2 = (int) Y.compareAndExchange(s, 1, 1);
        }, "atomics");
        Thread stores = new Thread(() -> {
            s.o3 = s.x;
            s.y = 2;
            s.x = 2;
        }, "stores");
        atomics.start();
        stores.start();
        atomics.join();
        stores.join();
        return s.o0 + " " + s.o1 + " " + s.o2 + " " + s.o3 + " " + s.x + " " + s.y;
    }
}

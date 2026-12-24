package examples;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** VarHandle access modes on a guest field and on array elements. */
public class VarHandleModes {
    static int data;
    volatile int flag; // Declared volatile, but a VarHandle's own mode is what counts.
    static final int[] slots = new int[4];

    private static final VarHandle FLAG;
    private static final VarHandle SLOT = MethodHandles.arrayElementVarHandle(int[].class);
    // as jboss-threads makes its handles: ConstantBootstraps called directly
    private static final VarHandle FLAG_CB = java.lang.invoke.ConstantBootstraps.fieldVarHandle(
            MethodHandles.lookup(), "flag", VarHandle.class, VarHandleModes.class, int.class);

    static {
        try {
            FLAG = MethodHandles.lookup().findVarHandle(VarHandleModes.class, "flag", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** Publishes data through the flag. @param store set/setOpaque/setRelease/setVolatile; @param load get/getOpaque/getAcquire/getVolatile */
    public static int publish(String store, String load) throws InterruptedException {
        VarHandleModes m = new VarHandleModes();
        Thread writer = new Thread(() -> {
            data = 42;
            switch (store) {
                case "setRelease" -> FLAG.setRelease(m, 1);
                case "setVolatile" -> FLAG.setVolatile(m, 1);
                case "setOpaque" -> FLAG.setOpaque(m, 1);
                default -> FLAG.set(m, 1);
            }
        });
        writer.start();
        while (load(m, load) == 0) {
            Thread.onSpinWait();
        }
        int seen = data;
        writer.join();
        return seen;
    }

    private static int load(VarHandleModes m, String load) {
        return switch (load) {
            case "getAcquire" -> (int) FLAG.getAcquire(m);
            case "getVolatile" -> (int) FLAG.getVolatile(m);
            case "getOpaque" -> (int) FLAG.getOpaque(m);
            default -> (int) FLAG.get(m);
        };
    }

    /** {@link #counter()} through a handle from ConstantBootstraps.fieldVarHandle. */
    public static int counterConstantBootstraps() throws InterruptedException {
        VarHandleModes m = new VarHandleModes();
        Runnable work = () -> {
            for (int i = 0; i < 10; i++) {
                int v;
                do {
                    v = (int) FLAG_CB.getVolatile(m);
                } while (!FLAG_CB.compareAndSet(m, v, v + 1));
            }
        };
        Thread a = new Thread(work);
        Thread b = new Thread(work);
        a.start();
        b.start();
        a.join();
        b.join();
        return m.flag;
    }

    /** CAS'd increments through the VarHandle: never lose an update. */
    public static int counter() throws InterruptedException {
        VarHandleModes m = new VarHandleModes();
        Runnable work = () -> {
            for (int i = 0; i < 10; i++) {
                int v;
                do {
                    v = (int) FLAG.getVolatile(m);
                } while (!FLAG.compareAndSet(m, v, v + 1));
            }
        };
        Thread a = new Thread(work);
        Thread b = new Thread(work);
        a.start();
        b.start();
        a.join();
        b.join();
        return m.flag; // A direct read of the same location.
    }

    /** Publishing through an array element with release/acquire. */
    public static int arrayPublish() throws InterruptedException {
        Thread writer = new Thread(() -> {
            data = 42;
            SLOT.setRelease(slots, 2, 1);
        });
        writer.start();
        while ((int) SLOT.getAcquire(slots, 2) == 0) {
            Thread.onSpinWait();
        }
        int seen = data;
        writer.join();
        return seen;
    }
}

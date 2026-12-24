package examples.litmus;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** Programs in which one thing alone orders two threads: a volatile read-modify-write, the end of a constructor. */
public class OneRow {
    static int data;
    static int flag;
    private static final VarHandle FLAG;

    static {
        try {
            FLAG = MethodHandles.lookup().findStaticVarHandle(OneRow.class, "flag", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }


    /** Published by one volatile read-modify-write, taken by another. */
    public static String volatileRmw() throws InterruptedException {
        Thread t = new Thread(() -> {
            data = 1;
            FLAG.getAndSet(1);
        });
        t.start();
        int taken = (int) FLAG.getAndAdd(0);
        int seen = data;
        t.join();
        return taken + " " + seen;
    }

    static Holder shared;

    static final class Holder {
        final int f;

        Holder() {
            f = 1;
        }
    }

    /** An object with a final field, published without synchronisation: null, or its field. */
    public static String finalField() throws InterruptedException {
        Thread t = new Thread(() -> shared = new Holder());
        t.start();
        Holder h = shared;
        String seen = h == null ? "null" : String.valueOf(h.f);
        t.join();
        return seen;
    }
}

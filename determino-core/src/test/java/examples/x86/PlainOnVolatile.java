package examples.x86;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** Plain accesses, by a {@link VarHandle}, of a field declared volatile: to C2 they are plain ones, and may move. */
public class PlainOnVolatile {
    int x;
    volatile int flag;

    private static final VarHandle FLAG;
    private static final VarHandle X;

    static {
        try {
            FLAG = MethodHandles.lookup().findVarHandle(PlainOnVolatile.class, "flag", int.class);
            X = MethodHandles.lookup().findVarHandle(PlainOnVolatile.class, "x", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static String run(PlainOnVolatile s, Runnable writer, int[] seen, Runnable reader) throws InterruptedException {
        Thread w = new Thread(writer);
        Thread r = new Thread(reader);
        w.start();
        r.start();
        w.join();
        r.join();
        return seen[0] + " " + seen[1];
    }

    /** The reader reads the flag plainly, then x. */
    public static String plainRead() throws InterruptedException {
        PlainOnVolatile s = new PlainOnVolatile();
        int[] seen = new int[2];
        return run(s, () -> {
            s.x = 1;
            s.flag = 1;
        }, seen, () -> {
            int f = (int) FLAG.get(s);
            int x = s.x;
            seen[0] = f;
            seen[1] = x;
        });
    }

    /** The writer writes x, then the flag plainly. */
    public static String plainWrite() throws InterruptedException {
        PlainOnVolatile s = new PlainOnVolatile();
        int[] seen = new int[2];
        return run(s, () -> {
            s.x = 1;
            FLAG.set(s, 1);
        }, seen, () -> {
            int f = s.flag;
            int x = s.x;
            seen[0] = f;
            seen[1] = x;
        });
    }

    /** Both by the field's own instructions, which are volatile. */
    public static String volatileBoth() throws InterruptedException {
        PlainOnVolatile s = new PlainOnVolatile();
        int[] seen = new int[2];
        return run(s, () -> {
            s.x = 1;
            s.flag = 1;
        }, seen, () -> {
            int f = s.flag;
            int x = s.x;
            seen[0] = f;
            seen[1] = x;
        });
    }

    /** Reads of the flag alone, plain and volatile by turns, against a write of each kind: one variable, one order. */
    public static String oneField() throws InterruptedException {
        PlainOnVolatile s = new PlainOnVolatile();
        int[] seen = new int[2];
        String[] all = new String[1];
        run(s, () -> {
            FLAG.set(s, 1);
            s.flag = 2;
        }, seen, () -> {
            int a = (int) FLAG.get(s);
            int b = s.flag;
            int c = (int) FLAG.get(s);
            all[0] = a <= b && b <= c ? "in order" : a + " " + b + " " + c;
        });
        return all[0];
    }

    /** A thread sees its own writes, whichever way it makes and reads them. */
    public static String ownWrites() {
        PlainOnVolatile s = new PlainOnVolatile();
        FLAG.set(s, 1);
        int a = s.flag;
        s.flag = 2;
        int b = (int) FLAG.get(s);
        FLAG.set(s, 3);
        return a + " " + b + " " + (int) FLAG.get(s);
    }

    /** An instruction's read of a plain field, then a handle's. */
    public static String fieldThenHandle() throws InterruptedException {
        PlainOnVolatile s = new PlainOnVolatile();
        int[] seen = new int[2];
        return run(s, () -> s.x = 1, seen, () -> {
            int a = s.x;
            int b = (int) X.get(s);
            seen[0] = a;
            seen[1] = b;
        });
    }

    /** A handle's read of a plain field, then an instruction's. */
    public static String handleThenField() throws InterruptedException {
        PlainOnVolatile s = new PlainOnVolatile();
        int[] seen = new int[2];
        return run(s, () -> s.x = 1, seen, () -> {
            int a = (int) X.get(s);
            int b = s.x;
            seen[0] = a;
            seen[1] = b;
        });
    }

    /** Waits for the flag with the handle's plain get, which C2 compiles to one read, or with its opaque one. */
    public static void spin(boolean plain) throws InterruptedException {
        PlainOnVolatile s = new PlainOnVolatile();
        Thread waiter = new Thread(() -> {
            while ((plain ? (int) FLAG.get(s) : (int) FLAG.getOpaque(s)) == 0) {}
        });
        waiter.start();
        s.flag = 1;
        waiter.join();
    }
}

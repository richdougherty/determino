package examples.jmm;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicInteger;
import sun.misc.Unsafe;

/**
 * Threads that store to one variable and update it, in every mode, as a string says: {@code "p1 a2|c13 o"} is a thread that
 * stores 1 plainly and adds 2, and one that swaps 1 for 3 and reads. It returns what each operation did, and what is left.
 */
public final class OneVariable {
    private static final VarHandle X, ELEMENT = MethodHandles.arrayElementVarHandle(int[].class);
    private static final Unsafe UNSAFE;
    private static final long AT;

    static {
        try {
            X = MethodHandles.lookup().findVarHandle(OneVariable.class, "x", int.class);
            var f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            UNSAFE = (Unsafe) f.get(null);
            AT = UNSAFE.objectFieldOffset(OneVariable.class.getDeclaredField("x"));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    int x;
    final int[] array = new int[2];
    final AtomicInteger atomic = new AtomicInteger();

    private OneVariable() {}

    public static String run(String how, String program) throws InterruptedException {
        OneVariable v = new OneVariable();
        String[] threads = program.split("\\|");
        String[] did = new String[threads.length];
        Thread[] running = new Thread[threads.length];
        for (int t = 0; t < threads.length; t++) {
            int me = t;
            running[t] = new Thread(() -> {
                StringBuilder out = new StringBuilder();
                for (String op : threads[me].split(" ")) {
                    int a = op.length() > 1 ? op.charAt(1) - '0' : 0, b = op.length() > 2 ? op.charAt(2) - '0' : 0;
                    out.append(switch (how) {
                        case "handle" -> v.handle(op.charAt(0), a, b);
                        case "array" -> v.array(op.charAt(0), a, b);
                        case "atomic" -> v.atomic(op.charAt(0), a, b);
                        default -> v.unsafe(op.charAt(0), a, b);
                    });
                }
                did[me] = out.toString();
            });
        }
        for (Thread t : running) {
            t.start();
        }
        for (Thread t : running) {
            t.join();
        }
        return String.join("|", did) + " " + switch (how) {
            case "array" -> v.array[1];
            case "atomic" -> v.atomic.get();
            default -> v.x;
        };
    }

    private String handle(char op, int a, int b) {
        switch (op) {
            case 'p' -> x = a;
            case 'q' -> X.setOpaque(this, a);
            case 'r' -> X.setRelease(this, a);
            case 'v' -> X.setVolatile(this, a);
            case 'a' -> { return "a" + (int) X.getAndAdd(this, a); }
            case 'e' -> { return "e" + (int) X.getAndSetAcquire(this, a); }
            case 'f' -> { return "f" + (int) X.getAndSetRelease(this, a); }
            case 'c' -> { return "c" + X.compareAndSet(this, a, b); }
            case 'w' -> { return "w" + X.weakCompareAndSetPlain(this, a, b); }
            default -> { return "o" + (int) X.getOpaque(this); }
        }
        return "";
    }

    private String array(char op, int a, int b) {
        switch (op) {
            case 'p' -> array[1] = a;
            case 'q' -> ELEMENT.setOpaque(array, 1, a);
            case 'r' -> ELEMENT.setRelease(array, 1, a);
            case 'v' -> ELEMENT.setVolatile(array, 1, a);
            case 'a' -> { return "a" + (int) ELEMENT.getAndAdd(array, 1, a); }
            case 'e' -> { return "e" + (int) ELEMENT.getAndSetAcquire(array, 1, a); }
            case 'f' -> { return "f" + (int) ELEMENT.getAndSetRelease(array, 1, a); }
            case 'c' -> { return "c" + ELEMENT.compareAndSet(array, 1, a, b); }
            case 'w' -> { return "w" + ELEMENT.weakCompareAndSetPlain(array, 1, a, b); }
            default -> { return "o" + (int) ELEMENT.getOpaque(array, 1); }
        }
        return "";
    }

    private String atomic(char op, int a, int b) {
        switch (op) {
            case 'p' -> atomic.setPlain(a);
            case 'q' -> atomic.setOpaque(a);
            case 'r' -> atomic.lazySet(a);
            case 'v' -> atomic.set(a);
            case 'a' -> { return "a" + atomic.getAndAdd(a); }
            case 'e' -> { return "e" + atomic.getAndSet(a); }
            case 'f' -> { return "f" + atomic.getAndUpdate(n -> a); }
            case 'c' -> { return "c" + atomic.compareAndSet(a, b); }
            case 'w' -> { return "w" + atomic.weakCompareAndSetPlain(a, b); }
            default -> { return "o" + atomic.getOpaque(); }
        }
        return "";
    }

    private String unsafe(char op, int a, int b) {
        switch (op) {
            case 'p', 'q' -> UNSAFE.putInt(this, AT, a);
            case 'r' -> UNSAFE.putOrderedInt(this, AT, a);
            case 'v' -> UNSAFE.putIntVolatile(this, AT, a);
            case 'a' -> { return "a" + UNSAFE.getAndAddInt(this, AT, a); }
            case 'e', 'f' -> { return "e" + UNSAFE.getAndSetInt(this, AT, a); }
            case 'c', 'w' -> { return "c" + UNSAFE.compareAndSwapInt(this, AT, a, b); }
            default -> { return "o" + UNSAFE.getIntVolatile(this, AT); }
        }
        return "";
    }
}

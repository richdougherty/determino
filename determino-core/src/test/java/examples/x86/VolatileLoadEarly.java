package examples.x86;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

/** Plain and volatile reads in a row, and two threads that can tell in which order they were made ({@code VolatileLoadEarlyTest}). */
public class VolatileLoadEarly {
    static class S {
        int a, b, o0, o1;
        volatile int v, w;
    }

    interface Actor {
        int at(S s);
    }

    static String two(Actor first, Actor second) throws Exception {
        S s = new S();
        Thread t0 = new Thread(() -> s.o0 = first.at(s)), t1 = new Thread(() -> s.o1 = second.at(s));
        t0.start();
        t1.start();
        t0.join();
        t1.join();
        return s.o0 + " " + s.o1;
    }

    static final VarHandle V;

    static {
        try {
            V = MethodHandles.lookup().findVarHandle(S.class, "v", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static int writes(S s) {
        s.v = 1;
        s.a = 1;
        return 0;
    }

    public static String plainThenVolatile() throws Exception {
        return two(s -> { int y = s.a; return y * 10 + s.v; }, VolatileLoadEarly::writes);
    }

    public static String plainBetweenTwoReads() throws Exception {
        return two(s -> { int x = s.v; int y = s.a; return x * 100 + y * 10 + s.v; }, VolatileLoadEarly::writes);
    }

    public static String plainThenGetVolatile() throws Exception {
        return two(s -> { int y = s.a; return y * 10 + (int) V.getVolatile(s); }, VolatileLoadEarly::writes);
    }

    /** A sequence lock whose reader has no fence before it checks the sequence again: "torn" is what it must not return. */
    public static String sequenceLock() throws Exception {
        String[] read = {"retry"};
        two(
                s -> {
                    int before = s.v, a = s.a, b = s.b;
                    if (before % 2 == 0 && s.v == before) {
                        read[0] = a == b ? "whole" : "torn";
                    }
                    return 0;
                },
                s -> { s.v = 1; s.a = 1; s.b = 1; s.v = 2; return 0; });
        return read[0];
    }

    /** The same, with the fence. */
    public static String sequenceLockFenced() throws Exception {
        String[] read = {"retry"};
        two(
                s -> {
                    int before = s.v, a = s.a, b = s.b;
                    VarHandle.loadLoadFence();
                    if (before % 2 == 0 && s.v == before) {
                        read[0] = a == b ? "whole" : "torn";
                    }
                    return 0;
                },
                s -> { s.v = 1; VarHandle.fullFence(); s.a = 1; s.b = 1; s.v = 2; return 0; });
        return read[0];
    }

    /** The sequence is an AtomicInteger, set, and read by get. */
    public static String atomicSequence() throws Exception {
        String[] read = {"retry"};
        AtomicInteger seq = new AtomicInteger();
        two(
                s -> {
                    int before = seq.get(), a = s.a, b = s.b;
                    if (before % 2 == 0 && seq.get() == before) {
                        read[0] = a == b ? "whole" : "torn";
                    }
                    return 0;
                },
                s -> { seq.set(1); s.a = 1; s.b = 1; seq.set(2); return 0; });
        return read[0];
    }

    /** Changed by a locked instruction. */
    public static String plainThenCounter() throws Exception {
        AtomicInteger n = new AtomicInteger();
        return two(s -> { int y = s.a; return y * 10 + n.get(); }, s -> { n.incrementAndGet(); s.a = 1; return 0; });
    }

    /** A volatile read between two plain ones doesn't let them change places, though it may go ahead of the first. */
    public static String acrossAVolatile() throws Exception {
        return two(s -> { int y = s.b; int x = s.v; return y * 100 + x * 10 + s.a; }, s -> { s.v = 1; s.a = 1; s.w = 1; s.b = 1; return 0; });
    }

    /** An array's elements are read by a VarHandle. */
    public static String plainThenArray() throws Exception {
        AtomicIntegerArray n = new AtomicIntegerArray(1);
        return two(s -> { int y = s.a; return y * 10 + n.get(0); }, s -> { n.set(0, 1); s.a = 1; return 0; });
    }

    /** Two atomics, each thread setting its own and then reading the other's. */
    public static String atomicDekker() throws Exception {
        AtomicInteger v = new AtomicInteger(), w = new AtomicInteger();
        return two(s -> { v.set(1); int y = s.a; return w.get() + y; }, s -> { w.set(1); int y = s.b; return v.get() + y; });
    }

    public static String dekker() throws Exception {
        return two(s -> { s.v = 1; int y = s.a; return s.w + y; }, s -> { s.w = 1; int y = s.b; return s.v + y; });
    }

    public static String published() throws Exception {
        return two(s -> { int z = s.b; int x = s.v; return x * 10 + s.a + z; }, s -> { s.a = 1; s.v = 1; return 0; });
    }

    public static String locked() throws Exception {
        return two(
                s -> { synchronized (s) { int y = s.a; return y * 10 + s.v; } },
                s -> { synchronized (s) { return writes(s); } });
    }
}

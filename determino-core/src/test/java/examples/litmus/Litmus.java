package examples.litmus;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/**
 * Classic memory-model litmus tests, as small Java programs. Each starts its threads, joins them,
 * and returns the values its reads saw. Which outcomes each memory model allows is in
 * {@code LitmusTest}. Names follow the herd/diy conventions: SB (store buffering), MP (message
 * passing), LB (load buffering), IRIW (independent reads of independent writes), WRC (write-to-read
 * causality), CoRR (read-read coherence), 2+2W (two writers, two locations).
 */
public final class Litmus {
    private Litmus() {}

    /** Plain shared fields; {@code vx}/{@code vy} are volatile; {@code p} holds a published object. */
    static final class Shared {
        int x;
        int y;
        volatile int vx;
        volatile int vy;
        Box p;
        Box q;
        long l;
        volatile long vl;
        double d;
        final long[] la = new long[1];
        int r1 = -1;
        int r2 = -1;
        int r3 = -1;
        int r4 = -1;
        /** Written only by the programs that use them, so with no constant elsewhere for load buffering to promise. */
        int f;
        int z;
        int ca;
        int cb;
        int k;
        int fa;
        int fb;
        /** Written by the pending-load programs only, between a read and its use. */
        int pa;
        int pb;
        volatile Escaping escaped;
        VolatileBox vb;
    }

    /** A class with no final field whose constructor writes a volatile field, then a plain one. */
    static final class VolatileBox {
        volatile int v;
        int a;

        VolatileBox() {
            v = 1;
            a = 1;
        }
    }

    static final class Box {
        int f;

        Box() {}

        Box(int f) {
            this.f = f;
        }
    }

    static final VarHandle X;
    static final VarHandle Y;
    static final VarHandle P;
    static final VarHandle Q;
    static final VarHandle L;

    static {
        try {
            MethodHandles.Lookup l = MethodHandles.lookup();
            X = l.findVarHandle(Shared.class, "x", int.class);
            Y = l.findVarHandle(Shared.class, "y", int.class);
            P = l.findVarHandle(Shared.class, "p", Box.class);
            Q = l.findVarHandle(Shared.class, "q", Box.class);
            L = l.findVarHandle(Shared.class, "l", long.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static void run(Runnable... threads) throws InterruptedException {
        Thread[] ts = new Thread[threads.length];
        for (int i = 0; i < threads.length; i++) {
            ts[i] = new Thread(threads[i], "T" + (i + 1));
        }
        for (Thread t : ts) {
            t.start();
        }
        for (Thread t : ts) {
            t.join();
        }
    }

    public static String SB() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; s.r1 = s.y; }, () -> { s.y = 1; s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    public static String SB_volatile() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.vx = 1; s.r1 = s.vy; }, () -> { s.vy = 1; s.r2 = s.vx; });
        return s.r1 + " " + s.r2;
    }

    /** Store buffering with full fences between each store and load. */
    public static String SB_fullFence() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; VarHandle.fullFence(); s.r1 = s.y; }, () -> { s.y = 1; VarHandle.fullFence(); s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    /**
     * Store buffering with only a release fence between each store and load. Release fences don't
     * order a store before a later load, so the JMM (and x86, where the fence is a no-op) allow
     * 0 0; HotSpot's ARM mapping of releaseFence is a full DMB ISH, which forbids it.
     */
    public static String SB_releaseFence() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; VarHandle.releaseFence(); s.r1 = s.y; }, () -> { s.y = 1; VarHandle.releaseFence(); s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    static final ThreadLocal<int[]> LOCAL = ThreadLocal.withInitial(() -> new int[1]);
    static final InheritableThreadLocal<String> INHERITED = new InheritableThreadLocal<>();

    /**
     * Store buffering with thread-confined calls between each store and load: a thread local's get and set, the
     * thread's name. They synchronise with no other thread, so order nothing: 0 0 as for SB.
     */
    public static String SB_threadLocal() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; LOCAL.get()[0]++; INHERITED.set("a"); s.r1 = s.y; },
                () -> { s.y = 1; Thread.currentThread().getName(); INHERITED.get(); s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    /** Store buffering with each store in a synchronized block, on a lock of its thread's own. */
    public static String SB_unlock() throws InterruptedException {
        return storesUnderLocks(new Object(), new Object());
    }

    /** {@link #SB_unlock} with locks that have been waited on. */
    public static String SB_inflatedUnlock() throws InterruptedException {
        return storesUnderLocks(waitedOn(), waitedOn());
    }

    private static String storesUnderLocks(Object a, Object b) throws InterruptedException {
        Shared s = new Shared();
        run(() -> { synchronized (a) { s.x = 1; } s.r1 = s.y; }, () -> { synchronized (b) { s.y = 1; } s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    private static Object waitedOn() throws InterruptedException {
        Object o = new Object();
        synchronized (o) {
            o.wait(1);
        }
        return o;
    }

    /** Message passing with the writer's first store under a lock that has been waited on. */
    public static String MP_inflatedUnlock() throws InterruptedException {
        Shared s = new Shared();
        Object a = waitedOn();
        run(() -> { synchronized (a) { s.x = 1; } s.y = 1; }, () -> { s.r1 = s.y; s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    /** Two increments under one lock that has been waited on, read after both. */
    public static String INC_inflated() throws InterruptedException {
        Shared s = new Shared();
        Object a = waitedOn();
        Runnable inc = () -> { synchronized (a) { s.x++; } };
        run(inc, inc);
        return "" + s.x;
    }

    /** Store buffering with the end of a nested synchronized block between each store and load. */
    public static String SB_nestedUnlock() throws InterruptedException {
        Shared s = new Shared();
        Object a = new Object(), b = new Object();
        run(() -> { synchronized (a) { synchronized (a) { s.x = 1; } s.r1 = s.y; } },
                () -> { synchronized (b) { synchronized (b) { s.y = 1; } s.r2 = s.x; } });
        return s.r1 + " " + s.r2;
    }

    /** Message passing with the end of a nested synchronized block between the writer's stores; the reader's are in order. */
    public static String MP_nestedUnlock() throws InterruptedException {
        Shared s = new Shared();
        Object a = new Object();
        run(() -> { synchronized (a) { synchronized (a) { s.x = 1; } s.y = 1; } },
                () -> { s.r1 = s.y; VarHandle.fullFence(); s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    /** Message passing with a thread local's get between the reader's loads: no fence, so 1 0 as for MP. */
    public static String MP_threadLocal() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; s.y = 1; }, () -> { s.r1 = s.y; LOCAL.get(); s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    /**
     * Store buffering with release stores and acquire loads: release/acquire doesn't order a release before a later
     * acquire of another location, so the JMM allows {@code 0 0}; AArch64's LDAR after STLR forbids it.
     */
    public static String SB_releaseAcquire() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { X.setRelease(s, 1); s.r1 = (int) Y.getAcquire(s); }, () -> { Y.setRelease(s, 1); s.r2 = (int) X.getAcquire(s); });
        return s.r1 + " " + s.r2;
    }

    /**
     * Store buffering with volatile stores ({@code setVolatile}) and acquire loads: an acquire load is not a volatile
     * one, so not in the total order of volatile accesses, and the JMM allows {@code 0 0}; x86's volatile store is
     * fenced and AArch64's LDAR after STLR is ordered, so both forbid it. The LMAX Disruptor's jcstress test
     * {@code SequenceStressVarHandle.SetVolatileDekker} expects it forbidden.
     */
    public static String SB_volatileStoreAcquireLoad() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { X.setVolatile(s, 1); s.r1 = (int) Y.getAcquire(s); }, () -> { Y.setVolatile(s, 1); s.r2 = (int) X.getAcquire(s); });
        return s.r1 + " " + s.r2;
    }

    /**
     * Store buffering through the LMAX Disruptor's {@code Sequence}: {@code setVolatile} is a release fence, a plain
     * store and a full fence; {@code get} is a plain load and an acquire fence. The full fence between each store and
     * load forbids {@code 0 0} under every model, the JMM's letter too.
     */
    public static String SB_sequenceFences() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { VarHandle.releaseFence(); s.x = 1; VarHandle.fullFence(); s.r1 = s.y; VarHandle.acquireFence(); },
                () -> { VarHandle.releaseFence(); s.y = 1; VarHandle.fullFence(); s.r2 = s.x; VarHandle.acquireFence(); });
        return s.r1 + " " + s.r2;
    }

    /**
     * A seqlock with release stores of the sequence ({@code x}) and acquire loads of it: the writer makes the sequence
     * odd, writes the data ({@code y}), then makes it even; the reader reads the sequence, the data, and the sequence
     * again, and trusts the data if both reads give the same even value. {@code 0 1 0} is new data that the reader
     * takes as the old (it saw no write): a release orders only what comes before it, so the data store can be seen
     * before the odd sequence, and an acquire orders only what comes after it, so the data load can be satisfied after
     * the second sequence load. The JMM and ARM allow it; x86 keeps stores in order and loads in order.
     */
    public static String SEQLOCK_releaseAcquire() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { X.setRelease(s, 1); Y.setOpaque(s, 1); X.setRelease(s, 2); },
                () -> { s.r1 = (int) X.getAcquire(s); s.r2 = (int) Y.getOpaque(s); s.r3 = (int) X.getAcquire(s); });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /**
     * A seqlock as Boehm's "Can seqlocks get along with programming language memory models?" (2012) writes it: a
     * release fence after the odd sequence store, and an acquire fence before the reader's second sequence load. The
     * fences synchronise through the data, so a reader that saw new data sees the odd sequence: {@code 0 1 0} is
     * forbidden under every model.
     */
    public static String SEQLOCK_fences() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { X.setOpaque(s, 1); VarHandle.releaseFence(); Y.setOpaque(s, 1); X.setRelease(s, 2); },
                () -> { s.r1 = (int) X.getAcquire(s); s.r2 = (int) Y.getOpaque(s); VarHandle.acquireFence(); s.r3 = (int) X.getOpaque(s); });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /**
     * {@link #SEQLOCK_fences} without the reader's acquire fence: the data load can be satisfied after the second
     * sequence load, so {@code 0 1 0} comes back under the JMM and ARM. x86 keeps loads in order.
     */
    public static String SEQLOCK_noReaderFence() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { X.setOpaque(s, 1); VarHandle.releaseFence(); Y.setOpaque(s, 1); X.setRelease(s, 2); },
                () -> { s.r1 = (int) X.getAcquire(s); s.r2 = (int) Y.getOpaque(s); s.r3 = (int) X.getOpaque(s); });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    public static String MP() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; s.y = 1; }, () -> { s.r1 = s.y; s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    public static String MP_volatile() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; s.vy = 1; }, () -> { s.r1 = s.vy; s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    public static String MP_releaseAcquire() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; Y.setRelease(s, 1); }, () -> { s.r1 = (int) Y.getAcquire(s); s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    /** Message passing through a read-modify-write flag in release mode, read by an acquire load. */
    public static String MP_releaseRmw() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; Y.getAndAddRelease(s, 1); }, () -> { s.r1 = (int) Y.getAcquire(s); s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    /** The same with a plain read-modify-write ({@code weakCompareAndSetPlain}): it orders nothing. */
    public static String MP_plainRmw() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; Y.weakCompareAndSetPlain(s, 0, 1); }, () -> { s.r1 = (int) Y.getAcquire(s); s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    /** A release store read by an acquire read-modify-write ({@code getAndAddAcquire}) on the reader's side. */
    public static String MP_acquireRmw() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; Y.setRelease(s, 1); }, () -> { s.r1 = (int) Y.getAndAddAcquire(s, 0); s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    /** The same with a release read-modify-write on the reader's side: its read doesn't acquire. */
    public static String MP_releaseRmwReader() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; Y.setRelease(s, 1); }, () -> { s.r1 = (int) Y.getAndAddRelease(s, 0); s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    /**
     * A release store, then a plain read-modify-write of the flag by a third thread: an acquire read of what that wrote
     * still synchronises with the release (C11's release sequence; on ARM, multi-copy atomicity).
     */
    public static String MP_releaseSequence() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; Y.setRelease(s, 1); }, () -> Y.weakCompareAndSetPlain(s, 1, 2), () -> {
            s.r1 = (int) Y.getAcquire(s);
            s.r2 = s.x;
        });
        return s.r1 + " " + s.r2;
    }

    /** Two plain compare-and-sets from 0 to 1: each is atomic, so exactly one succeeds. */
    public static String RMW_plainAtomic() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.r1 = Y.weakCompareAndSetPlain(s, 0, 1) ? 1 : 0, () -> s.r2 = Y.weakCompareAndSetPlain(s, 0, 1) ? 1 : 0);
        return s.r1 + " " + s.r2;
    }

    /**
     * Message passing with plain writes and volatile reads (VarHandle {@code getVolatile}): the writes aren't
     * synchronisation actions, so the volatile reads may see them out of order (jcstress
     * {@code AdvancedJMM_01_SynchronizedBarriers}, without the locks).
     */
    public static String MP_volatileReader() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; s.y = 1; }, () -> { s.r1 = (int) Y.getVolatile(s); s.r2 = (int) X.getVolatile(s); });
        return s.r1 + " " + s.r2;
    }

    /**
     * {@link #MP_volatileReader} with each write in a block of its own on one lock ({@code AdvancedJMM_01}): HotSpot
     * coarsens the two blocks into one, and the reader takes no lock.
     */
    public static String MP_lockedWriterVolatileReader() throws InterruptedException {
        Shared s = new Shared();
        run(() -> {
            synchronized (s) {
                s.x = 1;
            }
            synchronized (s) {
                s.y = 1;
            }
        }, () -> { s.r1 = (int) Y.getVolatile(s); s.r2 = (int) X.getVolatile(s); });
        return s.r1 + " " + s.r2;
    }

    /**
     * {@link #MP_lockedWriterVolatileReader} with a plain store between the blocks: C2 coarsens across it (nothing
     * between them is a call or a barrier), so {@code 1 0} again (jcstress-style probe on HotSpot 21, x86_64).
     */
    public static String MP_lockedWriterPlainBetween() throws InterruptedException {
        Shared s = new Shared();
        run(() -> {
            synchronized (s) {
                s.x = 1;
            }
            s.z = 1;
            synchronized (s) {
                s.y = 1;
            }
        }, () -> { s.r1 = (int) Y.getVolatile(s); s.r2 = (int) X.getVolatile(s); });
        return s.r1 + " " + s.r2;
    }

    /** The same with a volatile store between: a barrier, so the blocks stay apart. */
    public static String MP_lockedWriterVolatileBetween() throws InterruptedException {
        Shared s = new Shared();
        run(() -> {
            synchronized (s) {
                s.x = 1;
            }
            s.vx = 1;
            synchronized (s) {
                s.y = 1;
            }
        }, () -> { s.r1 = (int) Y.getVolatile(s); s.r2 = (int) X.getVolatile(s); });
        return s.r1 + " " + s.r2;
    }

    /** The same with a call C2 doesn't inline between: the blocks stay apart. */
    public static String MP_lockedWriterCallBetween() throws InterruptedException {
        Shared s = new Shared();
        run(() -> {
            synchronized (s) {
                s.x = 1;
            }
            s.k = big(s.k);
            synchronized (s) {
                s.y = 1;
            }
        }, () -> { s.r1 = (int) Y.getVolatile(s); s.r2 = (int) X.getVolatile(s); });
        return s.r1 + " " + s.r2;
    }

    /**
     * A block per iteration of a loop: C2 unrolls the loop and coarsens the iterations' blocks (Shipilev, "JVM Anatomy
     * Quark #1: Lock Coarsening and Loops"), so the writes of two iterations may be reordered.
     */
    public static String MP_lockedWriterLoop() throws InterruptedException {
        Shared s = new Shared();
        run(() -> {
            for (int i = 0; i < 2; i++) {
                synchronized (s) {
                    if (i == 0) {
                        s.x = 1;
                    } else {
                        s.y = 1;
                    }
                }
            }
        }, () -> { s.r1 = (int) Y.getVolatile(s); s.r2 = (int) X.getVolatile(s); });
        return s.r1 + " " + s.r2;
    }

    /** Message passing with a release fence on the writer and an acquire fence on the reader. */
    public static String MP_fences() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; VarHandle.releaseFence(); s.y = 1; }, () -> { s.r1 = s.y; VarHandle.acquireFence(); s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    /** Message passing with a store-store fence on the writer and a load-load fence on the reader. */
    public static String MP_storeStoreLoadLoad() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; VarHandle.storeStoreFence(); s.y = 1; }, () -> { s.r1 = s.y; VarHandle.loadLoadFence(); s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    /**
     * Message passing, the writer fenced, the reader's second load under a branch on its first: C2 may schedule the load
     * above the branch (a jcstress-style probe on HotSpot 21, x86_64, shows {@code 1 0} with C2's scheduling stressed).
     */
    public static String MP_controlReader() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; VarHandle.releaseFence(); s.y = 1; }, () -> {
            int a = s.y;
            s.r1 = a;
            s.r2 = a == 1 ? s.x : -1;
        });
        return s.r1 + " " + s.r2;
    }

    /** The same, the branch a null check of a published reference, the load not through it. */
    public static String MP_nullCheckReader() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; VarHandle.releaseFence(); s.p = new Box(1); }, () -> {
            Box b = s.p;
            s.r1 = b == null ? 0 : 1;
            s.r2 = b != null ? s.x : -1;
        });
        return s.r1 + " " + s.r2;
    }

    /** Message passing with a fence on the writer only: the reader's loads may still reorder. */
    public static String MP_writerFenceOnly() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; VarHandle.releaseFence(); s.y = 1; }, () -> { s.r1 = s.y; s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    /**
     * Publishing an object with a release store; the reader reads the reference plainly and reads
     * through it (an address dependency). r1 = 1 if it saw the object, r2 = what its field held.
     */
    public static String MP_releaseDependency() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { Box b = new Box(); b.f = 1; P.setRelease(s, b); }, () -> {
            Box b = s.p;
            s.r1 = b == null ? 0 : 1;
            s.r2 = b == null ? -1 : b.f;
        });
        return s.r1 + " " + s.r2;
    }

    /**
     * {@link #MP_releaseDependency} with the reference passed on: T2 reads it plainly and stores it plainly elsewhere,
     * and T3 reads it from there and reads through it. T2's store depends on its read by data, so it is ordered after
     * it, and T3's read through the reference after T2's store (ISA2 with a release and dependencies: ARMv8, POWER and
     * RISC-V forbid it, as x86 does).
     */
    public static String WRC_releaseDependency() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { Box b = new Box(); b.f = 1; P.setRelease(s, b); }, () -> s.q = s.p, () -> {
            Box b = s.q;
            s.r1 = b == null ? 0 : 1;
            s.r2 = b == null ? -1 : b.f;
        });
        return s.r1 + " " + s.r2;
    }

    /**
     * As {@code ConcurrentSkipListMap}'s {@code unlinkNode} then {@code doPut}: T2 reads a released reference plainly,
     * compare-and-sets it into another field, reads that field back (its own write) and reads through what it got.
     * The read back is ordered after the first read by data;rfi (ARMv8's dob, the Linux kernel model's dep;rfi).
     */
    public static String MP_releaseDependencyPassedOn() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { Box b = new Box(); b.f = 1; P.setRelease(s, b); }, () -> {
            Box p = s.p;
            if (p != null) {
                Q.compareAndSet(s, (Box) null, p);
            }
            Box b = s.q;
            s.r1 = b == null ? 0 : 1;
            s.r2 = b == null ? -1 : b.f;
        });
        return s.r1 + " " + s.r2;
    }

    /** The same with a plain store: unsafe publication, even with the reader's dependency. */
    public static String MP_plainDependency() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { Box b = new Box(); b.f = 1; s.p = b; }, () -> {
            Box b = s.p;
            s.r1 = b == null ? 0 : 1;
            s.r2 = b == null ? -1 : b.f;
        });
        return s.r1 + " " + s.r2;
    }

    /**
     * An object built by its constructor and published by a plain store (jcstress {@code BasicJMM_08_Finals.PlainInit}):
     * r2 = 0 is a partly built object. HotSpot on x86 shows it, as C2 may schedule the publishing store first.
     */
    public static String MP_plainInit() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.p = new Box(1), () -> {
            Box b = s.p;
            s.r1 = b == null ? 0 : 1;
            s.r2 = b == null ? -1 : b.f;
        });
        return s.r1 + " " + s.r2;
    }

    /**
     * Message passing with a lock on a fresh object between the writes and between the reads (jcstress
     * {@code AdvancedJMM_14_SynchronizedAreNotFences}): no other thread can take those locks, so they order nothing.
     * HotSpot elides them (escape analysis) and shows {@code 1 0} on x86.
     */
    public static String MP_unsharedLocks() throws InterruptedException {
        Shared s = new Shared();
        run(() -> {
            s.x = 1;
            synchronized (new Object()) {
                // Nothing.
            }
            s.y = 1;
        }, () -> {
            s.r1 = s.y;
            synchronized (new Object()) {
                // Nothing.
            }
            s.r2 = s.x;
        });
        return s.r1 + " " + s.r2;
    }

    /** A small class of the program's, whose constructor keeps {@code this} to itself: C2 inlines it, and its escape analysis sees through it. */
    static final class Lock {
        int n;

        Lock(int n) {
            this.n = n;
        }
    }

    /** A class whose constructor lets {@code this} go (into a static): escape analysis keeps its locks. */
    static final class LeakyLock {
        static LeakyLock last;

        LeakyLock() {
            last = this;
        }
    }

    /**
     * {@link #MP_unsharedLocks} with locks on objects of a program class, made with a constructor C2 inlines (jcstress
     * {@code AdvancedJMM_14}'s locks need not be {@code Object}s: escape analysis takes any object it sees all of).
     */
    public static String MP_unsharedLocksProgramClass() throws InterruptedException {
        Shared s = new Shared();
        run(() -> {
            s.x = 1;
            Lock l = new Lock(1);
            synchronized (l) {
                l.n++;
            }
            s.y = 1;
        }, () -> {
            s.r1 = s.y;
            synchronized (new Lock(2)) {
                // Nothing.
            }
            s.r2 = s.x;
        });
        return s.r1 + " " + s.r2;
    }

    /** {@link #MP_unsharedLocks} with locks on arrays made in the method. */
    public static String MP_unsharedLocksArray() throws InterruptedException {
        Shared s = new Shared();
        run(() -> {
            s.x = 1;
            int[] a = new int[1];
            synchronized (a) {
                a[0] = a.length;
            }
            s.y = 1;
        }, () -> {
            s.r1 = s.y;
            synchronized (new Object[2]) {
                // Nothing.
            }
            s.r2 = s.x;
        });
        return s.r1 + " " + s.r2;
    }

    /** The same with objects whose constructor publishes them: they escape, so the locks stay (a shared monitor). */
    public static String MP_escapingLocks() throws InterruptedException {
        Shared s = new Shared();
        run(() -> {
            s.x = 1;
            synchronized (new LeakyLock()) {
                // Nothing.
            }
            s.y = 1;
        }, () -> {
            s.r1 = s.y;
            synchronized (LeakyLock.last == null ? new Object() : LeakyLock.last) {
                // Nothing.
            }
            s.r2 = s.x;
        });
        return s.r1 + " " + s.r2;
    }

    /**
     * Message passing where each access is in its own {@code synchronized} block on one shared monitor: the blocks
     * may be coarsened, but mutual exclusion still orders them, so {@code 1 0} is forbidden everywhere.
     */
    public static String MP_lockedBoth() throws InterruptedException {
        Shared s = new Shared();
        run(() -> {
            synchronized (s) {
                s.x = 1;
            }
            synchronized (s) {
                s.y = 1;
            }
        }, () -> {
            synchronized (s) {
                s.r1 = s.y;
            }
            synchronized (s) {
                s.r2 = s.x;
            }
        });
        return s.r1 + " " + s.r2;
    }

    /**
     * {@link #MP_unsharedLocks} with one lock both threads share (made outside them, so never elided): the reader
     * that saw {@code y} locks after the writer unlocked, and sees {@code x}.
     */
    public static String MP_sharedLock() throws InterruptedException {
        Shared s = new Shared();
        Object lock = new Object();
        run(() -> {
            s.x = 1;
            synchronized (lock) {
                // Nothing.
            }
            s.y = 1;
        }, () -> {
            s.r1 = s.y;
            synchronized (lock) {
                // Nothing.
            }
            s.r2 = s.x;
        });
        return s.r1 + " " + s.r2;
    }

    /**
     * The reader reads an object's field through a reference it loaded <em>before</em> (from
     * {@code p}), while also loading the same object from a release store (from {@code q}). The
     * field read depends only on the first load, so it may still be stale: r1 = 1 (saw the
     * release), r2 = 0. Telling these apart needs dependencies tracked per load, not per object.
     */
    public static String MP_otherReference() throws InterruptedException {
        Shared s = new Shared();
        Box o = new Box();
        s.p = o;
        run(() -> { o.f = 1; Q.setRelease(s, o); }, () -> {
            Box old = s.p;
            Box fresh = s.q;
            s.r1 = fresh == null ? 0 : 1;
            s.r2 = old.f;
        });
        return s.r1 + " " + s.r2;
    }

    /** {@link #MP_otherReference}, with the last read in a method of its own: dependencies must cross the call. */
    public static String MP_otherReferenceCall() throws InterruptedException {
        Shared s = new Shared();
        Box o = new Box();
        s.p = o;
        run(() -> { o.f = 1; Q.setRelease(s, o); }, () -> {
            Box old = s.p;
            Box fresh = s.q;
            s.r1 = fresh == null ? 0 : 1;
            s.r2 = readF(old);
        });
        return s.r1 + " " + s.r2;
    }

    private static int readF(Box b) {
        return b.f;
    }

    /** The same through a call: the callee's read is ordered by the argument's loads only. */
    public static String MP_releaseDependencyCall() throws InterruptedException {
        Shared s = new Shared();
        Box o = new Box();
        run(() -> { o.f = 1; Q.setRelease(s, o); }, () -> {
            Box fresh = s.q;
            s.r1 = fresh == null ? 0 : 1;
            s.r2 = fresh == null ? 0 : readF(fresh);
        });
        return s.r1 + " " + s.r2;
    }

    /**
     * {@link #MP_releaseDependencyCall} through a lambda (a JDK interface call): nothing hands the
     * argument's view over, and the callee must fall back to what carried the object, not to nothing.
     */
    public static String MP_releaseDependencyLambda() throws InterruptedException {
        Shared s = new Shared();
        Box o = new Box();
        java.util.function.ToIntFunction<Box> read = Litmus::readF;
        run(() -> { o.f = 1; Q.setRelease(s, o); }, () -> {
            Box fresh = s.q;
            s.r1 = fresh == null ? 0 : 1;
            s.r2 = fresh == null ? 0 : read.applyAsInt(fresh);
        });
        return s.r1 + " " + s.r2;
    }

    /**
     * {@link #LB}, with each thread reading its location twice first: both second reads may still
     * be satisfied early (a thread that has read a location may read a promise of it).
     */
    public static String LB_bothAfterRead() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r3 = s.x; s.r1 = s.x; s.y = 1; }, () -> { s.r4 = s.y; s.r2 = s.y; s.x = 1; });
        return s.r3 + " " + s.r1 + " " + s.r4 + " " + s.r2;
    }

    /**
     * {@link #LB} with an acquire fence between each thread's load and store: the fence orders the load before the
     * store, so neither load can be satisfied late, by the other thread's store. {@code 1 1} is forbidden everywhere.
     */
    public static String LB_acquireFenced() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; VarHandle.acquireFence(); s.y = 1; }, () -> { s.r2 = s.y; VarHandle.acquireFence(); s.x = 1; });
        return s.r1 + " " + s.r2;
    }

    /**
     * {@link #LB} with a volatile read between each thread's load and store: the volatile read is an acquire, which
     * orders what follows it, not the load before it, so {@code 1 1} is still allowed under the JMM and ARM. (Hence
     * {@code StampedLock.validate}'s acquire fence before its read of the state.)
     */
    public static String LB_volatileReadBetween() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; s.r3 = s.vx; s.y = 1; }, () -> { s.r2 = s.y; s.r4 = s.vy; s.x = 1; });
        return s.r1 + " " + s.r2;
    }

    public static String LB() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.x; s.y = 1; }, () -> { s.r2 = s.y; s.x = 1; });
        return s.r1 + " " + s.r2;
    }

    /**
     * Load buffering where each thread writes what it read (a data dependency): {@code 1 1} would be a value out of
     * thin air. Other methods here store the constant 1 to both fields, so promises of it exist.
     */
    public static String LB_data() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { int r = s.x; s.r1 = r; s.y = r; }, () -> { int r = s.y; s.r2 = r; s.x = r; });
        return s.r1 + " " + s.r2;
    }

    /**
     * Load buffering where each write depends on the read before it (by control): the outcome
     * 1 1 would need each write to justify the other, a value out of thin air. Forbidden by the
     * JMM's causality rules and by ARM.
     */
    public static String LB_control() throws InterruptedException {
        Shared s = new Shared();
        run(() -> {
            int r = s.x;
            s.r1 = r;
            if (r == 1) {
                s.y = 1;
            }
        }, () -> {
            int r = s.y;
            s.r2 = r;
            if (r == 1) {
                s.x = 1;
            }
        });
        return s.r1 + " " + s.r2;
    }

    public static String IRIW() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.x = 1, () -> s.y = 1,
                () -> { s.r1 = s.x; s.r2 = s.y; }, () -> { s.r3 = s.y; s.r4 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3 + " " + s.r4;
    }

    public static String IRIW_volatile() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.vx = 1, () -> s.vy = 1,
                () -> { s.r1 = s.vx; s.r2 = s.vy; }, () -> { s.r3 = s.vy; s.r4 = s.vx; });
        return s.r1 + " " + s.r2 + " " + s.r3 + " " + s.r4;
    }

    /** IRIW with release writes and acquire reads: not sequentially consistent under the JMM. */
    public static String IRIW_acquire() throws InterruptedException {
        Shared s = new Shared();
        run(() -> X.setRelease(s, 1), () -> Y.setRelease(s, 1),
                () -> { s.r1 = (int) X.getAcquire(s); s.r2 = (int) Y.getAcquire(s); },
                () -> { s.r3 = (int) Y.getAcquire(s); s.r4 = (int) X.getAcquire(s); });
        return s.r1 + " " + s.r2 + " " + s.r3 + " " + s.r4;
    }

    /** IRIW with a full fence between each reader's reads: forbidden wherever fences are SC (C++20, every CPU). */
    public static String IRIW_fences() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.x = 1, () -> s.y = 1,
                () -> { s.r1 = s.x; VarHandle.fullFence(); s.r2 = s.y; },
                () -> { s.r3 = s.y; VarHandle.fullFence(); s.r4 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3 + " " + s.r4;
    }

    /** WRC with a full fence in the middle thread and the last: what the middle thread read before its fence, the last reads at least. */
    public static String WRC_fences() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.x = 1, () -> { s.r1 = s.x; VarHandle.fullFence(); s.y = 1; }, () -> { s.r2 = s.y; VarHandle.fullFence(); s.r3 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /** WRC with a release fence in the middle thread and an acquire fence in the last. */
    public static String WRC_releaseAcquireFences() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.x = 1, () -> { s.r1 = s.x; VarHandle.releaseFence(); s.y = 1; }, () -> { s.r2 = s.y; VarHandle.acquireFence(); s.r3 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /** RWC (read-to-write causality) with full fences: T2 reads x then y, T3 writes y then reads x. */
    public static String RWC_fences() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.x = 1, () -> { s.r1 = s.x; VarHandle.fullFence(); s.r2 = s.y; }, () -> { s.y = 1; VarHandle.fullFence(); s.r3 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /**
     * Store buffering with volatile accesses on one side and opaque ones around a full fence on the other: a full
     * fence is sequentially consistent with volatile accesses (VarHandle's fullFence; Lea), so {@code 0 0} is
     * forbidden.
     */
    public static String SB_volatileVsFence() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { X.setVolatile(s, 1); s.r1 = (int) Y.getVolatile(s); }, () -> { Y.setOpaque(s, 1); VarHandle.fullFence(); s.r2 = (int) X.getOpaque(s); });
        return s.r1 + " " + s.r2;
    }

    /**
     * Store buffering with a volatile store then a plain load on one side, a full fence on the other. On POWER the
     * volatile store has its barrier before it ({@code lwsync; st}) and none after, so the plain load may pass it:
     * {@code 0 0} allowed. On ARMv7 HotSpot puts a {@code DMB} after it, and on x86 an {@code mfence}: forbidden.
     */
    public static String SB_volatileStorePlainLoad() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.vx = 1; s.r1 = s.y; }, () -> { s.y = 1; VarHandle.fullFence(); s.r2 = s.vx; });
        return s.r1 + " " + s.r2;
    }

    /**
     * Publication of an object whose constructor writes a volatile field and then a plain one, through a plain field,
     * read through the reference. Nothing in the JMM orders the plain field before the publication; HotSpot's PPC64
     * port puts its constructor barrier ({@code lwsync}) after a constructor that wrote a volatile field, which does.
     */
    public static String MP_volatileConstructor() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.vb = new VolatileBox(), () -> {
            VolatileBox b = s.vb;
            s.r1 = b == null ? -1 : b.a;
        });
        return String.valueOf(s.r1);
    }

    public static String WRC() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.x = 1, () -> { s.r1 = s.x; s.y = s.r1; }, () -> { s.r2 = s.y; s.r3 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /**
     * WRC where the middle thread's write doesn't depend on its read: T2 may make y = 1 visible
     * before its read of x is done (ARM), so T3 (with a load-load fence) can see y = 1 but x = 0.
     */
    public static String WRC_independent() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.x = 1, () -> { s.r1 = s.x; s.y = 1; }, () -> { s.r2 = s.y; VarHandle.loadLoadFence(); s.r3 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /** WRC where the middle thread writes what it read: a data dependency orders the write after the read. */
    public static String WRC_data() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.x = 1, () -> { int r = s.x; s.r1 = r; s.y = r; }, () -> { s.r2 = s.y; VarHandle.loadLoadFence(); s.r3 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /** WRC where the middle thread writes only if it read 1: a control dependency orders the write after the read. */
    public static String WRC_control() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.x = 1, () -> {
            int r = s.x;
            s.r1 = r;
            if (r == 1) {
                s.y = 1;
            }
        }, () -> { s.r2 = s.y; VarHandle.loadLoadFence(); s.r3 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /** One thread spins on a plain flag until another sets it. A JIT may hoist the read out of the loop. */
    public static String Spin() throws InterruptedException {
        Shared s = new Shared();
        run(() -> {
            while (s.x == 0) {
                // Spin.
            }
            s.r1 = 1;
        }, () -> s.x = 1);
        return String.valueOf(s.r1);
    }

    /** The same, on a volatile flag: no JIT may hoist that read. */
    public static String Spin_volatile() throws InterruptedException {
        Shared s = new Shared();
        run(() -> {
            while (s.vx == 0) {
                // Spin.
            }
            s.r1 = 1;
        }, () -> s.vx = 1);
        return String.valueOf(s.r1);
    }

    /** The same, with a call in the loop: a call the JIT doesn't inline forces the flag to be read again. */
    public static String Spin_call() throws InterruptedException {
        Shared s = new Shared();
        run(() -> {
            while (s.x == 0) {
                Thread.yield();
            }
            s.r1 = 1;
        }, () -> s.x = 1);
        return String.valueOf(s.r1);
    }

    /** Small: C2 inlines it, so a loop calling it is one loop to the compiler. */
    static int small(int a) {
        return a + 1;
    }

    /** Larger than C2 inlines at a hot call (FreqInlineSize, 325 bytes of bytecode): a call it makes. */
    static int big(int a) {
        int r = a;
        r = r * 31 + 0;
        r = r * 31 + 1;
        r = r * 31 + 2;
        r = r * 31 + 3;
        r = r * 31 + 4;
        r = r * 31 + 5;
        r = r * 31 + 6;
        r = r * 31 + 0;
        r = r * 31 + 1;
        r = r * 31 + 2;
        r = r * 31 + 3;
        r = r * 31 + 4;
        r = r * 31 + 5;
        r = r * 31 + 6;
        r = r * 31 + 0;
        r = r * 31 + 1;
        r = r * 31 + 2;
        r = r * 31 + 3;
        r = r * 31 + 4;
        r = r * 31 + 5;
        r = r * 31 + 6;
        r = r * 31 + 0;
        r = r * 31 + 1;
        r = r * 31 + 2;
        r = r * 31 + 3;
        r = r * 31 + 4;
        r = r * 31 + 5;
        r = r * 31 + 6;
        r = r * 31 + 0;
        r = r * 31 + 1;
        r = r * 31 + 2;
        r = r * 31 + 3;
        r = r * 31 + 4;
        r = r * 31 + 5;
        r = r * 31 + 6;
        r = r * 31 + 0;
        r = r * 31 + 1;
        r = r * 31 + 2;
        r = r * 31 + 3;
        r = r * 31 + 4;
        r = r * 31 + 5;
        r = r * 31 + 6;
        r = r * 31 + 0;
        r = r * 31 + 1;
        r = r * 31 + 2;
        r = r * 31 + 3;
        r = r * 31 + 4;
        r = r * 31 + 5;
        r = r * 31 + 6;
        r = r * 31 + 0;
        r = r * 31 + 1;
        r = r * 31 + 2;
        r = r * 31 + 3;
        r = r * 31 + 4;
        r = r * 31 + 5;
        r = r * 31 + 6;
        r = r * 31 + 0;
        r = r * 31 + 1;
        r = r * 31 + 2;
        r = r * 31 + 3;
        return r;
    }

    /** Recursive: C2 inlines one level of a recursion, and calls the rest. */
    static int recursive(int n) {
        return n <= 0 ? 0 : 1 + recursive(n - 1);
    }

    /** {@link #Spin} with a call C2 inlines in the loop: it can spin forever once compiled (HotSpot 21 on x86_64 does). */
    public static String Spin_smallCall() throws InterruptedException {
        Shared s = new Shared();
        run(() -> {
            int a = 0;
            while (s.x == 0) {
                a = small(a);
            }
            s.r1 = 1;
            s.r2 = a;
        }, () -> s.x = 1);
        return String.valueOf(s.r1);
    }

    /** {@link #Spin} with a call C2 doesn't inline (too big): the flag is read again after it, so it never hangs. */
    public static String Spin_bigCall() throws InterruptedException {
        Shared s = new Shared();
        run(() -> {
            int a = 0;
            while (s.x == 0) {
                a = big(a);
            }
            s.r1 = 1;
            s.r2 = a;
        }, () -> s.x = 1);
        return String.valueOf(s.r1);
    }

    /** {@link #Spin} with a recursive call: past the level C2 inlines it is a call, so it never hangs. */
    public static String Spin_recursiveCall() throws InterruptedException {
        Shared s = new Shared();
        run(() -> {
            int a = 0;
            while (s.x == 0) {
                a += recursive(3);
            }
            s.r1 = 1;
            s.r2 = a;
        }, () -> s.x = 1);
        return String.valueOf(s.r1);
    }

    /**
     * {@link #Spin} with calls into JDK code C2 inlines or intrinsifies and that never synchronises ({@code Math.max},
     * {@code Integer.valueOf}, {@code ArrayList.get}, {@code String.charAt}, {@code System.nanoTime}): no barrier, so it
     * can spin forever (HotSpot 21 on x86_64 does, with each).
     */
    public static String Spin_jdkCalls() throws InterruptedException {
        Shared s = new Shared();
        java.util.List<Integer> list = new java.util.ArrayList<>(java.util.List.of(1, 2));
        run(() -> {
            long a = 0;
            String str = "spin";
            while (s.x == 0) {
                a += Math.max(list.get(1), Integer.valueOf(str.charAt(1)));
            }
            s.r1 = 1;
            s.l = a;
        }, () -> s.x = 1);
        return String.valueOf(s.r1);
    }

    /** {@link #Spin} reading the clock: {@code System.nanoTime} is an intrinsic that touches no memory, so it can spin forever. */
    public static String Spin_nanoTime() throws InterruptedException {
        Shared s = new Shared();
        run(() -> {
            long a = 0;
            while (s.x == 0) {
                a += System.nanoTime() & 1;
            }
            s.r1 = 1;
            s.l = a;
        }, () -> s.x = 1);
        return String.valueOf(s.r1);
    }

    /** An object that publishes itself (a volatile store) before it writes its final field. */
    static final class Escaping {
        final int f;

        Escaping(Shared s) {
            s.escaped = this;
            f = 1;
        }
    }

    /**
     * A spin on a final field read through an escaped {@code this}: to C2 it is a plain load (it trusts the finals of
     * a few JDK classes only), kept in a register, so the spin can hang (HotSpot 21 on x86_64 does).
     */
    public static String Spin_finalEscaped() throws InterruptedException {
        Shared s = new Shared();
        run(() -> {
            Escaping e;
            do {
                e = s.escaped;
            } while (e == null);
            while (e.f == 0) {
                // Spin.
            }
            s.r1 = 1;
        }, () -> new Escaping(s));
        return String.valueOf(s.r1);
    }

    /**
     * A thread counting in a field, alone: plainly ({@code x}), and as JCTools keeps its indices, a plain read then a
     * release store ({@code y}, {@code setRelease}). A compiler that keeps a field in a register stores to the
     * register too: each loop's reads see its own stores, so both reach 3, compiled or not.
     */
    public static String Count_own() {
        Shared s = new Shared();
        for (int i = 0; i < 3; i++) {
            s.x = s.x + 1;
            Y.setRelease(s, s.y + 1);
        }
        return s.x + " " + s.y;
    }

    /**
     * The same, spinning on an opaque read ({@code getOpaque}): opaque accesses make progress, so no JIT may hoist it
     * (jcstress {@code BasicJMM_04_Progress.OpaqueSpin}: a hang is forbidden).
     */
    public static String Spin_opaque() throws InterruptedException {
        Shared s = new Shared();
        run(() -> {
            while ((int) X.getOpaque(s) == 0) {
                // Spin.
            }
            s.r1 = 1;
        }, () -> X.setOpaque(s, 1));
        return String.valueOf(s.r1);
    }

    /** Two reads of one location by one thread: can the second see an older write than the first? */
    public static String CoRR() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.x = 1, () -> { s.r1 = s.x; s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    /**
     * {@link #CoRR} through two references to one object (jcstress {@code BasicJMM_05_Coherence.SameRead}): C2 doesn't
     * prove them equal and may reorder the loads, so HotSpot on x86 shows {@code 1 0}.
     */
    public static String CoRR_alias() throws InterruptedException {
        Shared s = new Shared();
        Box b = new Box();
        s.p = b;
        s.q = b;
        run(() -> b.f = 1, () -> {
            Box h1 = s.p;
            Box h2 = s.q;
            s.r1 = h1.f;
            s.r2 = h2.f;
        });
        return s.r1 + " " + s.r2;
    }

    /** {@link #CoRR_alias} with a load-load fence between the reads: no compiler moves the second above the first. */
    public static String CoRR_aliasFenced() throws InterruptedException {
        Shared s = new Shared();
        Box b = new Box();
        s.p = b;
        s.q = b;
        run(() -> b.f = 1, () -> {
            Box h1 = s.p;
            Box h2 = s.q;
            s.r1 = h1.f;
            VarHandle.loadLoadFence();
            s.r2 = h2.f;
        });
        return s.r1 + " " + s.r2;
    }

    /** The same with opaque reads and writes, which are coherent (jcstress {@code AdvancedJMM_03_NonMCA_Coherence}). */
    public static String CoRR_opaque() throws InterruptedException {
        Shared s = new Shared();
        run(() -> X.setOpaque(s, 1), () -> { s.r1 = (int) X.getOpaque(s); s.r2 = (int) X.getOpaque(s); });
        return s.r1 + " " + s.r2;
    }

    /**
     * Each thread writes a location and reads it back: a thread's read never goes behind its own write, so if each
     * saw the other's write, the two writes would each be before the other in coherence order ({@code 2 1}).
     */
    public static String CoWR() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; s.r1 = s.x; }, () -> { s.x = 2; s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    /**
     * Two writers, two locations, opposite orders; the final values are read after joining. {@code 1 1} puts each
     * location's second store first in its coherence order: one of them is placed before a store already made.
     */
    public static String TwoPlusTwoW() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; s.y = 2; }, () -> { s.y = 1; s.x = 2; });
        return s.x + " " + s.y;
    }

    /** {@link #TwoPlusTwoW} with each thread's second store a release ({@code STLR} on ARM, ordered after the first). */
    public static String TwoPlusTwoW_release() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; Y.setRelease(s, 2); }, () -> { s.y = 1; X.setRelease(s, 2); });
        return s.x + " " + s.y;
    }

    /**
     * A plain {@code long} written while another thread reads it: on a 32-bit JVM the write may be two 32-bit halves
     * (JLS 17.7), and the read may see one half written: {@code -4294967296} (the high half) or {@code 4294967295}.
     */
    public static String Tear_plainLong() throws InterruptedException {
        Shared s = new Shared();
        long[] r = new long[1];
        run(() -> s.l = -1L, () -> r[0] = s.l);
        return String.valueOf(r[0]);
    }

    /** {@link #Tear_plainLong} with a volatile {@code long}: never torn. */
    public static String Tear_volatileLong() throws InterruptedException {
        Shared s = new Shared();
        long[] r = new long[1];
        run(() -> s.vl = -1L, () -> r[0] = s.vl);
        return String.valueOf(r[0]);
    }

    /** {@link #Tear_plainLong} through {@code setOpaque}/{@code getOpaque}: atomic, as every access mode above plain. */
    public static String Tear_opaqueLong() throws InterruptedException {
        Shared s = new Shared();
        long[] r = new long[1];
        run(() -> L.setOpaque(s, -1L), () -> r[0] = (long) L.getOpaque(s));
        return String.valueOf(r[0]);
    }

    /** An element of a {@code long[]}, likewise. */
    public static String Tear_arrayElement() throws InterruptedException {
        Shared s = new Shared();
        long[] r = new long[1];
        run(() -> s.la[0] = -1L, () -> r[0] = s.la[0]);
        return String.valueOf(r[0]);
    }

    /** A plain {@code double}: its bits torn as a {@code long}'s. The result is the bits read, as a {@code long}. */
    public static String Tear_double() throws InterruptedException {
        Shared s = new Shared();
        double[] r = new double[1];
        run(() -> s.d = Double.longBitsToDouble(-1L), () -> r[0] = s.d);
        return String.valueOf(Double.doubleToRawLongBits(r[0]));
    }

    /**
     * Two writers, {@code 0x1_00000001} and {@code 0x2_00000002}, read after both: the halves of two writes combined,
     * {@code 0x1_00000002} ({@code 4294967298}) or {@code 0x2_00000001} ({@code 8589934593}).
     */
    public static String Tear_twoWriters() throws InterruptedException {
        Shared s = new Shared();
        run(() -> s.l = 0x1_0000_0001L, () -> s.l = 0x2_0000_0002L);
        return String.valueOf(s.l);
    }

    /** {@link #TwoPlusTwoW} with volatile stores: sequentially consistent. */
    public static String TwoPlusTwoW_volatile() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.vx = 1; s.vy = 2; }, () -> { s.vy = 1; s.vx = 2; });
        return s.vx + " " + s.vy;
    }
    /**
     * Load buffering of computed values: each write is of a value computed from a read of a third location
     * ({@code k}, never written), not from its thread's first read, so {@code 1 1} is allowed (JMM, ARM). No store of the
     * program writes a constant to {@code ca} or {@code cb}, so the models, which promise only constants, don't reach
     * it: LitmusTest.loadBufferingOfComputedValues records the gap.
     */
    public static String LB_computed() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.r1 = s.ca; s.cb = s.k + 1; }, () -> { s.r2 = s.cb; s.ca = s.k + 1; });
        return s.r1 + " " + s.r2;
    }

    /**
     * {@link #LB_computed} with each read kept in a local until after its thread's store ({@code int r = ca; cb = k + 1;
     * r1 = r;}): the load's first use comes after the store, so with {@code pendingLoads()} it may be read there, after
     * the other thread's store, and {@code 1 1} is reached with no value guessed. In {@link #LB_computed} the store of
     * the value read ({@code r1 = ca}) is its use, and nothing comes between.
     */
    public static String LB_computedLocal() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { int r = s.ca; s.cb = s.k + 1; s.r1 = r; }, () -> { int r = s.cb; s.ca = s.k + 1; s.r2 = r; });
        return s.r1 + " " + s.r2;
    }

    /**
     * {@link #LB_data} with a store between each read and its use: a pending load passes the store, but is read before
     * the write of its value, which depends on it, so {@code 1 1} is still a value out of thin air.
     */
    public static String LB_dataPending() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { int r = s.x; s.pa = 1; s.r1 = r; s.y = r; }, () -> { int r = s.y; s.pb = 1; s.r2 = r; s.x = r; });
        return s.r1 + " " + s.r2;
    }

    /** {@link #LB_control} with a store between each read and its use, as {@link #LB_dataPending}: {@code 1 1} is thin air. */
    public static String LB_controlPending() throws InterruptedException {
        Shared s = new Shared();
        run(() -> {
            int r = s.x;
            s.pa = 1;
            s.r1 = r;
            if (r == 1) {
                s.y = 1;
            }
        }, () -> {
            int r = s.y;
            s.pb = 1;
            s.r2 = r;
            if (r == 1) {
                s.x = 1;
            }
        });
        return s.r1 + " " + s.r2;
    }

    /**
     * {@link #MP_volatile} with the plain read kept in a local past a store: a pending load is read later than it was
     * issued, never earlier, so it still comes after the volatile read and {@code 1 0} stays forbidden.
     */
    public static String MP_volatilePending() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; s.vy = 1; }, () -> {
            int a = s.vy;
            int b = s.x;
            s.pa = 1;
            s.r1 = a;
            s.r2 = b;
        });
        return s.r1 + " " + s.r2;
    }

    /** Load buffering of a value computed from constants in locals ({@code fa}, {@code fb} have no constant store). */
    public static String LB_folded() throws InterruptedException {
        Shared s = new Shared();
        run(() -> {
            s.r1 = s.fa;
            int v = 0;
            v++;
            s.fb = v;
        }, () -> {
            s.r2 = s.fb;
            int v = 2;
            v = v - 1;
            s.fa = v;
        });
        return s.r1 + " " + s.r2;
    }

    /**
     * Message passing with the volatile write first: a plain write after a volatile write may be seen before it (roach
     * motel: the plain store may move up into the volatile's region; ARM's {@code STLR} doesn't order a later
     * {@code STR}), even by a volatile read after the plain read. {@code 1 0}: allowed under the JMM and ARM.
     */
    public static String MP_volatileFirst() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.vx = 1; s.y = 1; }, () -> { s.r1 = s.y; s.r2 = s.vx; });
        return s.r1 + " " + s.r2;
    }

    /**
     * 2+2W with each thread's first write volatile ({@code setVolatile}) and its second plain ({@code set}) to the
     * location the other wrote volatile: {@code 1 1} puts a plain write before a volatile write in coherence order,
     * which the JMM allows (only volatile accesses are in the synchronisation order) and ARM too (an {@code STLR}
     * doesn't order a later {@code STR}).
     */
    public static String TwoPlusTwoW_volatileFirst() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { X.setVolatile(s, 1); Y.set(s, 2); }, () -> { Y.setVolatile(s, 1); X.set(s, 2); });
        return s.x + " " + s.y;
    }

    /**
     * Coherence order far from execution order: T2 writes {@code x = 4} after reading T1's flag, written after T1's
     * three writes of {@code x}, then reads {@code x} back and sees T1's first. {@code 1 1} needs {@code x = 4} before
     * all three in coherence order: allowed under the JMM (no happens-before) and ARM (T2's store doesn't depend on
     * its load).
     */
    public static String Co_deep() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; s.x = 2; s.x = 3; s.f = 1; }, () -> { s.r1 = s.f; s.x = 4; s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    /** {@link #Co_deep} with a release fence before the flag and an acquire fence after reading it: forbidden everywhere. */
    public static String Co_deepFenced() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; s.x = 2; s.x = 3; VarHandle.releaseFence(); s.f = 1; },
                () -> { s.r1 = s.f; VarHandle.acquireFence(); s.x = 4; s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    /** {@link #Co_deep} with a release fence before the flag only: allowed by the JMM and ARM (T2 acquires nothing). */
    public static String Co_deepReleaseOnly() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; s.x = 2; s.x = 3; VarHandle.releaseFence(); s.f = 1; }, () -> { s.r1 = s.f; s.x = 4; s.r2 = s.x; });
        return s.r1 + " " + s.r2;
    }

    /**
     * ISA2: T1 {@code x = 1}, full fence, {@code y = 1}; T2 reads {@code y} and writes {@code z} with what it read (a
     * data dependency); T3 reads {@code z}, load-load fence, reads {@code x}. {@code 1 1 0} is forbidden on ARM and on
     * a non-multi-copy-atomic ARMv7 (the fence's cumulativity reaches T2's dependent write); the JMM allows it
     * (nothing T2 or T3 does acquires).
     */
    public static String ISA2_data() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; VarHandle.fullFence(); s.y = 1; }, () -> { int r = s.y; s.r1 = r; s.z = r; },
                () -> { s.r2 = s.z; VarHandle.loadLoadFence(); s.r3 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /** {@link #ISA2_data} with T2's write independent of its read: allowed on ARM and ARMv7 too. */
    public static String ISA2_po() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; VarHandle.fullFence(); s.y = 1; }, () -> { s.r1 = s.y; s.z = 1; },
                () -> { s.r2 = s.z; VarHandle.loadLoadFence(); s.r3 = s.x; });
        return s.r1 + " " + s.r2 + " " + s.r3;
    }

    /** {@link #R} with a full fence in each thread: {@code 2 0} forbidden everywhere. */
    public static String R_fences() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; VarHandle.fullFence(); s.y = 1; }, () -> { s.y = 2; VarHandle.fullFence(); s.r1 = s.x; });
        return s.y + " " + s.r1;
    }

    /**
     * {@link #R} with volatile fields: {@code 2 0} is forbidden by the JMM (y = 1 before y = 2 in the synchronisation
     * order, so the read of x after y = 2 sees x = 1). On PPC64 HotSpot puts lwsync before a volatile store and sync
     * before a volatile load: R+lwsync+sync, which POWER allows (herd7's ppc.cat; open upstream as JDK-8262877).
     */
    public static String R_volatile() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.vx = 1; s.vy = 1; }, () -> { s.vy = 2; s.r1 = s.vx; });
        return s.vy + " " + s.r1;
    }

    /**
     * JDK-8262877's test (found by Shuyang Liu): T1 {@code vx = 2; r1 = vy}, T2 {@code vy = 1}, T3 {@code r2 = vy;
     * vx = 1}, T4 {@code r3 = vx; r4 = vx}. {@code 0 1 1 2} is forbidden by the JMM (its synchronisation order would
     * be cyclic). On PPC64 HotSpot leaves only an lwsync between T3's volatile load and volatile store, and herd7's
     * POWER model allows it; no PPC hardware has shown it.
     */
    public static String SC_volatileLoadStore() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.vx = 2; s.r1 = s.vy; }, () -> s.vy = 1, () -> { s.r2 = s.vy; s.vx = 1; },
                () -> { s.r3 = s.vx; s.r4 = s.vx; });
        return s.r1 + " " + s.r2 + " " + s.r3 + " " + s.r4;
    }

    /** {@link #R} with a release fence in T1 and a full one in T2: R+lwsync+sync on PPC64, allowed by POWER. */
    public static String R_releaseFullFence() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; VarHandle.releaseFence(); s.y = 1; }, () -> { s.y = 2; VarHandle.fullFence(); s.r1 = s.x; });
        return s.y + " " + s.r1;
    }

    /** R: T1 {@code x = 1; y = 1}, T2 {@code y = 2; r1 = x}: {@code 2 0} (y's final 2, T2 saw x = 0) is SB-like. */
    public static String R() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 1; s.y = 1; }, () -> { s.y = 2; s.r1 = s.x; });
        return s.y + " " + s.r1;
    }

    /** S: T1 {@code x = 2; y = 1}, T2 {@code r1 = y; x = 1}: {@code 2 1} (x's final 2 though T2 saw y = 1). */
    public static String S() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 2; s.y = 1; }, () -> { s.r1 = s.y; s.x = 1; });
        return s.x + " " + s.r1;
    }

    /** {@link #S} with a full fence in T1 and T2's write data-dependent on its read: forbidden on ARM and ARMv7. */
    public static String S_fenceData() throws InterruptedException {
        Shared s = new Shared();
        run(() -> { s.x = 2; VarHandle.fullFence(); s.y = 1; }, () -> { int r = s.y; s.r1 = r; s.x = r; });
        return s.x + " " + s.r1;
    }
}

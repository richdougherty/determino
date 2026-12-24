package examples;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Queue;
import java.util.Random;
import java.util.Set;
import java.util.Vector;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.AbstractQueuedSynchronizer;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.concurrent.locks.StampedLock;
import java.util.function.IntPredicate;
import java.util.function.Supplier;

/**
 * A small program written as text: threads apart by {@code |}, a daemon's starting with {@code !}, each a list of operations
 * apart by spaces, such as {@code "wx sl|!jn rx"}. What a thread saw is one line of output, at its end.
 */
public final class SmallProgram {
    private SmallProgram() {}

    static int px, py;
    static volatile int vx, vy;
    /** Never written: {@code z} reads it, a step that nothing sees. */
    static volatile int none;
    static final Object m1 = new Object(), m2 = new Object();
    static final AtomicInteger at = new AtomicInteger();
    static final StringBuffer sb = new StringBuffer();
    static Thread[] ts;

    static final ThreadLocal<Integer> tl = ThreadLocal.withInitial(() -> {
        at.incrementAndGet();
        return 7;
    });

    // A class each, so that a program pays only for what it uses.

    static class L {
        static final ReentrantLock l1 = new ReentrantLock();
        static final Condition c1 = l1.newCondition();
    }

    static class SE {
        static final Semaphore sem = new Semaphore(1);
    }

    static class LA {
        static final CountDownLatch latch = new CountDownLatch(1);
    }

    static class Q {
        static final BlockingQueue<Integer> q = new ArrayBlockingQueue<>(1);
    }

    static class M {
        static final ConcurrentHashMap<Integer, Integer> map = new ConcurrentHashMap<>();
    }

    static class RW {
        static final ReentrantReadWriteLock rw = new ReentrantReadWriteLock();
    }

    static class ST {
        static final StampedLock st = new StampedLock();
    }

    static class F {
        static final CompletableFuture<Integer> fut = new CompletableFuture<>();
    }

    /** Objects that threads share of JDK classes left outside, reached in other ways than by a call on their class. */
    static class C {
        static final Queue<Integer> queue = new ConcurrentLinkedQueue<>();
        static final Set<Integer> set = Collections.newSetFromMap(new ConcurrentHashMap<>());
        static final List<Integer> cow = new CopyOnWriteArrayList<>();
        static final List<Integer> view = Collections.unmodifiableList(cow);
        static final Queue<Integer> lifo = Collections.asLifoQueue(new ConcurrentLinkedDeque<>());
        static final List<Integer> sync = Collections.synchronizedList(new ArrayList<>());
        static final OwnQueue own = new OwnQueueOf();
        static final OwnVector vector = new OwnVector();
        static final Mutex mutex = new Mutex();
    }

    /** The program's interface, whose calls run a JDK class's code. */
    interface OwnQueue extends Queue<Integer> {}

    static class OwnQueueOf extends ConcurrentLinkedQueue<Integer> implements OwnQueue {}

    static class OwnVector extends Vector<Integer> {
        @Override
        public synchronized boolean add(Integer i) {
            return super.add(i) && super.size() > 1;
        }
    }

    static class Mutex extends AbstractQueuedSynchronizer {
        @Override
        protected boolean tryAcquire(int n) {
            return compareAndSetState(0, 1);
        }

        @Override
        protected boolean tryRelease(int n) {
            setState(0);
            return true;
        }

        boolean locked() {
            return getState() == 1;
        }
    }

    static class Init {
        static int v;

        static {
            v = vx;
            vy = 2;
        }
    }

    static class LateStart {
        static final Thread t = new Thread(() -> px = 5, "late");
    }

    static void p(int me, String s) {
        System.out.println(me + ":" + s);
    }

    public static void run(String text) {
        String[] threads = text.split("\\|");
        ts = new Thread[threads.length];
        for (int i = 0; i < threads.length; i++) {
            int me = i, other = (i + 1) % threads.length;
            boolean daemon = threads[i].startsWith("!");
            // A list, as an array's elements would be read from memory, a step each.
            List<String> ops = List.of(threads[i].substring(daemon ? 1 : 0).trim().split(" "));
            ts[i] = new Thread(
                    () -> {
                        StringBuilder saw = new StringBuilder();
                        try {
                            for (String o : ops) {
                                op(me, other, o, saw);
                            }
                        } catch (InterruptedException e) {
                            saw.append("!I");
                        }
                        if (saw.length() > 0) {
                            p(me, saw.toString());
                        }
                    },
                    "T" + i);
            ts[i].setDaemon(daemon);
        }
        for (Thread t : ts) {
            t.start();
        }
    }

    /**
     * One operation of thread {@code me}, which adds what it saw to {@code s}. Nothing shared is read but by the operation:
     * a step before each would hide one that should be a step and isn't.
     */
    private static void op(int me, int other, String o, StringBuilder s) throws InterruptedException {
        switch (o) {
            case "z" -> { if (none != 0) throw new AssertionError(); }
            case "wx" -> px = 1;
            case "wy" -> py = 1;
            case "rx" -> s.append(px);
            case "ry" -> s.append(py);
            case "wvx" -> vx = 1;
            case "wvy" -> vy = 1;
            case "rvx" -> s.append(vx);
            case "rvy" -> s.append(vy);
            case "inc" -> s.append(at.getAndIncrement());
            case "cas" -> s.append(at.compareAndSet(0, 5) ? 't' : 'f');
            case "get" -> s.append(at.get());
            case "sx" -> { synchronized (m1) { px++; } }
            case "srx" -> { synchronized (m1) { s.append(px); } }
            case "nest" -> { synchronized (m1) { synchronized (m2) { py = px + 1; } } }
            case "wait" -> { synchronized (m1) { m1.wait(); s.append('w'); } }
            case "waitT" -> { synchronized (m1) { m1.wait(5); s.append('w').append(px); } }
            case "ntf" -> { synchronized (m1) { m1.notify(); } }
            case "ntfA" -> { synchronized (m1) { m1.notifyAll(); } }
            case "lk" -> { L.l1.lock(); try { py++; } finally { L.l1.unlock(); } }
            case "tlk" -> { if (L.l1.tryLock()) { try { s.append(py); } finally { L.l1.unlock(); } } else s.append('L'); }
            case "tlkT" -> { if (L.l1.tryLock(3, TimeUnit.MILLISECONDS)) { try { s.append(py); } finally { L.l1.unlock(); } } else s.append('L'); }
            case "cw" -> { L.l1.lock(); try { L.c1.await(); s.append('c'); } finally { L.l1.unlock(); } }
            case "cs" -> { L.l1.lock(); try { L.c1.signal(); } finally { L.l1.unlock(); } }
            case "sa" -> { SE.sem.acquire(); s.append('a'); }
            case "sr" -> SE.sem.release();
            case "st" -> s.append(SE.sem.tryAcquire() ? 'A' : 'n');
            case "ld" -> LA.latch.countDown();
            case "la" -> { LA.latch.await(); s.append(vx); }
            case "lc" -> s.append(LA.latch.getCount());
            case "qp" -> { Q.q.put(me); }
            case "qt" -> s.append(Q.q.take());
            case "qo" -> s.append(Q.q.poll());
            case "qf" -> s.append(Q.q.offer(me));
            case "mp" -> s.append(M.map.putIfAbsent(1, me));
            case "mg" -> s.append(M.map.get(1));
            case "mc" -> s.append(M.map.computeIfAbsent(1, k -> vx + 10));
            case "mm" -> s.append(M.map.merge(1, 1, Integer::sum));
            case "rl" -> { RW.rw.readLock().lock(); try { s.append(px); } finally { RW.rw.readLock().unlock(); } }
            case "wl" -> { RW.rw.writeLock().lock(); try { px += 2; } finally { RW.rw.writeLock().unlock(); } }
            case "so" -> { long z = ST.st.tryOptimisticRead(); int v = py; s.append(ST.st.validate(z) ? "o" + v : "x"); }
            case "sw" -> { long z = ST.st.writeLock(); py = 4; ST.st.unlockWrite(z); }
            case "fc" -> s.append(F.fut.complete(me));
            case "fg" -> s.append(F.fut.join());
            case "fd" -> s.append(F.fut.isDone());
            case "ft" -> F.fut.thenAccept(v -> p(me, "then" + v + Thread.currentThread().getName()));
            case "pk" -> { LockSupport.park(); s.append('p').append(Thread.currentThread().isInterrupted()); }
            case "pkT" -> { LockSupport.parkNanos(1000); s.append('p').append(vx); }
            case "up" -> LockSupport.unpark(ts[other]);
            case "int" -> ts[other].interrupt();
            case "isI" -> s.append(Thread.interrupted());
            case "sl" -> Thread.sleep(2);
            case "jn" -> { ts[other].join(); s.append('j'); }
            case "jnT" -> { ts[other].join(1); s.append(ts[other].isAlive()); }
            case "al" -> s.append(ts[other].isAlive());
            case "gs" -> s.append(ts[other].getState());
            case "yl" -> Thread.yield();
            case "ini" -> s.append(Init.v);
            case "rini" -> s.append(vy);
            case "tl" -> s.append(tl.get());
            case "sbA" -> sb.append(me);
            case "sbR" -> s.append(sb);
            case "thr" -> throw new IllegalStateException("T" + me);
            case "exit" -> System.exit(me);
            case "hook" -> { try { Runtime.getRuntime().addShutdownHook(new Thread(() -> p(me, "hook" + vx + px))); } catch (IllegalStateException e) { s.append("noh"); } }
            case "pr" -> p(me, "pr");
            case "err" -> System.err.println(me + "e");
            case "prs" -> System.setProperty("k", "" + me);
            case "prg" -> s.append(System.getProperty("k"));
            case "rnd" -> s.append(new Random().nextInt(100));
            case "nt" -> s.append(System.nanoTime());
            case "ses" -> s.append(System.currentTimeMillis() % 1000);
            case "ueh" -> Thread.setDefaultUncaughtExceptionHandler((t, e) -> p(me, "ueh" + e.getMessage()));
            case "tn" -> ts[other].setName("N" + me);
            case "tg" -> s.append(Thread.currentThread().getName());
            case "stt" -> {
                try {
                    LateStart.t.start();
                } catch (IllegalThreadStateException e) {
                    s.append("started");
                }
            }
            case "ltj" -> LateStart.t.join();
            case "lta" -> s.append(LateStart.t.isAlive());
            case "ifa" -> { if (vx == 1) s.append(LateStart.t.isAlive()); }
            case "ifg" -> { if (vx == 1) s.append(ts[ts.length - 1].getState()); }
            case "ifl" -> { if (vx == 1) s.append(ts[ts.length - 1].isAlive()).append(vy); }
            case "ltg" -> s.append(LateStart.t.getState());
            case "sp" -> { Thread n = new Thread(() -> { vx = 3; p(me, "child" + px); }); n.start(); }
            case "spv" -> Thread.startVirtualThread(() -> { vx = 3; p(me, "v" + px); });
            case "hc" -> { synchronized (m2) { s.append(Thread.holdsLock(m1)); } }
            case "qro" -> { IntPredicate offer = C.queue::offer; s.append(offer.test(me)); }
            case "qrp" -> { Supplier<Integer> poll = C.queue::poll; s.append(poll.get()); }
            case "qal" -> Collections.addAll(C.queue, me, me + 10);
            case "qit" -> { Iterator<Integer> i = C.queue.iterator(); if (i.hasNext()) { s.append(i.next()); i.remove(); } }
            case "qcp" -> s.append(new ArrayList<>(C.queue));
            case "sta" -> s.append(C.set.add(1));
            case "str" -> s.append(C.set.remove(1));
            case "sts" -> s.append(C.set.size());
            case "cwa" -> C.cow.add(me);
            case "vws" -> s.append(C.view.size());
            case "lfa" -> C.lifo.add(me);
            case "lfp" -> s.append(C.lifo.poll());
            case "sya" -> C.sync.add(me);
            case "sys" -> { synchronized (C.sync) { s.append(C.sync.size()).append(C.sync.size()); } }
            case "syc" -> s.append(new ArrayList<>(C.sync));
            case "owa" -> C.own.add(me);
            case "owp" -> s.append(C.own.poll());
            case "vca" -> s.append(C.vector.add(me));
            case "vcs" -> s.append(C.vector);
            case "mx" -> { C.mutex.acquire(1); py++; C.mutex.release(1); }
            case "mxt" -> { if (C.mutex.tryAcquire(1)) { s.append(py); C.mutex.release(1); } else s.append('L'); }
            case "mxl" -> s.append(C.mutex.locked());
            case "ats" -> s.append("" + at);
            case "spin" -> { int n = 0; while (vx == 0 && n++ < 3) Thread.onSpinWait(); s.append(vx); }
            default -> throw new IllegalArgumentException(o);
        }
    }
}

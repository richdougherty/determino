// flags: -XX:+UnlockDiagnosticVMOptions -XX:+IgnoreUnrecognizedVMOptions -XX:-UseLSE; seconds: 400; arguments: nothing 60 | lock 300 | fork 300
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.RecursiveAction;

/**
 * A plain store, a lock taken by compareAndSet, a plain store: can another thread see the second store and not the first?
 *
 *   java AroundLock <nothing|lock|fork> <seconds>
 *
 * nothing: without the lock between them; shows that the program can see two stores in the other order at all.
 * lock:    the reader doesn't take the lock; it reads the second place with acquire, then the first.
 * fork:    the first store is to a field of a task, and ForkJoinTask.fork() from a thread outside the pool does the rest.
 *          The same 257 tasks again and again; see threads/ForkAgain.java for a number that divides the slots of the pool's queue.
 *          If none is run for 5 seconds, it prints what it has and ends.
 *
 * -XX:-UseLSE makes a compareAndSet on 64-bit ARM a loop of ldaxr and stlxr, as on processors without the atomic
 * instructions. Arm's published model allows the other order with it, and not with casal. Elsewhere the flag is ignored.
 */
public class AroundLock {
    static final int N = 256, STEP = 32; // one element to 128 bytes
    static final int TASKS = 257;
    static final VarHandle INTS = MethodHandles.arrayElementVarHandle(int[].class), LOCK;
    static {
        try { LOCK = MethodHandles.lookup().findStaticVarHandle(AroundLock.class, "lock", int.class); } catch (ReflectiveOperationException e) { throw new Error(e); }
    }
    static int lock;
    static final int[] first = new int[N * STEP], second = new int[N * STEP];
    static volatile boolean done;
    static volatile int read; // the reader has read the whole round
    static long pairs, older;

    static void nothing(int[] x, int[] y, int at, int v) { x[at] = v; y[at] = v; }

    static boolean lock(int[] x, int[] y, int at, int v) {
        x[at] = v;
        if (!LOCK.compareAndSet(0, 1)) { return false; }
        y[at] = v;
        LOCK.setRelease(0);
        return true;
    }

    static void write(boolean locked, int v) {
        int[] x = first, y = second;
        for (int i = 0; i < N; i++) {
            int at = i * STEP;
            y[at + 1] = v; // so the second place is near by when its turn comes, and the first, which the reader had, is not
            if (locked) { lock(x, y, at, v); } else { nothing(x, y, at, v); }
        }
    }

    static void read(int v) {
        int[] x = first, y = second; long o = 0;
        for (int i = 0; i < N; i++) {
            int at = i * STEP;
            while ((int) INTS.getAcquire(y, at) != v) { if (done) { return; } }
            if (x[at] != v) { o++; }
        }
        pairs += N; older += o;
    }

    static void stores(boolean locked, long until) throws InterruptedException {
        Thread reader = new Thread(() -> { for (int v = 1; !done; v++) { read(v); read = v; } });
        reader.start();
        for (int v = 1; System.nanoTime() < until; v++) {
            write(locked, v);
            while (read != v) { Thread.onSpinWait(); }
        }
        done = true;
        reader.join();
    }

    static class Task extends RecursiveAction {
        int plain; int seen; volatile boolean ran;
        @Override protected void compute() { seen = plain; ran = true; }
    }

    static void fork(Task t, int v) { t.plain = v; t.fork(); }

    /** The same tasks again and again, so only the field can be old. */
    static void forks(long until) {
        Task[] all = new Task[TASKS];
        for (int i = 0; i < TASKS; i++) { all[i] = new Task(); }
        for (int v = 1; System.nanoTime() < until; v++) {
            for (Task t : all) { t.reinitialize(); t.ran = false; }
            for (Task t : all) { fork(t, v); }
            for (Task t : all) { while (!t.ran || !t.isDone()) { Thread.onSpinWait(); } pairs++; if (t.seen != v) { older++; } }
        }
    }

    static void print(String what) { System.out.println(what + ": of " + pairs + " pairs of stores the second was seen without the first " + older + " times"); }

    static void watch() {
        try {
            for (long last = -1, since = 0; ; Thread.sleep(200)) {
                long now = pairs, time = System.nanoTime();
                if (now != last) { last = now; since = time; } else if (time - since > 5_000_000_000L) { break; }
            }
        } catch (InterruptedException e) { return; }
        System.out.println("no task is run any more");
        print("fork"); System.out.flush(); Runtime.getRuntime().halt(1);
    }

    public static void main(String[] args) throws Exception {
        long until = System.nanoTime() + Long.parseLong(args[1]) * 1_000_000_000L;
        if (args[0].equals("fork")) {
            Thread watch = new Thread(AroundLock::watch); watch.setDaemon(true); watch.start();
            forks(until);
        } else { stores(args[0].equals("lock"), until); }
        print(args[0]);
    }
}

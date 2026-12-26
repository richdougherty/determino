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
 * fork:    the first store is to a field that a task reads, and ForkJoinTask.fork() from a thread outside the pool does the rest.
 *          The tasks are new each time: see threads/ForkAgain.java for the same ones again.
 *
 * -XX:-UseLSE makes a compareAndSet on 64-bit ARM a loop of ldaxr and stlxr, as on processors without the atomic
 * instructions. Arm's published model allows the other order with it, and not with casal. Elsewhere the flag is ignored.
 */
public class AroundLock {
    static final int N = 256, STEP = 32; // one element to 128 bytes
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

    static class Cell { int plain; int seen; }

    static class Task extends RecursiveAction {
        final Cell cell;
        Task(Cell cell) { this.cell = cell; }
        @Override protected void compute() { cell.seen = cell.plain; }
    }

    static void fork(Task t, Cell c, int v) { c.plain = v; t.fork(); }

    /** The same cells again and again, so a field can be old; the task is there before the store, so nothing is made between it and the lock. */
    static void forks(long until) {
        Cell[] cells = new Cell[N]; Task[] all = new Task[N];
        for (int i = 0; i < N; i++) { cells[i] = new Cell(); }
        for (int v = 1; System.nanoTime() < until; v++) {
            for (int i = 0; i < N; i++) { all[i] = new Task(cells[i]); }
            for (int i = 0; i < N; i++) { fork(all[i], cells[i], v); }
            for (int i = 0; i < N; i++) { while (!all[i].isDone()) { Thread.onSpinWait(); } pairs++; if (cells[i].seen != v) { older++; } }
        }
    }

    public static void main(String[] args) throws Exception {
        long until = System.nanoTime() + Long.parseLong(args[1]) * 1_000_000_000L;
        if (args[0].equals("fork")) { forks(until); } else { stores(args[0].equals("lock"), until); }
        System.out.println(args[0] + ": of " + pairs + " pairs of stores the second was seen without the first " + older + " times");
    }
}

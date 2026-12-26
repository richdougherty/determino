// flags: --add-opens=java.base/java.util.concurrent=ALL-UNNAMED; seconds: 240; arguments: same 180 | new 180
import java.lang.reflect.Field;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RecursiveAction;

/**
 * Forks 256 tasks into the common pool, waits until all are done, and again. Is each of them always run?
 *
 *   java ForkAgain <same|new> <seconds>
 *
 * same: the same 256 tasks each time, after reinitialize(). new: 256 new ones each time.
 * If no task is done for 5 seconds, it prints the pool's queues that aren't empty, and ends.
 */
public class ForkAgain {
    static final int N = 256;
    static class Task extends RecursiveAction {
        volatile boolean ran;
        @Override protected void compute() { ran = true; }
    }
    static long done;

    static void forks(boolean same, long until) {
        Task[] all = new Task[N];
        for (int i = 0; i < N; i++) { all[i] = new Task(); }
        while (System.nanoTime() < until) {
            if (same) { for (Task t : all) { t.reinitialize(); t.ran = false; } } else { for (int i = 0; i < N; i++) { all[i] = new Task(); } }
            for (Task t : all) { t.fork(); }
            for (Task t : all) { while (!t.ran || !t.isDone()) { Thread.onSpinWait(); } done++; }
        }
    }

    static Object get(Object of, String field) throws ReflectiveOperationException {
        Field f = of.getClass().getDeclaredField(field);
        f.setAccessible(true);
        return f.get(of);
    }

    static void queues() throws ReflectiveOperationException {
        System.out.println(ForkJoinPool.commonPool());
        for (Object q : (Object[]) get(ForkJoinPool.commonPool(), "queues")) {
            if (q == null || get(q, "array") == null) { continue; }
            Object[] slots = (Object[]) get(q, "array");
            int base = ((Number) get(q, "base")).intValue(), top = ((Number) get(q, "top")).intValue(), full = 0;
            for (Object t : slots) { if (t != null) { full++; } }
            if (top != base || full > 0) { System.out.println("a queue: top is " + (top - base) + " after base, " + full + " tasks in " + slots.length + " slots"); }
        }
    }

    static void watch() {
        try {
            for (long last = -1, since = 0; ; Thread.sleep(200)) {
                long now = done, time = System.nanoTime();
                if (now != last) { last = now; since = time; } else if (time - since > 5_000_000_000L) { break; }
            }
            System.out.println("nothing is done any more after " + done + " tasks");
            queues();
        } catch (ReflectiveOperationException | InterruptedException e) { System.out.println(e); }
        System.out.flush(); Runtime.getRuntime().halt(1);
    }

    public static void main(String[] args) {
        Thread watch = new Thread(ForkAgain::watch);
        watch.setDaemon(true); watch.start();
        try { forks(args[0].equals("same"), System.nanoTime() + Long.parseLong(args[1]) * 1_000_000_000L); System.out.println(args[0] + ": all " + done + " tasks were run"); }
        catch (java.util.concurrent.RejectedExecutionException e) { System.out.println(args[0] + ": after " + done + " tasks fork() threw " + e); }
        System.out.flush(); Runtime.getRuntime().halt(0);
    }
}

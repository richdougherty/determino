// flags: ; seconds: 240; arguments: same 180 | new 180
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RecursiveAction;
import java.util.concurrent.RejectedExecutionException;

/**
 * Forks 256 tasks into the common pool, waits until all are done, and again. Is each of them always run?
 *
 *   java ForkAgain <same|new> <seconds>
 *
 * same: the same 256 tasks each time, after reinitialize(). new: 256 new ones each time.
 * If a task isn't done for 5 seconds, it prints the pool and ends.
 */
public class ForkAgain {
    static final int N = 256;
    static class Task extends RecursiveAction {
        volatile boolean ran;
        @Override protected void compute() { ran = true; }
    }

    public static void main(String[] args) {
        boolean same = args[0].equals("same");
        long start = System.nanoTime(), until = start + Long.parseLong(args[1]) * 1_000_000_000L, rounds = 0;
        Task[] all = new Task[N];
        for (int i = 0; i < N; i++) { all[i] = new Task(); }
        String end = "every task was run";
        rounds: for (; System.nanoTime() < until; rounds++) {
            for (int i = 0; i < N; i++) { if (same) { all[i].reinitialize(); all[i].ran = false; } else { all[i] = new Task(); } }
            try { for (Task t : all) { t.fork(); } } catch (RejectedExecutionException e) { end = "fork threw " + e; break; }
            long since = System.nanoTime();
            for (Task t : all) {
                while (!t.ran || !t.isDone()) {
                    Thread.onSpinWait();
                    if (System.nanoTime() - since > 5_000_000_000L) {
                        int left = 0; for (Task u : all) { if (!u.isDone()) { left++; } }
                        end = left + " of " + N + " tasks not run for 5 s"; break rounds;
                    }
                }
            }
        }
        System.out.println(args[0] + ": " + rounds + " rounds in " + (System.nanoTime() - start) / 1_000_000 + " ms, then: " + end + "; " + ForkJoinPool.commonPool());
        System.out.flush(); Runtime.getRuntime().halt(0);
    }
}

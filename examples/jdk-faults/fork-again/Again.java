import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RecursiveAction;

/** Forks one task object, waits until it was run, and forks it again, as reinitialize() is there for. */
public class Again {
    static class Task extends RecursiveAction {
        @Override protected void compute() { }
    }

    static void waitsFor(Task t) {
        while (!t.isDone()) { Thread.onSpinWait(); }
    }

    public static void main(String[] args) {
        Task one = new Task();
        one.fork();
        waitsFor(one);
        for (int i = 0; i < 59; i++) {
            one.reinitialize();
            one.fork();
            waitsFor(one);
        }
        Task[] others = new Task[5];
        for (int i = 0; i < others.length; i++) {
            others[i] = new Task();
            others[i].fork();
        }
        one.reinitialize();
        one.fork();
        waitsFor(one);
        System.out.println("the task was run again");
        for (Task other : others) { waitsFor(other); }
        System.out.println("and all others: " + ForkJoinPool.commonPool());
    }
}

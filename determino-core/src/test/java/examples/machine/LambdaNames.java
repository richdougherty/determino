package examples.machine;

/** Lambdas' class names and frames as a program sees them: the same in every run, scenario and machine. */
public class LambdaNames {
    static int x;

    public static void main(String[] args) throws Exception {
        Thread t = new Thread(() -> x++);
        t.start();
        t.join();
        Runnable r = () -> {};
        System.out.println("count=" + x + " lambda=" + r.getClass().getName() + " simple=" + r.getClass().getSimpleName());
        Runnable s = () -> {};
        System.out.println("another=" + s.getClass().getName() + " thread's=" + t.getClass().getName());
        new Thread(() -> {
            new Exception("in a lambda").printStackTrace(System.out);
        }).start();
        Thread.sleep(10);
        java.util.function.Function<Integer, Integer> f = n -> n + 1;
        System.out.println("applied=" + f.apply(1) + " " + f.getClass().getName());
    }
}

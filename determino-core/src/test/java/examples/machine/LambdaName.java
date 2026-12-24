package examples.machine;

/** Puts a lambda's class name in its output: the JVM builds it from an address. */
public class LambdaName {
    static int x;

    public static void main(String[] args) throws Exception {
        Thread t = new Thread(() -> x++);
        t.start();
        t.join();
        Runnable r = () -> {};
        System.out.println("count=" + x + " lambda=" + r.getClass().getName());
    }
}

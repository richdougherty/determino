import java.util.concurrent.locks.LockSupport;

/** What a thread is told when it is interrupted, and a few words of errors. */
public class Sides {
    interface Body { void run() throws Throwable; }
    static void say(String what, Body b) {
        try { b.run(); System.out.println(what + ": nothing"); } catch (Throwable t) { System.out.println(what + ": " + t); }
    }
    public static void main(String[] args) throws Exception {
        say("sleep", () -> { Thread.currentThread().interrupt(); Thread.sleep(10); });
        System.out.println(Thread.interrupted());
        Object o = new Object();
        say("wait", () -> { Thread.currentThread().interrupt(); synchronized (o) { o.wait(10); } });
        Thread.interrupted();
        say("library", () -> System.out.println(System.mapLibraryName(null)));
        System.out.println(System.mapLibraryName("a"));
        // An interrupt and then two parks: whether the first takes the permit with it.
        Thread.currentThread().interrupt();
        LockSupport.park();
        System.out.println("parked once " + Thread.currentThread().isInterrupted());
        Thread.interrupted();
        long before = System.nanoTime();
        LockSupport.parkNanos(20_000_000);
        System.out.println("second park waited " + (System.nanoTime() - before >= 20_000_000));
        // An unpark, an interrupt, a park: what is left for the next.
        LockSupport.unpark(Thread.currentThread());
        Thread.currentThread().interrupt();
        LockSupport.park();
        Thread.interrupted();
        before = System.nanoTime();
        LockSupport.parkNanos(20_000_000);
        System.out.println("after both waited " + (System.nanoTime() - before >= 20_000_000));
        say("zero", () -> System.out.println(1 / (args.length)));
        say("remainder", () -> System.out.println(1L % (long) args.length));
        say("array", () -> System.out.println(new int[2][args.length - 1].length));
        say("cast", () -> System.out.println((String) (Object) Integer.valueOf(1)));
        say("store", () -> { Object[] a = new String[1]; a[0] = 1; });
        say("index", () -> System.out.println(new int[1][args.length + 3].length));
        say("class", () -> Class.forName("not.There"));
        say("new", () -> System.out.println(new int[args.length - 1]));
    }
}

import sun.misc.Signal;

/** Signals that a program looks after, some that it can't, and one that ends it by its hooks. */
public class Signals {
    public static void main(String[] args) throws Exception {
        Object done = new Object();
        boolean[] seen = new boolean[1];
        Signal.handle(new Signal("ALRM"), s -> {
            System.out.println(s + " " + s.getNumber() + " in " + Thread.currentThread().getName() + " "
                + Thread.currentThread().isDaemon() + " " + Thread.currentThread().getThreadGroup().getName() + " "
                + Thread.currentThread().getPriority());
            synchronized (done) {
                seen[0] = true;
                done.notifyAll();
            }
        });
        Signal.raise(new Signal("ALRM"));
        synchronized (done) {
            while (!seen[0]) done.wait();
        }
        for (String name : new String[] {"KILL", "SEGV", "NONE", "PWR", "STKFLT", "INFO", "EMT", "IOT", "CLD"}) {
            try {
                Signal.handle(new Signal(name), s -> { });
                System.out.println(name + " " + new Signal(name).getNumber());
            } catch (IllegalArgumentException e) {
                System.out.println(e.getMessage());
            }
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.println("hook")));
        assert Boolean.parseBoolean("true") : "on";
        System.out.println("assertions: " + Signals.class.desiredAssertionStatus());
        Signal.raise(new Signal("TERM"));
        Thread.sleep(Long.MAX_VALUE);
    }
}

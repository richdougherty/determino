/** The end of a process: the hooks run once every thread that isn't a daemon is done, also when main threw. */
public class Ends {
    static volatile boolean closing;

    public static void main(String[] args) throws InterruptedException {
        Thread main = Thread.currentThread();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            closing = true;
            System.out.println("hook: main is " + main.getState() + ", " + Thread.currentThread().getName());
        }, "the hook"));
        Thread daemon = new Thread(() -> {
            while (true) {
                java.util.concurrent.locks.LockSupport.park();
            }
        });
        daemon.setDaemon(true);
        daemon.start();
        new Thread(() -> {
            try {
                main.join();
            } catch (InterruptedException e) {
                System.out.println(e);
            }
            System.out.println("another, after main: " + closing);
        }).start();
        throw new IllegalStateException("main throws");
    }
}

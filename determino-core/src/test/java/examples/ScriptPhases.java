package examples;

/**
 * For {@code ScriptPhasesTest}: main needs w's start-up before it can get on; w then has a window. A background
 * thread "bg" ticks 20 times, 1 ms apart: w's start-up records how many ticks it waited for.
 */
public class ScriptPhases {
    static final StringBuffer out = new StringBuffer();
    static volatile int ticks;

    static void startup() {
        out.append("w-startup@" + ticks + " ");
    }

    static void window() {
        out.append("w-window ");
    }

    static void go() {
        out.append("main ");
    }

    /** main alone, then two threads: main calls go() while nothing else can run. */
    public static String lone(String variant) throws InterruptedException {
        out.setLength(0);
        go();
        Thread t = new Thread(() -> out.append("t "), "t");
        t.start();
        out.append("main2 ");
        t.join();
        return out.toString().trim();
    }

    public static String scenario(String variant) throws InterruptedException {
        out.setLength(0);
        ticks = 0;
        Object lock = new Object();
        boolean[] ready = {false};
        Thread bg = new Thread(() -> {
            for (int i = 0; i < 20; i++) {
                ticks++;
                try {
                    Thread.sleep(1);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "bg");
        bg.start();
        Thread w = new Thread(() -> {
            startup();
            synchronized (lock) {
                ready[0] = true;
                lock.notifyAll();
            }
            window();
        }, "w");
        w.start();
        synchronized (lock) { // main can't get on until w has started up
            while (!ready[0]) {
                lock.wait();
            }
        }
        go();
        w.join();
        bg.join();
        return out.toString().trim();
    }
}

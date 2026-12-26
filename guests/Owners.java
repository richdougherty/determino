/** wait and notify by a thread that doesn't have the monitor. */
public class Owners {
    static void attempt(String what, Runnable r) {
        try {
            r.run();
            System.out.println(what + " went on");
        } catch (IllegalMonitorStateException e) {
            System.out.println(what + ": " + e.getMessage());
        }
    }

    public static void main(String[] args) {
        Object o = new Object();
        Runnable waits = () -> {
            try {
                o.wait(1);
            } catch (InterruptedException e) {
                System.out.println("interrupted");
            }
        };
        attempt("notify", o::notify);
        attempt("notifyAll", o::notifyAll);
        attempt("wait", waits);
        Thread.currentThread().interrupt();
        attempt("wait, interrupted", waits);
        synchronized (o) {
            attempt("notify with it", o::notify);
            attempt("wait with it, interrupted", waits);
        }
    }
}

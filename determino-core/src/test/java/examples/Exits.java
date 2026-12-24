package examples;

/** Programs that end the whole process: from main, through the runtime, and from a worker while main waits for it. */
public class Exits {
    public static void main(String[] args) {
        System.out.println("before");
        try {
            System.exit(3);
        } catch (Throwable t) {
            System.out.println("swallowed " + t); // must never print
        }
        System.out.println("after"); // must never print
    }

    public static void viaRuntime() {
        Runtime.getRuntime().exit(7);
    }

    /** A worker that ends the whole process while main waits for it. */
    public static String worker() throws InterruptedException {
        Thread t = new Thread(() -> {
            System.out.println("giving up");
            System.exit(2);
        });
        t.start();
        t.join();
        return "never";
    }
}

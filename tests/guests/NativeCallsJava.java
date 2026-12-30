/** A native method that calls Java, as one of JNI does. */
public class NativeCallsJava {
    interface Listener {
        long seen(int n, String text, double d);
    }

    static class Counts implements Listener {
        private int all;

        private Counts(int from) {
            all = from;
        }

        public synchronized long seen(int n, String text, double d) {
            all += n;
            if (n > 5) {
                throw new IllegalStateException(text + " " + d);
            }
            return all * 10_000_000_000L;
        }
    }

    static native String tells(Listener listener, int n);

    static synchronized String joined(String a, char b) {
        return a + b;
    }

    public static void main(String[] args) throws Exception {
        System.loadLibrary("tells");
        Counts counts = new Counts(1);
        System.out.println(tells(counts, 2) + " " + counts.all);
        try {
            tells(counts, 7);
        } catch (IllegalStateException e) {
            System.out.println(e.getMessage() + " " + e.getStackTrace()[1]);
        }
        System.out.println(tells(null, 1));
        if (args.length > 0) {
            Thread other;
            synchronized (counts) {
                other = new Thread(() -> System.out.println(tells(counts, 3)), "other");
                other.start();
                Thread.sleep(100);
                System.out.println("first");
            }
            other.join();
        }
    }
}

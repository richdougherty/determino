/** Monitors that HotSpot 17 keeps for the thread that takes them, with -XX:+UseBiasedLocking. */
public class Biased {
    /** Each thread enters a monitor of its own between its store and its load. It had it before. */
    static class Own {
        final Object first = new Object(), second = new Object();
        int x, y, r, s;

        void a() {
            synchronized (first) {
                x = 1;
            }
            synchronized (first) {
                r = y;
            }
        }

        void b() {
            synchronized (second) {
                y = 1;
            }
            synchronized (second) {
                s = x;
            }
        }
    }

    /** The same where somebody asked for the identity hash of each thread's monitor before. */
    static class Hashed {
        public static void main(String[] args) throws Exception {
            Own own = new Own();
            System.identityHashCode(own.first);
            System.identityHashCode(own.second);
            both(own);
        }
    }

    static void both(Own own) throws Exception {
        Thread a = new Thread(own::a), b = new Thread(own::b);
        a.start();
        b.start();
        a.join();
        b.join();
        System.out.println(own.r + "," + own.s);
    }

    /** One thread takes the monitors of 50 objects, which then are kept for it, and another takes them all. */
    static class Many {
        public static void main(String[] args) throws Exception {
            Many[] all = new Many[50];
            for (int i = 0; i < all.length; i++) {
                all[i] = new Many();
                synchronized (all[i]) {
                }
            }
            Thread other = new Thread(() -> {
                for (Many one : all) {
                    synchronized (one) {
                        taken();
                    }
                }
            });
            other.start();
            other.join();
            synchronized (new Many()) {
                taken();
            }
        }

        static void taken() {
        }
    }

    public static void main(String[] args) throws Exception {
        for (int i = args.length == 0 ? 1 : Integer.parseInt(args[0]); i > 0; i--) {
            both(new Own());
        }
    }
}

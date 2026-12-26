// flags: ; seconds: 300; arguments: int | long
/**
 * How long another thread's request waits for a thread that is in a counted loop.
 * One thread runs a nest of int loops with no call inside (some seconds); main, after the loop is compiled,
 * asks for that thread's stack trace (a handshake with it) and then for a collection (a stop of all threads), and
 * prints how long each took. Arguments: "int" or "long" (the inner loop's counter).
 */
public class LoopWait {
    static volatile long sink;
    static volatile boolean started;

    static long intNest(int outer) {
        long sum = 0;
        for (int i = 0; i < outer; i++) {
            for (int j = 0; j < 2_000_000_000; j++) {
                sum += (j ^ i) & 7;
            }
        }
        return sum;
    }

    static long longLoop(long n) {
        long sum = 0;
        for (long j = 0; j < n; j++) {
            sum += (j ^ 3) & 7;
        }
        return sum;
    }

    public static void main(String[] args) throws Exception {
        boolean isLong = args.length > 0 && args[0].equals("long");
        for (int w = 0; w < 30_000; w++) { // warm both up so that the long run is compiled code from its first line
            sink += intNest(0) + longLoop(100);
        }
        for (int w = 0; w < 3; w++) {
            sink += isLong ? longLoop(200_000_000L) : intNest(1) / 1_000_000_000;
        }
        Thread t = new Thread(() -> {
            started = true;
            long t0 = System.nanoTime();
            sink = isLong ? longLoop(12_000_000_000L) : intNest(6);
            System.out.println("loop ran " + (System.nanoTime() - t0) / 1_000_000 + " ms");
        });
        t.start();
        while (!started) {
            Thread.onSpinWait();
        }
        Thread.sleep(300);
        long a = System.nanoTime();
        int frames = t.getStackTrace().length;
        long b = System.nanoTime();
        System.gc();
        long c = System.nanoTime();
        System.out.println("stack trace (" + frames + " frames) after " + (b - a) / 1_000_000 + " ms; collection after " + (c - b) / 1_000_000 + " ms");
        t.join();
    }
}

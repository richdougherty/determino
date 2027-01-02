import java.lang.ref.WeakReference;

/**
 * Makes objects for as many rounds as its argument says, lets the collector go now and then, and keeps a few of
 * them: each is the one it was after every collection, with the hash it had, and whatever is made later is new.
 */
public class HashesGoOn {
    /** Both threads write it with no lock: a race, all the time that main makes objects. */
    static int[] plain = new int[1];

    public static void main(String[] args) throws InterruptedException {
        int rounds = Integer.parseInt(args[0]);
        Thread other = new Thread(() -> {
            for (int i = 0; i < rounds; i += 50) {
                plain[0]++;
                Thread.yield();
            }
        });
        other.start();
        Object first = new Object();
        int firstHash = System.identityHashCode(first);
        Object[] kept = new Object[64];
        int[] hashes = new int[64];
        WeakReference<Object> gone = new WeakReference<>(new Object());
        long sum = 0;
        for (int i = 1; i <= rounds; i++) {
            Object made = new int[i % 7];
            String text = "round " + i;
            if (i % 997 == 0) {
                int k = (i / 997) % 64;
                kept[k] = made;
                hashes[k] = System.identityHashCode(made);
            }
            if (i % 101 == 0) {
                sum += System.identityHashCode(text);
            }
            synchronized (made) {
                sum += text.length();
            }
            if (i % 50 == 0) {
                plain[0]++;
            }
            if (i % 5_000 == 0) {
                System.gc();
                if (gone.get() != null) {
                    throw new AssertionError("round " + i + ", what nothing held");
                }
                gone = new WeakReference<>(new Object());
                for (int k = 0; k < 64; k++) {
                    if (kept[k] != null && System.identityHashCode(kept[k]) != hashes[k]) {
                        throw new AssertionError("round " + i + ", kept " + k);
                    }
                }
            }
        }
        if (System.identityHashCode(first) != firstHash) {
            throw new AssertionError("the first");
        }
        other.join();
        System.out.println(rounds + " rounds, sum " + sum);
    }
}

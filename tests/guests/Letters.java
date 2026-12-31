import java.util.concurrent.LinkedBlockingQueue;

/** One thread sends letters to another by way of a queue. The reader adds up what it reads, and keeps no note of which letter it had. */
public class Letters {
    static final LinkedBlockingQueue<Integer> queue = new LinkedBlockingQueue<>();
    static int sum;
    static long last;

    static boolean send(int letter) {
        return queue.offer(letter);
    }

    static synchronized void read(int letter) {
        sum += letter;
    }

    static long stamp(long at, double weight, String of) {
        last = at;
        return at + (long) weight + of.length();
    }

    static String title() {
        return "sum";
    }

    static double weight() {
        return 1.5;
    }

    static void blocks() {
        synchronized (queue) {
            sum += 0;
        }
    }

    static int refuses(int n) {
        sum++;
        throw new IllegalStateException("refused " + n);
    }

    static void untilTheEnd() throws InterruptedException {
        for (int letter; (letter = queue.take()) != 0; ) {
            read(letter);
        }
    }

    public static void main(String[] args) throws Exception {
        Thread reader = new Thread(() -> {
            try {
                untilTheEnd();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }, "reader");
        reader.start();
        int lost = 0;
        for (int letter : new int[] {1, 10, 100, 0}) {
            lost += send(letter) ? 0 : 1;
        }
        reader.join();
        synchronized (Letters.class) {
            blocks();
            System.out.println(title() + " " + sum + ", " + lost + " lost, weight " + weight() + ", stamp " + stamp(7, 2.5, "abc") + " at " + last);
        }
        if (args.length > 0) {
            try {
                refuses(1);
            } catch (IllegalStateException e) {
                System.out.println(e.getMessage() + ", " + (sum - 111));
            }
        }
    }
}

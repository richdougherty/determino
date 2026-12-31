package shop;

/** Each clerk locks the account that the money comes from, then the other one. Two transfers the opposite ways can wait for each other for ever. */
public class Transfer {
    static final int[] left = {100}, right = {100};

    static void move(int[] from, int[] to, int amount) {
        synchronized (from) {
            from[0] -= amount;
            synchronized (to) {
                to[0] += amount;
            }
        }
    }

    public static void main(String[] args) throws InterruptedException {
        Thread ann = new Thread(() -> move(left, right, 10), "ann");
        Thread bob = new Thread(() -> move(right, left, 5), "bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        System.out.println("left " + left[0] + ", right " + right[0]);
    }
}

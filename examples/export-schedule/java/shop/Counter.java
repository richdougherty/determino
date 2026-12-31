package shop;

/** The same mistake within one line, which a latch can't get into. */
public class Counter {
    static int count;

    static void visit(int times) {
        for (int i = 0; i < times; i++) {
            count++;
        }
    }

    public static void main(String[] args) throws InterruptedException {
        Thread ann = new Thread(() -> visit(3), "ann");
        Thread bob = new Thread(() -> visit(2), "bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        System.out.println("count " + count);
    }
}

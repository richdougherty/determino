/** Two threads add to two counters: one under the monitor, one not. */
public class Counter {
    int with, without;

    void add() {
        synchronized (this) {
            with = with + 1;
        }
        without = without + 1;
    }

    static class Adder extends Thread {
        final Counter c;

        Adder(Counter c) {
            this.c = c;
        }

        @Override
        public void run() {
            c.add();
        }
    }

    public static void main(String[] args) throws Exception {
        Counter c = new Counter();
        Adder a = new Adder(c), b = new Adder(c);
        a.start();
        b.start();
        a.join();
        b.join();
        System.out.println("with " + c.with + ", without " + c.without);
    }
}

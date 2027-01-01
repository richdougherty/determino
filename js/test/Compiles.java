/** Two stores, and a loop that waits for a field that isn't volatile: for a compiler to change. */
public class Compiles {
    static int a, b;
    static boolean stop;

    static void write() {
        a = 1;
        b = 1;
    }

    static int count() {
        int n = 0;
        while (!stop) {
            n++;
        }
        return n;
    }

    static int count(int from) {
        return from + count();
    }

    public static void main(String[] args) {
        if (args[0].equals("pair")) {
            write();
            a = b = 0;
            new Thread(Compiles::write, "writer").start();
        } else {
            new Thread(() -> System.out.println("counted: " + (count() > 0)), "counter").start();
            new Thread(() -> stop = true, "stopper").start();
        }
    }
}

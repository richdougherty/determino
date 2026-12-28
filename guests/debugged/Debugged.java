/** A program to stop, to step through and to look at. */
public class Debugged {
    static int total;
    final String name;
    int[] numbers = {1, 2, 3};
    double half = 0.5;

    Debugged(String name) {
        this.name = name;
    }

    int sum(int from) {
        int sum = from;
        for (int n : numbers) {
            sum += n;
        }
        total = sum;
        return sum;
    }

    @Override
    public String toString() {
        return "a " + name + " of " + sum(0);
    }

    static class Later {
        static long many = 1L << 40;

        static void says(String what) {
            System.out.println(what + " " + many);
        }
    }

    public static void main(String[] args) throws Exception {
        Debugged one = new Debugged("one");
        Thread other = new Thread(() -> one.sum(10), "other");
        int got = one.sum(1);
        other.start();
        other.join();
        Later.says("total " + total + ", " + got);
    }
}

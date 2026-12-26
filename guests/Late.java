/** Two threads come to a class that nobody has initialized. */
public class Late {
    static class Slow {
        static int value = made();

        static int made() {
            return 5;
        }
    }

    static int a, b;

    public static void main(String[] args) throws Exception {
        Thread x = new Thread(() -> a = Slow.value), y = new Thread(() -> b = Slow.value);
        x.start();
        y.start();
        x.join();
        y.join();
        System.out.println(a + " " + b);
    }
}

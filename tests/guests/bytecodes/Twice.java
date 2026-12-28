/** Two threads each load one dynamic constant in two places, with another between: it is made once. */
public class Twice {
    static String a, b;

    static String loaded() {
        try {
            return programs.bytecodes.assembled.Loaded.aConstantMadeAtFirstUse();
        } catch (Throwable t) {
            return "threw " + t;
        }
    }

    public static void main(String[] args) throws InterruptedException {
        Thread s = new Thread(() -> a = loaded());
        Thread t = new Thread(() -> b = loaded());
        s.start();
        t.start();
        s.join();
        t.join();
        String[] x = a.split("\\|"), y = b.split("\\|");
        System.out.println(x[0].equals(x[2]) + " " + y[0].equals(y[2]) + " " + x[0].equals(y[0]));
    }
}

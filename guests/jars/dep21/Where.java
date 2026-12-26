package dep;

public class Where implements Runnable {
    public static String of() {
        return "the one for 21";
    }

    public void run() {
        System.out.println("run by " + of());
    }

    public void fail() {
        throw new IllegalStateException("on purpose");
    }
}

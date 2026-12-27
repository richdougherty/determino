package two;

public class Asks {
    public static class Shown implements Runnable {
        public void run() {
            System.out.println(one.open.Shown.says());
        }
    }

    public static class Kept implements Runnable {
        public void run() {
            System.out.println(one.closed.Kept.says());
        }
    }

    /// In a module without a name, that this one doesn't read.
    public static class Outside implements Runnable {
        public void run() {
            System.out.println(beside.Beside.says());
        }
    }
}

/** Object.wait with a time below zero, with the monitor and without. */
public class Negative {
    static void waits() throws InterruptedException {
        try {
            Negative.class.wait(-1);
        } catch (IllegalArgumentException e) {
            System.out.println(e.getMessage() + ", from " + e.getStackTrace()[0].getMethodName());
        }
    }

    public static void main(String[] args) throws InterruptedException {
        waits();
        synchronized (Negative.class) {
            waits();
        }
    }
}

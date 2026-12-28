/** Two classes whose initializers each read the other, come to by two threads; and what is said of those that wait. */
public class Needs {
    static class Left { static int value; static { value = Right.value + 1; } }
    static class Right { static int value; static { value = Left.value + 1; } }

    static int a, b;

    public static void main(String[] args) throws InterruptedException {
        Thread l = new Thread(() -> a = Left.value);
        Thread r = new Thread(() -> b = Right.value);
        l.start();
        r.start();
        l.join(1000);
        r.join(1000);
        if (l.isAlive() && r.isAlive()) {
            System.out.println(l.getState() + " " + r.getState());
            l.interrupt();
            Thread.sleep(100);
            System.out.println(l.getState() + " " + l.isInterrupted());
            System.exit(3);
        }
        System.out.println(a + " " + b);
    }
}

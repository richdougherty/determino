package examples.adversarial;
public class StartHappensBefore {
    static int x; static int r1;
    public static void main(String[] a) throws Exception {
        x = 1;
        Thread t = new Thread(() -> r1 = x);
        t.start(); t.join();
        System.out.println("" + r1);
    }
}

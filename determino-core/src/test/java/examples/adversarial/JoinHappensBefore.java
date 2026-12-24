package examples.adversarial;
public class JoinHappensBefore {
    static int x; static int r1;
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> x = 1);
        t.start(); t.join(); r1 = x;
        System.out.println("" + r1);
    }
}

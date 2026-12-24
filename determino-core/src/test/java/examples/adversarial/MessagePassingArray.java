package examples.adversarial;
public class MessagePassingArray {
    static int[] a = new int[2]; static int r1, r2;
    public static void main(String[] args) throws Exception {
        Thread t = new Thread(() -> { int f = a[1]; int x = a[0]; r1 = f; r2 = x; });
        t.start(); a[0] = 1; a[1] = 1; t.join();
        System.out.println(r1 + " " + r2);
    }
}

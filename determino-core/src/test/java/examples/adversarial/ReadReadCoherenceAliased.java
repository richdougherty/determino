package examples.adversarial;
public class ReadReadCoherenceAliased {
    static Box b = new Box(); static int r1, r2;
    static class Box { int v; }
    public static void main(String[] a) throws Exception {
        Thread t = new Thread(() -> { Box p = b, q = b; r1 = p.v; r2 = q.v; });
        t.start(); b.v = 1; b.v = 2; t.join();
        System.out.println(r1 + " " + r2);
    }
}

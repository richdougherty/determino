/** What the JVM's own methods refuse, with the traces. */
public class Refuses {
    static class A { int a; A n; int[] z; int f() { return a; } }
    static int g(A x) { return x.a; }
    public static void main(String[] args) throws Exception {
        try { g(null); } catch (Throwable t) { t.printStackTrace(System.out); }
        try { new A().n.f(); } catch (Throwable t) { System.out.println(t); }
        try { new A().z[3]++; } catch (Throwable t) { System.out.println(t); }
        try { Object o = new Object(); synchronized (o) { o.wait(-1); } } catch (Throwable t) { t.printStackTrace(System.out); }
        try { Object o = new Object(); o.wait(1); } catch (Throwable t) { t.printStackTrace(System.out); }
        try { Object o = new Object(); synchronized (o) { o.wait(1, 1000000); } } catch (Throwable t) { t.printStackTrace(System.out); }
        try { new Object().notify(); } catch (Throwable t) { t.printStackTrace(System.out); }
        try { Thread.sleep(-1); } catch (Throwable t) { t.printStackTrace(System.out); }
        try { Thread.currentThread().interrupt(); Thread.sleep(1); } catch (Throwable t) { t.printStackTrace(System.out); }
        try { Thread.currentThread().interrupt(); Object o = new Object(); synchronized (o) { o.wait(5); } } catch (Throwable t) { t.printStackTrace(System.out); }
        Thread t = new Thread(() -> {}); t.start(); t.join();
        try { t.start(); } catch (Throwable e) { e.printStackTrace(System.out); }
        System.out.println(t.getState() + " " + t.isAlive());
        Class<?> c = int.class;
        for (int i = 0; i < 255; i++) c = java.lang.reflect.Array.newInstance(c, 0).getClass();
        try { java.lang.reflect.Array.newInstance(c, 0); } catch (Throwable e) { e.printStackTrace(System.out); }
        try { throw new Own(); } catch (Throwable e) { e.printStackTrace(System.out); }
    }
    static class Own extends NullPointerException { }
}

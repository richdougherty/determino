/** Classes whose initializers throw, and which interfaces are initialized with a class. */
public class Fails {
    static class A { static int x = boom(); static int boom() { throw new IllegalStateException("no", new RuntimeException("why")); } }
    static class B { static int x; static { if (true) throw new StackOverflowError(); } }
    static class D extends A { static int y = 1; }
    interface I { int Z = say("I"); default void m() {} }
    interface J extends I { int Z = say("J"); }
    interface K extends J { int Z = say("K"); default void n() {} }
    interface L { int Z = say("L"); }
    static class M { static int m = say("M"); }
    static class N extends M implements K, L { static int n = say("N"); }
    interface O extends K { int Z = say("O"); }
    interface P { int Z = say("P"); default void q() {} }
    interface Q extends P { int Z = Fails.say("Q"); default void r() {} }
    static int say(String s) { System.out.println("begins " + s); return 1; }
    static void go(String n, Runnable r) {
        for (int i = 0; i < 2; i++) try { r.run(); System.out.println("fine"); } catch (Throwable t) { System.out.println(n + i); t.printStackTrace(System.out); 
          Throwable c = t.getCause(); System.out.println(c == null ? "none" : c.getClass() + "|" + c.getMessage() + "|" + c.getCause()); }
    }
    public static void main(String[] a) {
        go("A", () -> { int x = A.x; }); go("B", () -> { int x = B.x; }); go("D", () -> { int x = D.y; }); go("newD", () -> new D());
        new N();
        System.out.println(O.Z); System.out.println(Q.Z);
    }
}
